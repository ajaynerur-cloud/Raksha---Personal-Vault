"""
Raksha vault – encryption and storage (desktop).

Uses EXACTLY the same file format and cryptography as the Android app, so an
encrypted backup exported on the phone can be restored on the laptop and vice versa.

    master password --PBKDF2-HMAC-SHA256 (600,000 rounds, random salt)--> password key
    password key   --AES-256-GCM--> unwraps the random 256-bit vault key
    vault key      --AES-256-GCM (random 12-byte IV per value)--> every field

Each encrypted value is Base64( IV || ciphertext || GCM tag ).
"""
from __future__ import annotations

import base64
import hashlib
import json
import os
import re
import secrets
import string
import time
import uuid
from dataclasses import dataclass
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC

FORMAT = "securevault-v1"  # shared with the Android app – do not change
KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
ITERATIONS = 600_000
SALT_BYTES = 16
KEY_BYTES = 32
IV_BYTES = 12
NOT_A_VAULT = "Not a valid Raksha backup file"


def app_dir() -> Path:
    base = os.environ.get("APPDATA")  # Windows: C:\Users\<you>\AppData\Roaming
    return Path(base) / "Raksha" if base else Path.home() / ".raksha"


# ----------------------------------------------------------------- user accounts
# Every user has their own vault file, encrypted with their own master password.
# The file name is a hash of the user ID, so the folder doesn't list who has accounts.

USER_ID_RE = re.compile(r"^[a-z0-9._@-]{3,32}$")


def normalize_user(user_id: str) -> str:
    return user_id.strip().lower()


def user_id_error(user_id: str) -> str | None:
    if not USER_ID_RE.match(normalize_user(user_id)):
        return "User ID must be 3–32 characters: letters, numbers, . _ - @"
    return None


def user_key(user_id: str) -> str:
    return hashlib.sha256(normalize_user(user_id).encode("utf-8")).hexdigest()[:32]


def vault_path_for(user_id: str, root: Path | None = None) -> Path:
    return (root or app_dir()) / "users" / f"{user_key(user_id)}.json"


def any_user_exists(root: Path | None = None) -> bool:
    d = (root or app_dir()) / "users"
    return d.is_dir() and any(d.glob("*.json"))


# ----------------------------------------------------------------- primitives

def _b64(data: bytes) -> str:
    return base64.b64encode(data).decode("ascii")


def _unb64(text: str) -> bytes:
    return base64.b64decode(text)


def derive_key(password: str, salt: bytes, iterations: int) -> bytes:
    kdf = PBKDF2HMAC(algorithm=hashes.SHA256(), length=KEY_BYTES, salt=salt, iterations=iterations)
    return kdf.derive(password.encode("utf-8"))


def encrypt(key: bytes, plaintext: bytes) -> bytes:
    iv = secrets.token_bytes(IV_BYTES)
    return iv + AESGCM(key).encrypt(iv, plaintext, None)


def decrypt(key: bytes, blob: bytes) -> bytes:
    if len(blob) <= IV_BYTES:
        raise InvalidTag()
    return AESGCM(key).decrypt(blob[:IV_BYTES], blob[IV_BYTES:], None)


def enc_str(key: bytes, value: str) -> str:
    return _b64(encrypt(key, value.encode("utf-8")))


def dec_str(key: bytes, value: str) -> str:
    return decrypt(key, _unb64(value)).decode("utf-8")


def generate_password(length: int = 20) -> str:
    groups = ["abcdefghijkmnopqrstuvwxyz", "ABCDEFGHJKLMNPQRSTUVWXYZ", "23456789", "!@#$%^&*()-_=+[]{}?"]
    alphabet = "".join(groups)
    chars = [secrets.choice(g) for g in groups] + [secrets.choice(alphabet) for _ in range(length - len(groups))]
    for i in range(len(chars) - 1, 0, -1):  # Fisher–Yates with a CSPRNG
        j = secrets.randbelow(i + 1)
        chars[i], chars[j] = chars[j], chars[i]
    return "".join(chars)


# ----------------------------------------------------------------- model

@dataclass
class Entry:
    id: str
    site: str
    username: str
    description: str
    updated_at: int


@dataclass
class _Header:
    salt: bytes
    iterations: int
    wrapped_key: bytes


class Vault:
    def __init__(self, path: Path):
        self.path = Path(path)
        self._key: bytearray | None = None
        self._header: _Header | None = None
        self._records: list[dict] = []

    # -- state
    def exists(self) -> bool:
        return self.path.exists()

    @property
    def is_unlocked(self) -> bool:
        return self._key is not None

    # -- lifecycle
    def create(self, master: str) -> None:
        salt = secrets.token_bytes(SALT_BYTES)
        key = secrets.token_bytes(KEY_BYTES)
        pkey = derive_key(master, salt, ITERATIONS)
        self._header = _Header(salt, ITERATIONS, encrypt(pkey, key))
        self._key = bytearray(key)
        self._records = []
        self._persist()

    def unlock(self, master: str) -> bool:
        data = self._parse(self.path.read_bytes())
        header = self._read_header(data)
        key = self._unwrap(header, master)
        if key is None:
            return False
        self._records = self._read_records(data)
        self._header = header
        self._key = bytearray(key)
        return True

    def verify(self, master: str) -> bool:
        return self._header is not None and self._unwrap(self._header, master) is not None

    def lock(self) -> None:
        if self._key is not None:
            for i in range(len(self._key)):
                self._key[i] = 0
        self._key = None
        self._header = None
        self._records = []

    # -- entries
    def entries(self) -> list[Entry]:
        k = self._require_key()
        out = [Entry(r["id"], dec_str(k, r["site"]), dec_str(k, r["username"]),
                     dec_str(k, r["description"]), int(r.get("updatedAt", 0)))
               for r in self._records if not r.get("deleted")]
        return sorted(out, key=lambda e: e.site.lower())

    def reveal(self, entry_id: str) -> str:
        k = self._require_key()
        rec = next(r for r in self._records if r["id"] == entry_id and not r.get("deleted"))
        return dec_str(k, rec["password"])

    def upsert(self, entry_id: str | None, site: str, username: str, password: str | None, description: str) -> None:
        k = self._require_key()
        idx = next((i for i, r in enumerate(self._records) if r["id"] == entry_id), -1)
        existing = self._records[idx] if idx >= 0 else None
        if password:
            enc_pw = enc_str(k, password)
        elif existing:
            enc_pw = existing["password"]
        else:
            raise ValueError("Password is required")
        rec = {
            "id": existing["id"] if existing else str(uuid.uuid4()),
            "site": enc_str(k, site),
            "username": enc_str(k, username),
            "description": enc_str(k, description),
            "password": enc_pw,
            "updatedAt": int(time.time() * 1000),
        }
        if idx >= 0:
            self._records[idx] = rec
        else:
            self._records.append(rec)
        self._persist()

    def delete(self, entry_id: str) -> None:
        """Replaces the entry with a 'deleted' marker so the deletion also syncs to other devices."""
        k = self._require_key()
        self._records = [self._tombstone(k, entry_id, int(time.time() * 1000)) if r["id"] == entry_id else r
                         for r in self._records]
        self._persist()

    # -- sync (see raksha_sync.py)
    def export_plain(self) -> list[dict]:
        """All records decrypted (incl. deleted markers) – only ever sent inside the encrypted sync channel."""
        k = self._require_key()
        return [{
            "id": r["id"],
            "site": dec_str(k, r["site"]),
            "username": dec_str(k, r["username"]),
            "description": dec_str(k, r["description"]),
            "password": dec_str(k, r["password"]),
            "updatedAt": int(r.get("updatedAt", 0)),
            "deleted": bool(r.get("deleted", False)),
        } for r in self._records]

    def merge_plain(self, incoming: list[dict]) -> dict:
        """Merges records from another device. For each entry the most recent edit wins."""
        k = self._require_key()
        stats = {"added": 0, "updated": 0, "deleted": 0}
        index = {r["id"]: i for i, r in enumerate(self._records)}
        for p in incoming:
            pid = str(p["id"])
            ts = int(p.get("updatedAt", 0))
            deleted = bool(p.get("deleted", False))
            i = index.get(pid)
            old = self._records[i] if i is not None else None
            if old is not None and ts <= int(old.get("updatedAt", 0)):
                continue
            if deleted:
                rec = self._tombstone(k, pid, ts)
            else:
                rec = {"id": pid, "site": enc_str(k, str(p["site"])), "username": enc_str(k, str(p["username"])),
                       "description": enc_str(k, str(p["description"])), "password": enc_str(k, str(p["password"])),
                       "updatedAt": ts}
            if old is None:
                index[pid] = len(self._records)
                self._records.append(rec)
                if not deleted:
                    stats["added"] += 1
            else:
                self._records[i] = rec
                if deleted and not old.get("deleted"):
                    stats["deleted"] += 1
                elif not deleted and old.get("deleted"):
                    stats["added"] += 1
                elif not deleted:
                    stats["updated"] += 1
        if any(stats.values()) or incoming:
            self._persist()
        return stats

    # -- sharing with another person (see raksha_sync.py)
    def export_items(self, ids: list[str]) -> list[dict]:
        """Plain copies of the chosen entries, to send to another user."""
        k = self._require_key()
        wanted = set(ids)
        return [{"site": dec_str(k, r["site"]), "username": dec_str(k, r["username"]),
                 "password": dec_str(k, r["password"]), "description": dec_str(k, r["description"])}
                for r in self._records if r["id"] in wanted and not r.get("deleted")]

    def import_items(self, items: list[dict], shared_by: str) -> int:
        """Saves received entries as new, independent entries. Exact duplicates are skipped."""
        k = self._require_key()
        existing = {(dec_str(k, r["site"]).lower(), dec_str(k, r["username"]), dec_str(k, r["password"]))
                    for r in self._records if not r.get("deleted")}
        added = 0
        for it in items:
            site, user, pw = str(it["site"]), str(it["username"]), str(it["password"])
            if not site or not pw or (site.lower(), user, pw) in existing:
                continue
            desc = str(it.get("description", "")).strip()
            note = f"shared by {shared_by}"
            desc = f"{desc} ({note})" if desc else note.capitalize()
            self._records.append({"id": str(uuid.uuid4()), "site": enc_str(k, site), "username": enc_str(k, user),
                                  "description": enc_str(k, desc), "password": enc_str(k, pw),
                                  "updatedAt": int(time.time() * 1000)})
            existing.add((site.lower(), user, pw))
            added += 1
        if added:
            self._persist()
        return added

    @staticmethod
    def _tombstone(k: bytes, entry_id: str, ts: int) -> dict:
        empty = lambda: enc_str(k, "")
        return {"id": entry_id, "site": empty(), "username": empty(), "description": empty(),
                "password": empty(), "updatedAt": ts, "deleted": True}

    def change_master(self, old: str, new: str) -> bool:
        if self._header is None:
            return False
        key = self._unwrap(self._header, old)
        if key is None:
            return False
        salt = secrets.token_bytes(SALT_BYTES)
        self._header = _Header(salt, ITERATIONS, encrypt(derive_key(new, salt, ITERATIONS), key))
        self._persist()
        return True

    # -- backup
    def export_to(self, dest: Path) -> None:
        Path(dest).write_bytes(self.path.read_bytes())  # already fully encrypted

    def import_backup(self, data: bytes, master: str) -> bool:
        parsed = self._parse(data)
        header = self._read_header(parsed)
        records = self._read_records(parsed)
        key = self._unwrap(header, master)
        if key is None:
            return False
        try:
            for r in records:
                for f in ("site", "username", "description", "password"):
                    dec_str(key, r[f])
        except Exception:
            raise ValueError("Backup file is damaged")
        self._write(self._to_json(header, records))
        self.lock()
        return True

    # -- internals
    def _require_key(self) -> bytes:
        if self._key is None:
            raise RuntimeError("Vault is locked")
        return bytes(self._key)

    @staticmethod
    def _unwrap(h: _Header, master: str) -> bytes | None:
        try:
            return decrypt(derive_key(master, h.salt, h.iterations), h.wrapped_key)
        except InvalidTag:
            return None

    def _persist(self) -> None:
        if self._header is None:
            raise RuntimeError("Vault is locked")
        self._write(self._to_json(self._header, self._records))

    def _write(self, obj: dict) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(obj, f, indent=1)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, self.path)  # atomic

    @staticmethod
    def _parse(data: bytes) -> dict:
        try:
            obj = json.loads(data.decode("utf-8"))
        except Exception:
            raise ValueError(NOT_A_VAULT)
        if not isinstance(obj, dict) or obj.get("format") != FORMAT:
            raise ValueError(NOT_A_VAULT)
        return obj

    @staticmethod
    def _read_header(obj: dict) -> _Header:
        try:
            kdf = obj["kdf"]
            return _Header(_unb64(kdf["salt"]), int(kdf["iterations"]), _unb64(obj["wrappedKey"]))
        except Exception:
            raise ValueError(NOT_A_VAULT)

    @staticmethod
    def _read_records(obj: dict) -> list[dict]:
        try:
            out = []
            for e in obj["entries"]:
                r = {k: (int(e.get("updatedAt", 0)) if k == "updatedAt" else str(e[k]))
                     for k in ("id", "site", "username", "description", "password", "updatedAt")}
                if e.get("deleted"):
                    r["deleted"] = True
                out.append(r)
            return out
        except Exception:
            raise ValueError(NOT_A_VAULT)

    @staticmethod
    def _to_json(h: _Header, records: list[dict]) -> dict:
        return {
            "format": FORMAT,
            "cipher": "AES-256-GCM",
            "kdf": {"algorithm": KDF_ALGORITHM, "iterations": h.iterations, "salt": _b64(h.salt)},
            "wrappedKey": _b64(h.wrapped_key),
            "entries": records,
        }
