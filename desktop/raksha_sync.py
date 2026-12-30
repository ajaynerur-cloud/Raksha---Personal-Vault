"""
Raksha device sync over the local Wi-Fi network (same protocol as the Android app).

One device "hosts": it opens a TCP port and shows a QR code containing
    raksha-sync://v1?h=<LAN IP>&p=<port>&k=<one-time 256-bit key, base64url>&n=<device name>
The other device scans it, connects, and both sides exchange their entries.

Every message is a frame: 4-byte big-endian length + IV(12) || AES-256-GCM(ciphertext+tag),
encrypted with the one-time key. AAD = "raksha-sync-v1|C" (client→host) or "raksha-sync-v1|S"
(host→client). Without the key from the QR code nobody on the network can read or fake messages.

  client → host : {"type":"push",   "device":..., "user":..., "records":[...]}
  host → client : {"type":"merged", "device":..., "records":[...all records after merging...]}
                  or {"type":"error", "reason":"account", "message":...} if the user IDs differ
Only the same account (user ID) can sync; the QR code carries it as u=<user id>.
"""
from __future__ import annotations

import base64
import json
import secrets
import socket
import struct
import threading
import urllib.parse

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

SCHEME = "raksha-sync://v1"
AAD_CLIENT = b"raksha-sync-v1|C"
AAD_HOST = b"raksha-sync-v1|S"
MAX_FRAME = 32 * 1024 * 1024
HOST_TIMEOUT_S = 180


def local_ip() -> str:
    """Best guess at this computer's address on the local network (no packets are sent)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def make_uri(host: str, port: int, key: bytes, name: str, user: str) -> str:
    k = base64.urlsafe_b64encode(key).rstrip(b"=").decode()
    return f"{SCHEME}?h={host}&p={port}&k={k}&n={urllib.parse.quote(name)}&u={urllib.parse.quote(user)}"


def account_mismatch(qr_user: str, my_user: str) -> str:
    return (f'This QR code is for account "{qr_user}", but you are signed in as "{my_user}". '
            "Sign in to the same account on both devices.")


def parse_uri(text: str) -> tuple[str, int, bytes, str, str]:
    text = text.strip()
    if not text.startswith(SCHEME + "?"):
        raise ValueError("This is not a Raksha sync QR code")
    q = urllib.parse.parse_qs(text.split("?", 1)[1])
    k = q["k"][0]
    key = base64.urlsafe_b64decode(k + "=" * (-len(k) % 4))
    if len(key) != 32:
        raise ValueError("Invalid sync key")
    return q["h"][0], int(q["p"][0]), key, q.get("n", ["device"])[0], q.get("u", [""])[0]


def send_frame(sock: socket.socket, key: bytes, aad: bytes, obj: dict) -> None:
    iv = secrets.token_bytes(12)
    blob = iv + AESGCM(key).encrypt(iv, json.dumps(obj).encode("utf-8"), aad)
    sock.sendall(struct.pack(">I", len(blob)) + blob)


def _recv_exact(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("Connection closed")
        buf += chunk
    return bytes(buf)


def recv_frame(sock: socket.socket, key: bytes, aad: bytes) -> dict:
    (n,) = struct.unpack(">I", _recv_exact(sock, 4))
    if n <= 12 or n > MAX_FRAME:
        raise ValueError("Bad frame")
    blob = _recv_exact(sock, n)
    return json.loads(AESGCM(key).decrypt(blob[:12], blob[12:], aad).decode("utf-8"))


class SyncHost:
    """Waits for one device to scan the QR code and sync. Runs in a background thread."""

    def __init__(self, vault, device_name: str, user: str, on_done):
        self.vault = vault
        self.name = device_name
        self.user = user
        self.on_done = on_done  # called as on_done(stats: dict|None, peer: str|None, error: str|None)
        self.key = secrets.token_bytes(32)
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.sock.bind(("0.0.0.0", 0))
        self.sock.listen(4)
        self.sock.settimeout(HOST_TIMEOUT_S)
        self.port = self.sock.getsockname()[1]
        self.host = local_ip()
        self.uri = make_uri(self.host, self.port, self.key, device_name, user)
        self._cancelled = False

    def start(self) -> None:
        threading.Thread(target=self._run, daemon=True).start()

    def cancel(self) -> None:
        self._cancelled = True
        try:
            self.sock.close()
        except OSError:
            pass

    def _run(self) -> None:
        try:
            while not self._cancelled:
                conn, _ = self.sock.accept()
                with conn:
                    conn.settimeout(30)
                    try:
                        msg = recv_frame(conn, self.key, AAD_CLIENT)
                    except (InvalidTag, ValueError, ConnectionError, OSError):
                        continue  # not our device (wrong key / junk) – keep waiting
                    if msg.get("type") != "push":
                        continue
                    their_user = str(msg.get("user", ""))
                    if their_user != self.user:
                        send_frame(conn, self.key, AAD_HOST, {"type": "error", "reason": "account",
                                                               "message": account_mismatch(self.user, their_user)})
                        self.on_done(None, None, f'{msg.get("device", "The other device")} is signed in as '
                                                 f'"{their_user}", not "{self.user}". Nothing was synced.')
                        return
                    stats = self.vault.merge_plain(msg["records"])
                    send_frame(conn, self.key, AAD_HOST,
                               {"type": "merged", "device": self.name, "records": self.vault.export_plain()})
                    self.on_done(stats, str(msg.get("device", "device")), None)
                    return
        except socket.timeout:
            self.on_done(None, None, "No device connected in 3 minutes. Please try again.")
        except Exception as ex:  # noqa: BLE001
            if not self._cancelled:
                self.on_done(None, None, f"Sync failed: {ex}")
        finally:
            try:
                self.sock.close()
            except OSError:
                pass


def sync_as_client(vault, uri: str, device_name: str, user: str) -> tuple[dict, str]:
    """Connects to a host shown in a QR code. Returns (stats, host device name)."""
    host, port, key, _, qr_user = parse_uri(uri)
    if qr_user != user:
        raise ValueError(account_mismatch(qr_user, user))
    with socket.create_connection((host, port), timeout=10) as s:
        s.settimeout(60)
        send_frame(s, key, AAD_CLIENT, {"type": "push", "device": device_name, "user": user,
                                        "records": vault.export_plain()})
        msg = recv_frame(s, key, AAD_HOST)
        if msg.get("type") == "error":
            raise ValueError(msg.get("message", "Sync refused"))
        if msg.get("type") != "merged":
            raise ValueError("Unexpected reply")
        return vault.merge_plain(msg["records"]), str(msg.get("device", "device"))


# =========================================================================== sharing between people
# Like sync, but between DIFFERENT users and only for entries each person picks.
# QR:  raksha-share://v1?h=..&p=..&k=..&n=<device>&u=<user>
# Both sides send their chosen items in one exchange (either list may be empty):
#   client → host : {"type":"share", "device":..., "user":..., "items":[{site,username,password,description}]}
#   host → client : {"type":"share", "device":..., "user":..., "items":[...]}
# Received items are only held in memory until the receiver reviews and accepts them.

SHARE_SCHEME = "raksha-share://v1"
AAD_SHARE_CLIENT = b"raksha-share-v1|C"
AAD_SHARE_HOST = b"raksha-share-v1|S"


def _clean_items(raw) -> list[dict]:
    out = []
    for it in raw or []:
        if isinstance(it, dict) and it.get("site") and it.get("password"):
            out.append({k: str(it.get(k, "")) for k in ("site", "username", "password", "description")})
    return out


class ShareHost:
    """Shows a share QR code and waits for the other person to scan it."""

    def __init__(self, items: list[dict], device_name: str, user: str, on_done):
        self.items = items
        self.name = device_name
        self.user = user
        self.on_done = on_done  # on_done(received_items|None, peer_user, peer_device, error)
        self.key = secrets.token_bytes(32)
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.sock.bind(("0.0.0.0", 0))
        self.sock.listen(4)
        self.sock.settimeout(HOST_TIMEOUT_S)
        self.port = self.sock.getsockname()[1]
        self.host = local_ip()
        k = base64.urlsafe_b64encode(self.key).rstrip(b"=").decode()
        self.uri = (f"{SHARE_SCHEME}?h={self.host}&p={self.port}&k={k}"
                    f"&n={urllib.parse.quote(device_name)}&u={urllib.parse.quote(user)}")
        self._cancelled = False

    def start(self) -> None:
        threading.Thread(target=self._run, daemon=True).start()

    def cancel(self) -> None:
        self._cancelled = True
        try:
            self.sock.close()
        except OSError:
            pass

    def _run(self) -> None:
        try:
            while not self._cancelled:
                conn, _ = self.sock.accept()
                with conn:
                    conn.settimeout(30)
                    try:
                        msg = recv_frame(conn, self.key, AAD_SHARE_CLIENT)
                    except (InvalidTag, ValueError, ConnectionError, OSError):
                        continue
                    if msg.get("type") != "share":
                        continue
                    send_frame(conn, self.key, AAD_SHARE_HOST,
                               {"type": "share", "device": self.name, "user": self.user, "items": self.items})
                    self.on_done(_clean_items(msg.get("items")), str(msg.get("user", "")),
                                 str(msg.get("device", "device")), None)
                    return
        except socket.timeout:
            self.on_done(None, None, None, "Nobody scanned the code in 3 minutes. Please try again.")
        except Exception as ex:  # noqa: BLE001
            if not self._cancelled:
                self.on_done(None, None, None, f"Sharing failed: {ex}")
        finally:
            try:
                self.sock.close()
            except OSError:
                pass


def share_as_client(uri: str, items: list[dict], device_name: str, user: str) -> tuple[list[dict], str, str]:
    """Scanned someone's share QR code. Returns (received items, their user ID, their device)."""
    text = uri.strip()
    if not text.startswith(SHARE_SCHEME + "?"):
        if text.startswith(SCHEME + "?"):
            raise ValueError("That is a Sync code. To share with another person, they should open Share.")
        raise ValueError("This is not a Raksha share QR code")
    host, port, key, _, _ = parse_uri(text.replace(SHARE_SCHEME, SCHEME, 1))
    with socket.create_connection((host, port), timeout=10) as s:
        s.settimeout(60)
        send_frame(s, key, AAD_SHARE_CLIENT, {"type": "share", "device": device_name, "user": user, "items": items})
        msg = recv_frame(s, key, AAD_SHARE_HOST)
        if msg.get("type") != "share":
            raise ValueError("Unexpected reply")
        return _clean_items(msg.get("items")), str(msg.get("user", "")), str(msg.get("device", "device"))
