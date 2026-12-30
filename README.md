<p align="center"><img src="docs/raksha-logo.png" width="160" alt="Raksha logo"></p>

<h1 align="center">रक्षा · Raksha</h1>
<p align="center"><i>Sanskrit for "protection, safeguarding"</i></p>

A private, offline password manager for Android phones **and** tablets.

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

- **Automatic encryption**: every field is encrypted with AES-256-GCM the moment you tap Save.
- **View button with re-check**: you must type your master password to reveal a password. It hides again after 30 seconds.
- **Copy button**: copied passwords are marked sensitive and wiped from the clipboard after 30 seconds.
- **Auto-lock**: the app locks as soon as you switch away from it, and you can tap 🔒 to lock it any time.
- **Brute-force protection**: after 5 wrong attempts you get a timeout (30 s, then 60 s, 120 s… up to 15 min).
- **Screenshot blocking**: screenshots, screen recording and the recent-apps preview are blocked.
- **No internet permission**: the app has no way to send your data anywhere.
- **Search** across site, username and description.
- **Strong password generator**.
- **Encrypted backup and restore**, so you can move to a new phone or recover after reinstalling.
- **Change master password** at any time.
- **Phone and tablet layouts**: one column on phones, 2–3 columns on tablets. Light and dark mode, using Material You colours on Android 12+.
- Works on Android 8.0 or newer.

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
3. Open **Raksha** and create your master password.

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

## Build locally (optional)

Open the folder in **Android Studio** (Ladybug or newer), wait for Gradle sync, and press ▶ Run. You can also run:

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

## Logo

The logo is a gold shield (*rakshā*, protection) holding a lotus with a keyhole at its heart. The source files are `docs/raksha-logo.svg` and `docs/raksha-logo.png` (512×512). The app icon is an adaptive vector icon, so it stays sharp on every phone and tablet and supports Android 13+ themed icons.

## Project layout

```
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
