# Raksha device sync and sharing (QR code + local Wi-Fi)

Raksha syncs directly between your own devices on the same Wi-Fi network. There is no cloud and no account, and no internet server is ever involved.

## How it works

1. The **host** device (the laptop, or a phone/tablet using "Show QR code") opens a temporary TCP port and shows a QR code:
   ```
   raksha-sync://v1?h=<LAN IP>&p=<port>&k=<one-time 256-bit key, base64url>&n=<device name>&u=<user ID>
   ```
2. The other device **scans** it, connects to `h:p` and sends its entries.
3. The host merges them, replies with the merged set, and the scanning device merges that. Both devices end up with identical entries, and each keeps **its own master password**.

The QR code works for a single sync and expires after 3 minutes.

## Accounts

Only the **same user ID** can sync. The scanning device checks the `u=` in the QR code before connecting, and the host checks the `user` field in the request and replies with an `error` message if it differs. Nothing is merged in either case.

## Security

- Every message is `length (4 bytes, big-endian) || IV (12) || AES-256-GCM(ciphertext + tag)`, encrypted with the one-time key from the QR code.
- Each direction uses a different AAD value, `raksha-sync-v1|C` (client → host) or `raksha-sync-v1|S` (host → client), so a message can't be reflected back to its sender.
- A device on the network that doesn't have the key cannot read the data or inject fake data. The host ignores any connection that fails decryption and keeps waiting.
- Only someone who can **see the QR code on your screen** can sync. Don't show it during a screen share.

## Merge rules

- Each entry has a unique id and an `updatedAt` time. When the same entry differs between devices, **the most recently edited version wins**.
- Deleting an entry leaves an encrypted, empty "deleted" marker, so the deletion reaches every device and the entry doesn't come back.
- If two devices edit the same entry between syncs, the later edit wins. This relies on the devices' clocks being roughly correct, which is automatic on phones and Windows.

## Messages

```
client → host : {"type":"push",   "device":"Pixel 8", "user":"ravi", "records":[R, ...]}
host → client : {"type":"merged", "device":"LAPTOP",  "records":[R, ...]}
            or {"type":"error",  "reason":"account", "message":"..."}
R = {"id","site","username","description","password","updatedAt": ms, "deleted": bool}
```

Implementations: `desktop/raksha_sync.py` (tested in `desktop/test_sync.py`) and `app/src/main/java/com/securevault/app/sync/DeviceSync.kt`.

## Troubleshooting

- **"Could not reach the other device"**: check both devices are on the *same* Wi-Fi. Guest networks and some office Wi-Fi block devices from talking to each other. A phone hotspot works: connect the laptop to the phone's hotspot.
- **Windows**: the first time, Windows Firewall asks whether to allow Raksha. Tick **Private networks** and click **Allow**. If your Wi-Fi is set as a *Public* network, switch it to *Private* in Windows Settings → Network.
- **Nothing happens after scanning**: the code has expired (3 minutes). Click Sync again to get a new code.

## Sharing with another person (`raksha-share://v1`)

Sharing works like sync, but it is meant for **different** user IDs and carries only the entries each person picks.

- QR: `raksha-share://v1?h=..&p=..&k=..&n=<device>&u=<user>`. Same framing as sync, but with AAD `raksha-share-v1|C` / `raksha-share-v1|S`, so share and sync messages can never be mixed up.
- Both directions happen in one exchange, and either list may be empty:
  ```
  client → host : {"type":"share", "device":..., "user":..., "items":[{site,username,password,description}]}
  host → client : {"type":"share", "device":..., "user":..., "items":[...]}
  ```
- Before sending anything, the sender must re-enter their master password.
- Received items stay in memory only. The receiver ticks which ones to keep, and those are saved as **new, independent entries** with "shared by <user>" added to the description. Exact duplicates (same site, username and password) are skipped.

Implementations: `ShareHost` / `share_as_client` in `desktop/raksha_sync.py` (tested in `desktop/test_share.py`), and `SyncProtocol.ShareHost` / `shareAsClient` in `DeviceSync.kt`.
