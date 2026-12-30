<p align="center"><img src="docs/raksha-logo.png" width="160" alt="Raksha logo"></p>

<h1 align="center">रक्षा · Raksha</h1>
<p align="center"><i>Sanskrit for "protection, safeguarding"</i></p>

A private, offline password manager for **Android phones, tablets and Windows laptops**.

![Raksha on Android](docs/raksha-android-screens.png)

![Raksha on Windows](docs/raksha-windows-screens.png)

For each account you save:

| Field | Example |
|---|---|
| **Site / App name** | SBI Net Banking |
| **Username** | ravi.k@gmail.com |
| **Password** | *(encrypted automatically)* |
| **Description** – what it is & where to use it | Personal savings account. Use on onlinesbi.sbi and the YONO app. |

Passwords are always shown as `••••••••••`. Tap **View** and enter your **master password** to see the real one.

---

## Features

- **Multiple users per device**: each person signs in with their own **user ID and master password**. Every account has its own separately encrypted vault, so nobody can see anyone else's passwords.
- **Automatic encryption**: every field is encrypted with AES-256-GCM the moment you tap Save.
- **View button with re-check**: you must type your master password to reveal a password. It hides again after 30 seconds.
- **Copy button**: copied passwords are marked sensitive and wiped from the clipboard after 30 seconds.
- **Auto-lock**: the app locks as soon as you switch away from it, and you can tap 🔒 to lock it any time.
- **Brute-force protection**: after 5 wrong attempts you get a timeout (30 s, then 60 s, 120 s… up to 15 min).
- **Screenshot blocking**: screenshots, screen recording and the recent-apps preview are blocked.
- **Share chosen passwords with another person** (for example the family Netflix or the home Wi-Fi): tick what to send and scan each other's QR code. Both people can send in one step, and each reviews what they received before saving.
- **Sync between phone, tablet and laptop by scanning a QR code**: devices connect directly over your Wi-Fi with one-time end-to-end encryption. There is no cloud and no account, and nothing is sent to any server.
- **Search** across site, username and description.
- **Strong password generator**.
- **Encrypted backup and restore**, so you can move to a new phone or recover after reinstalling.
- **Change master password** at any time.
- **Phone and tablet layouts**: one column on phones, 2–3 columns on tablets. Light and dark mode, using Material You colours on Android 12+.
- Works on Android 8.0 or newer.

## Multiple users

- **Create account** asks for a user ID (3–32 characters: letters, numbers, `. _ - @`; capital letters don't matter) and a master password.
- **Sign in** asks for your user ID and master password. A wrong user ID and a wrong password give the same error, so the app doesn't reveal which accounts exist.
- Each account is a separate vault file. Its name is a hash of the user ID, and it is encrypted with that user's own master password.
- Wrong-password timeouts are counted per account.
- **Settings → Delete my account** permanently removes your account (master password required). Other users are not affected.
- Backup and restore work per account. Restoring a backup replaces only the signed-in user's passwords.

## How the encryption works

```
master password ──PBKDF2-HMAC-SHA256 (600,000 rounds, random salt)──▶ password key
password key ──AES-256-GCM──▶ unlocks the random 256-bit vault key
vault key ──AES-256-GCM (new random IV each time)──▶ site, username, password, description
```

- The master password and the keys are **never stored**. The vault key lives in memory only while the app is unlocked, and is erased when it locks.
- AES-GCM is authenticated encryption, so tampered data or a wrong password is always detected.
- The vault is a single file in the app's private storage. It is written atomically and excluded from Google cloud backup.
- All the cryptography is in one short file: `app/src/main/java/com/securevault/app/crypto/CryptoManager.kt`.

> ⚠️ **A forgotten master password cannot be recovered.** Nobody can recover it, including you as the developer. Write it down somewhere safe and export backups regularly.

---

## 1. Upload to GitHub

```bash
cd Raksha
git init
git add .
git commit -m "Raksha password manager"
git branch -M main
git remote add origin https://github.com/<your-username>/Raksha.git
git push -u origin main
```

👉 **Make the repository Private.** The code holds no secrets, but there is no reason to publish it.

## 2. Get the APK (GitHub builds it for you)

Every push starts the **Build Android APK** workflow.

1. On GitHub, open your repo → **Actions** → the latest run.
2. Under **Artifacts**, download **Raksha-apk**. It is a zip file that contains `Raksha.apk`.

**Easier for phones:** create a tag, and the APK will be attached to a GitHub **Release**:

```bash
git tag v1.0.0
git push origin v1.0.0
```

Then open **Releases** on your phone and tap `Raksha.apk`.

## 3. Install on your phone / tablet

1. Copy or download `Raksha.apk` onto the device.
2. Tap the file. If Android asks, allow **Install unknown apps** for your browser or file manager.
3. Open **Raksha**, tap **Create account**, and choose a user ID and master password. Other people using the same device can create their own accounts.

Repeat on each device. Each device keeps its own vault. To copy your passwords to another device, use **Settings → Export encrypted backup** on the first device and **Restore from backup** on the second.

---

## Signing (do this once – strongly recommended)

Android only lets you **update** an app if the new APK has the same signature as the old one.

- **Without signing secrets**, GitHub builds a *debug* APK with a different random key every time. Each update will then fail with "App not installed", and you would have to uninstall the app, which **deletes your passwords** unless you exported a backup.
- **With your own key**, every build is a signed release APK, and updates install over the old version with your data kept.

### Create your key

Run this on any computer with Java installed. Android Studio includes Java: on Windows, `keytool` is in `C:\Program Files\Android\Android Studio\jbr\bin`.

```bash
keytool -genkeypair -v -keystore raksha.jks -alias raksha \
        -keyalg RSA -keysize 4096 -validity 10000
```

Choose a strong password and remember it. **Keep `raksha.jks` safe and never commit it to git.** `.gitignore` already blocks it.

Convert the key to text for GitHub:

```bash
# macOS / Linux
base64 -w0 raksha.jks > keystore.txt      # on macOS: base64 -i raksha.jks -o keystore.txt
# Windows PowerShell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("raksha.jks")) | Out-File keystore.txt
```

### Add 4 secrets on GitHub

Go to your repo → **Settings → Secrets and variables → Actions → New repository secret**:

| Name | Value |
|---|---|
| `KEYSTORE_BASE64` | contents of `keystore.txt` |
| `SIGNING_STORE_PASSWORD` | the keystore password |
| `SIGNING_KEY_ALIAS` | `raksha` |
| `SIGNING_KEY_PASSWORD` | the key password (same as above if you pressed Enter) |

Push again or re-run the workflow. You now get a signed release APK.

> If you already installed a debug build: export a backup, uninstall, install the signed APK, then restore.

---

## 🔄 Sync between phone, tablet and laptop (QR code)

Keep the same passwords on all your devices.

**Phone/tablet ↔ laptop**
1. Connect both devices to the same Wi-Fi.
2. On the laptop, click **📱 Sync devices**. A QR code appears.
3. On the phone or tablet, open **Settings → Sync devices → Scan QR code** and point the camera at the laptop screen.
4. A few seconds later both devices show "Synced with …" and have the same passwords.

**Phone ↔ tablet:** on one device tap **Show QR code**, and on the other tap **Scan QR code**.

- Passwords added or changed on either device are copied to the other. Where the same entry differs, the most recent edit wins, and deletions sync too.
- Sign in to the **same user ID** on both devices. Sync refuses to mix accounts: if Ravi scans a code shown under Priya's account, nothing is synced. The master passwords on the two devices can be different.
- The QR code holds a one-time encryption key, so only a device that has *seen your screen* can sync. The code expires after 3 minutes.
- The first time on Windows, allow Raksha through the firewall on **Private networks**.

![Sync flow](docs/raksha-sync-screens.png)

For technical details and troubleshooting, see [docs/SYNC.md](docs/SYNC.md).

## 🤝 Share passwords with another person

Use this to give someone else (a different user ID) only the passwords you choose, and receive theirs at the same time.

1. Both people open **Share** (🤝 on the laptop's top bar, or the share icon on the phone).
2. Each person ticks the passwords they want to send. Ticking none is fine if you only want to receive.
3. One person taps **Show my QR code**; the other taps **Scan their QR code**. If either person is sending something, they confirm with their master password first.
4. Each person sees what they received, unticks anything they don't want, and taps **Save selected**. Nothing is saved without this step.

- Saved passwords are **independent copies** in the receiver's account, labelled "shared by ravi". Later edits are not shared automatically; share again if needed.
- Anything you don't tick stays private. In the example below, Priya's bank password is never sent.
- This uses the same one-time AES-256 encryption over your Wi-Fi as Sync. A share code and a sync code can't be mixed up.
- The laptop can only **show** a code (it has no camera), so one of the two people needs a phone or tablet.

![Sharing](docs/raksha-share-screens.png)

## Windows laptop / desktop version (Raksha.exe)

The `desktop/` folder contains the Windows version. It has the same features and uses the **same encrypted vault format** as the phone app.

**Get the exe:** the same GitHub workflow also builds `Raksha.exe` on a Windows machine:

- **Actions** → latest run → **Artifacts** → **Raksha-windows-exe**, or
- push a `v*` tag and download `Raksha.exe` from **Releases**. The Release includes both the APK and the exe.

**Install:** no installer is needed. Copy `Raksha.exe` anywhere (for example your Desktop) and double-click it.

> Windows SmartScreen may say "Windows protected your PC", because the exe is not code-signed. Click **More info → Run anyway**. This only happens the first time.

**Differences from the phone app:**

- Each user's vault is stored in `%APPDATA%\Raksha\users\` as a separate encrypted file.
- The app locks when you **minimise** it or after **5 minutes** without use, instead of every time you switch windows.
- On Windows 10 (version 2004) and later, the window is hidden from screenshots, screen recording and screen sharing (Teams, Zoom, Meet).

**Move your passwords between phone and laptop:** on one device, use **Settings → Export encrypted backup**. On the other, use **Settings → Restore from backup** and enter the master password the backup was made with. You can copy the file over Google Drive, USB or email; it is safe because it is fully encrypted.

**Run from source (optional):**

```bash
cd desktop
pip install -r requirements.txt
python raksha_desktop.py          # run the app
python test_vault.py              # run the encryption tests
python test_sync.py               # run the sync tests (two vaults over a real network socket)
python test_users.py              # multi-user accounts
python test_share.py              # sharing between two different users
```

## Build locally (optional)

Open the folder in **Android Studio** (Ladybug or newer), wait for Gradle sync, and press ▶ Run. You can also run:

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

## Logo

The logo is a gold shield (*rakshā*, protection) holding a lotus with a keyhole at its heart. The source files are `docs/raksha-logo.svg` and `docs/raksha-logo.png` (512×512). The app icon is an adaptive vector icon, so it stays sharp on every phone and tablet and supports Android 13+ themed icons.

## Project layout

```
desktop/                     # Windows version (Python + Qt): raksha_desktop.py, raksha_vault.py
app/src/main/java/com/securevault/app/
├── MainActivity.kt          # screenshot blocking, auto-lock on leave
├── VaultViewModel.kt        # app logic, lockout, clipboard auto-clear
├── crypto/
│   ├── CryptoManager.kt     # PBKDF2 + AES-256-GCM
│   └── PasswordGenerator.kt
├── data/
│   └── VaultRepository.kt   # encrypted vault file, backup/restore
└── ui/                      # Jetpack Compose screens
```
