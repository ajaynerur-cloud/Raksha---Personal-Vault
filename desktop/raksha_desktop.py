"""
रक्षा · Raksha – password manager for Windows laptops/desktops.

Same features and same encrypted vault format as the Android app.
Run:  python raksha_desktop.py      Build exe:  see desktop/README in the main README.
"""
from __future__ import annotations

import json
import sys
import time
from contextlib import contextmanager
from datetime import date
from pathlib import Path

import socket

import qrcode
from PySide6.QtCore import QByteArray, QEvent, QObject, Qt, QTimer, Signal
from PySide6.QtGui import QColor, QFont, QGuiApplication, QIcon, QPainter, QPixmap
from PySide6.QtSvg import QSvgRenderer
from PySide6.QtWidgets import (
    QApplication, QDialog, QFileDialog, QFrame, QGridLayout, QHBoxLayout, QLabel, QLineEdit, QListWidget,
    QListWidgetItem,
    QMainWindow, QMessageBox, QPlainTextEdit, QPushButton, QScrollArea, QSizePolicy,
    QStackedWidget, QToolButton, QVBoxLayout, QWidget,
)

from raksha_sync import ShareHost, SyncHost
from raksha_vault import (ITERATIONS, Entry, Vault, any_user_exists, app_dir, derive_key, generate_password,
                          normalize_user,
                          user_id_error, user_key, vault_path_for)

APP_NAME = "Raksha"
REVEAL_SECONDS = 30
CLIPBOARD_SECONDS = 30
IDLE_LOCK_MINUTES = 5
FREE_ATTEMPTS = 5
MIN_MASTER = 8

LOGO_SVG = b"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">
<defs><radialGradient id="bg" cx="54" cy="40" r="80" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#5A1846"/><stop offset="1" stop-color="#1C0A2E"/></radialGradient>
<linearGradient id="g" x1="54" y1="24" x2="54" y2="85" gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#FFE3A3"/><stop offset="0.5" stop-color="#F0B84A"/><stop offset="1" stop-color="#C98A1E"/></linearGradient></defs>
<path fill="url(#bg)" d="M24,0 L84,0 A24,24 0 0 1 108,24 L108,84 A24,24 0 0 1 84,108 L24,108 A24,24 0 0 1 0,84 L0,24 A24,24 0 0 1 24,0 Z"/>
<path fill="url(#g)" d="M54,24 C61,29 69,31 77,31 L77,52 C77,68 67,79 54,85 C41,79 31,68 31,52 L31,31 C39,31 47,29 54,24 Z"/>
<path fill="#2A0E3A" d="M54,28.6 C60.5,33 67,34.6 73.4,34.9 L73.4,52 C73.4,65.6 65,75.6 54,80.9 C43,75.6 34.6,65.6 34.6,52 L34.6,34.9 C41,34.6 47.5,33 54,28.6 Z"/>
<path fill="url(#g)" d="M54,64 C47,64 40.5,60.5 38,53.5 C45,52.5 50.5,57 54,64 Z"/><path fill="url(#g)" d="M54,64 C61,64 67.5,60.5 70,53.5 C63,52.5 57.5,57 54,64 Z"/>
<path fill="url(#g)" d="M54,63 C49.5,60 44.5,54 44,46 C49.5,48.5 53,54.5 54,63 Z"/><path fill="url(#g)" d="M54,63 C58.5,60 63.5,54 64,46 C58.5,48.5 55,54.5 54,63 Z"/>
<path fill="url(#g)" d="M54,38.5 C59.5,45 60,55 54,63 C48,55 48.5,45 54,38.5 Z"/><path fill="url(#g)" d="M54,59.6 A2.6,2.6 0 1 1 54,64.8 A2.6,2.6 0 1 1 54,59.6 Z"/>
<path fill="url(#g)" d="M54,32.2 A1.4,1.4 0 1 1 54,35 A1.4,1.4 0 1 1 54,32.2 Z"/>
<path fill="#2A0E3A" d="M54,46.3 A2.6,2.6 0 1 1 54,51.5 A2.6,2.6 0 1 1 54,46.3 Z M52.9,50.6 L55.1,50.6 L55.9,56.6 L52.1,56.6 Z"/>
<path fill="none" stroke="url(#g)" stroke-width="1.6" stroke-linecap="round" d="M43,68.5 Q54,72.5 65,68.5"/></svg>"""

STYLE = """
* { font-family: 'Segoe UI', 'Nirmala UI', 'Noto Sans', 'Noto Sans Devanagari', sans-serif; font-size: 10.5pt; color: #201A1C; }
QMainWindow, QDialog, #page { background: #FFF8F6; }
QLabel#title { font-size: 30pt; font-weight: 600; color: #6B1E4A; }
QLabel#tag { font-size: 9.5pt; letter-spacing: 2px; font-weight: 600; color: #4F4448; }
QLabel#muted { color: #6E5F66; }
QLabel#error { color: #B3261E; }
QPushButton#link { background: transparent; color: #6B1E4A; padding: 4px; text-decoration: underline; font-weight: 500; }
QLabel#userChip { background: #F3E4EA; color: #3D0727; border-radius: 12px; padding: 4px 12px; font-weight: 600; }
QLabel#brand { font-size: 17pt; font-weight: 600; color: #3D0727; }
QLabel#brandSmall { font-size: 11pt; color: #82737A; font-weight: 600; }
QLabel#h2 { font-size: 14pt; font-weight: 600; color: #3D0727; }
QLineEdit, QPlainTextEdit { background: white; border: 1px solid #B9A9B0; border-radius: 8px; padding: 8px 10px; selection-background-color: #F0B84A; }
QLineEdit:focus, QPlainTextEdit:focus { border: 2px solid #6B1E4A; padding: 7px 9px; }
QPushButton { border-radius: 18px; padding: 8px 18px; font-weight: 600; background: #F3E4EA; color: #6B1E4A; border: none; }
QPushButton:hover { background: #EBD3DD; }
QPushButton#primary { background: #6B1E4A; color: white; }
QPushButton#primary:hover { background: #561339; }
QPushButton#primary:disabled { background: #C9AEBB; }
QPushButton#flat { background: transparent; padding: 4px 10px; border-radius: 14px; }
QPushButton#flat:hover { background: #F3E4EA; }
QPushButton#danger { background: transparent; color: #B3261E; padding: 4px 10px; border-radius: 14px; }
QPushButton#danger:hover { background: #F9DEDC; }
QToolButton { border: none; color: #6B1E4A; font-weight: 600; padding: 4px 8px; background: transparent; }
QFrame#card { background: #FBF1F4; border: 1px solid #EEDCE3; border-radius: 14px; }
QFrame#card:hover { border: 1px solid #D9B8C6; }
QLabel#avatar { background: #FFD8E8; color: #3D0727; border-radius: 21px; font-size: 13pt; font-weight: 600; }
QLabel#site { font-size: 12.5pt; font-weight: 600; }
QLabel#fieldLabel { font-size: 8.5pt; font-weight: 600; color: #6B1E4A; }
QLabel#mono { font-family: Consolas, 'DejaVu Sans Mono', monospace; font-size: 11.5pt; }
QFrame#warn { background: #F9DEDC; border-radius: 10px; }
QFrame#header { background: #FFF8F6; border-bottom: 1px solid #EEDCE3; }
QScrollArea { border: none; background: #FFF8F6; }
QListWidget { background: white; border: 1px solid #E3D3DA; border-radius: 10px; padding: 4px; }
QListWidget::item { padding: 8px 6px; border-bottom: 1px solid #F3E9ED; }
QListWidget::item:selected { background: #FBEFF3; color: #201A1C; }
"""


def logo_pixmap(size: int) -> QPixmap:
    ratio = QGuiApplication.primaryScreen().devicePixelRatio() if QGuiApplication.primaryScreen() else 1.0
    pm = QPixmap(int(size * ratio), int(size * ratio))
    pm.fill(Qt.transparent)
    painter = QPainter(pm)
    QSvgRenderer(QByteArray(LOGO_SVG)).render(painter)
    painter.end()
    pm.setDevicePixelRatio(ratio)
    return pm


def logo_label(size: int) -> QLabel:
    lbl = QLabel()
    lbl.setPixmap(logo_pixmap(size))
    lbl.setFixedSize(size, size)
    return lbl


def label(text: str, name: str | None = None, wrap: bool = False) -> QLabel:
    lbl = QLabel(text)
    if name:
        lbl.setObjectName(name)
    lbl.setWordWrap(wrap)
    return lbl


def button(text: str, name: str | None = None, slot=None) -> QPushButton:
    b = QPushButton(text)
    if name:
        b.setObjectName(name)
    b.setCursor(Qt.PointingHandCursor)
    if slot:
        b.clicked.connect(slot)
    return b


@contextmanager
def busy_cursor():
    QApplication.setOverrideCursor(Qt.WaitCursor)
    QApplication.processEvents()
    try:
        yield
    finally:
        QApplication.restoreOverrideCursor()


class PasswordEdit(QWidget):
    """Password field with a Show/Hide toggle."""

    def __init__(self, placeholder: str = ""):
        super().__init__()
        lay = QHBoxLayout(self)
        lay.setContentsMargins(0, 0, 0, 0)
        lay.setSpacing(6)
        self.edit = QLineEdit()
        self.edit.setEchoMode(QLineEdit.Password)
        self.edit.setPlaceholderText(placeholder)
        self.toggle = QToolButton()
        self.toggle.setText("Show")
        self.toggle.setCheckable(True)
        self.toggle.setCursor(Qt.PointingHandCursor)
        self.toggle.toggled.connect(self._toggled)
        lay.addWidget(self.edit, 1)
        lay.addWidget(self.toggle)

    def _toggled(self, on: bool):
        self.edit.setEchoMode(QLineEdit.Normal if on else QLineEdit.Password)
        self.toggle.setText("Hide" if on else "Show")

    def text(self) -> str:
        return self.edit.text()

    def setText(self, t: str):
        self.edit.setText(t)

    def clear(self):
        self.edit.clear()


# --------------------------------------------------------------------------- security state

class Security:
    """Wrong-password lockout, persisted next to the vault."""

    def __init__(self, path: Path):
        self.path = path

    def _load(self) -> dict:
        try:
            return json.loads(self.path.read_text())
        except Exception:
            return {"failed": 0, "lockUntil": 0}

    def _save(self, d: dict):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.path.write_text(json.dumps(d))

    def remaining(self) -> int:
        return max(0, int(self._load().get("lockUntil", 0) - time.time()))

    def fail(self) -> str:
        d = self._load()
        n = int(d.get("failed", 0)) + 1
        lock = min(30 << min(n - FREE_ATTEMPTS, 5), 900) if n >= FREE_ATTEMPTS else 0
        self._save({"failed": n, "lockUntil": time.time() + lock})
        if lock:
            return f"Wrong master password. Locked for {lock} seconds."
        return f"Wrong master password. {FREE_ATTEMPTS - n} attempt(s) left before a timeout."

    def reset(self):
        self._save({"failed": 0, "lockUntil": 0})

    def attempt(self, check) -> str | None:
        """Runs check() -> bool with lockout. Returns an error message, or None on success."""
        wait = self.remaining()
        if wait > 0:
            return f"Too many wrong attempts. Try again in {wait + 1} seconds."
        with busy_cursor():
            ok = check()
        if ok:
            self.reset()
            return None
        return self.fail()


# --------------------------------------------------------------------------- dialogs

class MasterPasswordDialog(QDialog):
    def __init__(self, parent, title: str, message: str, confirm: str, check):
        super().__init__(parent)
        self.setWindowTitle(title)
        self.setMinimumWidth(420)
        self.check = check
        lay = QVBoxLayout(self)
        lay.setContentsMargins(24, 22, 24, 18)
        lay.setSpacing(10)
        lay.addWidget(label(title, "h2"))
        lay.addWidget(label(message, "muted", wrap=True))
        self.pw = PasswordEdit("Master password")
        self.pw.edit.returnPressed.connect(self._ok)
        lay.addWidget(self.pw)
        self.err = label("", "error", wrap=True)
        self.err.hide()
        lay.addWidget(self.err)
        row = QHBoxLayout()
        row.addStretch(1)
        row.addWidget(button("Cancel", "flat", self.reject))
        row.addWidget(button(confirm, "primary", self._ok))
        lay.addLayout(row)
        self.pw.edit.setFocus()

    def _ok(self):
        if not self.pw.text():
            return
        error = self.check(self.pw.text())
        if error:
            self.err.setText(error)
            self.err.show()
            self.pw.edit.selectAll()
        else:
            self.accept()


class EditDialog(QDialog):
    def __init__(self, parent, entry: Entry | None):
        super().__init__(parent)
        self.entry = entry
        self.setWindowTitle("Add password" if entry is None else "Edit password")
        self.setMinimumWidth(520)
        lay = QVBoxLayout(self)
        lay.setContentsMargins(26, 22, 26, 20)
        lay.setSpacing(6)
        lay.addWidget(label(self.windowTitle(), "h2"))

        self.site = QLineEdit(entry.site if entry else "")
        self.site.setPlaceholderText("e.g. Gmail, Netflix, SBI Net Banking")
        self.user = QLineEdit(entry.username if entry else "")
        self.user.setPlaceholderText("Username, email or phone")
        self.pw = PasswordEdit("Password" if entry is None else "Leave empty to keep the current password")
        self.desc = QPlainTextEdit(entry.description if entry else "")
        self.desc.setPlaceholderText("e.g. Personal savings account. Use on onlinesbi.sbi and the YONO app.")
        self.desc.setFixedHeight(90)

        for text, w in (("Site / App name *", self.site), ("Username / Email / Phone", self.user),
                        ("Password *" if entry is None else "New password", self.pw)):
            lay.addSpacing(4)
            lay.addWidget(label(text, "fieldLabel"))
            lay.addWidget(w)
        gen = button("✨  Generate a strong password", "flat", self._generate)
        gen_row = QHBoxLayout()
        gen_row.addWidget(gen)
        gen_row.addStretch(1)
        lay.addLayout(gen_row)
        lay.addWidget(label("Description – what is it & where to use it", "fieldLabel"))
        lay.addWidget(self.desc)
        self.err = label("", "error")
        self.err.hide()
        lay.addWidget(self.err)
        lay.addSpacing(4)
        lay.addWidget(label("🔒  Everything is encrypted with AES-256 the moment you click Save.", "muted"))
        row = QHBoxLayout()
        row.addStretch(1)
        row.addWidget(button("Cancel", "flat", self.reject))
        row.addWidget(button("Save", "primary", self._save))
        lay.addSpacing(6)
        lay.addLayout(row)

    def _generate(self):
        self.pw.setText(generate_password())
        self.pw.toggle.setChecked(True)

    def _save(self):
        if not self.site.text().strip():
            self.err.setText("Please enter the site or app name.")
        elif self.entry is None and not self.pw.text():
            self.err.setText("Please enter a password.")
        else:
            self.accept()
            return
        self.err.show()

    def values(self):
        return (self.site.text().strip(), self.user.text().strip(), self.pw.text() or None,
                self.desc.toPlainText().strip())


# --------------------------------------------------------------------------- pages

def centered_column(width: int = 440) -> tuple[QWidget, QVBoxLayout]:
    page = QWidget()
    page.setObjectName("page")
    outer = QHBoxLayout(page)
    outer.addStretch(1)
    col = QWidget()
    col.setFixedWidth(width)
    lay = QVBoxLayout(col)
    lay.setSpacing(12)
    outer.addWidget(col)
    outer.addStretch(1)
    return page, lay


def brand_block(lay: QVBoxLayout, subtitle: str):
    lay.addStretch(1)
    logo = logo_label(120)
    lay.addWidget(logo, 0, Qt.AlignHCenter)
    t = label("रक्षा", "title")
    t.setAlignment(Qt.AlignHCenter)
    lay.addWidget(t)
    tag = label("RAKSHA · YOUR PASSWORDS, PROTECTED", "tag")
    tag.setAlignment(Qt.AlignHCenter)
    lay.addWidget(tag)
    s = label(subtitle, "muted", wrap=True)
    s.setAlignment(Qt.AlignHCenter)
    lay.addWidget(s)
    lay.addSpacing(6)


class CreateAccountPage(QWidget):
    def __init__(self, win: "MainWindow"):
        super().__init__()
        self.win = win
        page, lay = centered_column()
        QVBoxLayout(self).addWidget(page)
        brand_block(lay, "Create your account. Each person on this computer has their own user ID, "
                         "master password and separately encrypted passwords.")
        self.user = QLineEdit()
        self.user.setPlaceholderText("User ID (e.g. ravi)")
        self.pw = PasswordEdit("Master password (at least 8 characters)")
        self.confirm = PasswordEdit("Confirm master password")
        self.confirm.edit.returnPressed.connect(self._create)
        self.err = label("", "error", wrap=True)
        self.err.hide()
        warn = QFrame()
        warn.setObjectName("warn")
        wl = QVBoxLayout(warn)
        wl.addWidget(label("⚠  There is no way to recover a forgotten master password. Write it down and keep it safe.",
                           wrap=True))
        for w in (self.user, self.pw, self.confirm, self.err, warn):
            lay.addWidget(w)
        lay.addWidget(button("Create account", "primary", self._create))
        self.signin_link = button("Already have an account? Sign in", "link", win.show_sign_in)
        lay.addWidget(self.signin_link, 0, Qt.AlignHCenter)
        lay.addStretch(2)

    def reset(self):
        for w in (self.user, self.pw, self.confirm):
            w.clear()
        self.err.hide()
        self.signin_link.setVisible(any_user_exists(self.win.root))
        self.user.setFocus()

    def _create(self):
        uid = normalize_user(self.user.text())
        path = vault_path_for(uid, self.win.root)
        if user_id_error(uid):
            self.err.setText(user_id_error(uid))
        elif path.exists():
            self.err.setText(f'The user ID "{uid}" is already taken on this computer.')
        elif len(self.pw.text()) < MIN_MASTER:
            self.err.setText(f"Use at least {MIN_MASTER} characters for the master password.")
        elif self.pw.text() != self.confirm.text():
            self.err.setText("Passwords do not match.")
        else:
            vault = Vault(path)
            with busy_cursor():
                vault.create(self.pw.text())
            self.win.signed_in(uid, vault)
            return
        self.err.show()


class SignInPage(QWidget):
    def __init__(self, win: "MainWindow"):
        super().__init__()
        self.win = win
        page, lay = centered_column()
        QVBoxLayout(self).addWidget(page)
        brand_block(lay, "Sign in with your user ID and master password.")
        self.user = QLineEdit()
        self.user.setPlaceholderText("User ID")
        self.user.returnPressed.connect(lambda: self.pw.edit.setFocus())
        self.pw = PasswordEdit("Master password")
        self.pw.edit.returnPressed.connect(self._sign_in)
        self.err = label("", "error", wrap=True)
        self.err.hide()
        lay.addWidget(self.user)
        lay.addWidget(self.pw)
        lay.addWidget(self.err)
        lay.addWidget(button("Sign in", "primary", self._sign_in))
        lay.addWidget(button("New user? Create an account", "link", win.show_create_account), 0, Qt.AlignHCenter)
        lay.addStretch(2)

    def reset(self, user_id: str = ""):
        self.user.setText(user_id)
        self.pw.clear()
        self.err.hide()
        (self.pw.edit if user_id else self.user).setFocus()

    def _sign_in(self):
        uid = normalize_user(self.user.text())
        if not uid or not self.pw.text():
            return
        path = vault_path_for(uid, self.win.root)
        vault = Vault(path)
        security = self.win.security_for(uid)
        # Same message for unknown user and wrong password, so user IDs can't be guessed.
        pw = self.pw.text()

        def check() -> bool:
            if not path.exists():
                derive_key(pw, b"\0" * 16, ITERATIONS)  # same delay as a real attempt
                return False
            return vault.unlock(pw)

        error = security.attempt(check)
        if error:
            self.err.setText(error.replace("Wrong master password", "Wrong user ID or master password"))
            self.err.show()
            self.pw.edit.selectAll()
            self.pw.edit.setFocus()
        else:
            self.win.signed_in(uid, vault)


class EntryCard(QFrame):
    def __init__(self, home: "HomePage", e: Entry, revealed: str | None):
        super().__init__()
        self.setObjectName("card")
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Maximum)
        lay = QVBoxLayout(self)
        lay.setContentsMargins(16, 14, 12, 12)
        lay.setSpacing(6)

        top = QHBoxLayout()
        av = label((e.site.strip()[:1] or "?").upper(), "avatar")
        av.setFixedSize(42, 42)
        av.setAlignment(Qt.AlignCenter)
        top.addWidget(av)
        top.addSpacing(6)
        site = label(e.site, "site")
        site.setTextInteractionFlags(Qt.TextSelectableByMouse)
        top.addWidget(site, 1)
        top.addWidget(button("Edit", "flat", lambda: home.edit(e)))
        top.addWidget(button("Delete", "danger", lambda: home.delete(e)))
        lay.addLayout(top)

        if e.description:
            d = label(e.description, "muted", wrap=True)
            d.setTextInteractionFlags(Qt.TextSelectableByMouse)
            lay.addWidget(d)

        def field(title: str, value_widget: QWidget, *buttons: QPushButton):
            row = QHBoxLayout()
            col = QVBoxLayout()
            col.setSpacing(0)
            col.addWidget(label(title, "fieldLabel"))
            col.addWidget(value_widget)
            row.addLayout(col, 1)
            for b in buttons:
                row.addWidget(b)
            lay.addLayout(row)

        user = label(e.username or "—")
        user.setTextInteractionFlags(Qt.TextSelectableByMouse)
        field("Username", user, *([button("Copy", "flat", lambda: home.copy(e.username, False))] if e.username else []))

        if revealed is None:
            field("Password", label("••••••••••"), button("👁  View", "flat", lambda: home.view(e)))
        else:
            pw = label(revealed, "mono")
            pw.setTextInteractionFlags(Qt.TextSelectableByMouse)
            field("Password", pw, button("Copy", "flat", lambda: home.copy(revealed, True)),
                  button("Hide", "flat", lambda: home.hide(e.id)))
            lay.addWidget(label(f"Hides automatically in {REVEAL_SECONDS} seconds", "muted"))


class HomePage(QWidget):
    def __init__(self, win: "MainWindow"):
        super().__init__()
        self.win = win
        self.revealed: dict[str, str] = {}
        self.hide_timers: dict[str, QTimer] = {}
        self.columns = 0

        root = QVBoxLayout(self)
        root.setContentsMargins(0, 0, 0, 0)
        root.setSpacing(0)

        header = QFrame()
        header.setObjectName("header")
        h = QHBoxLayout(header)
        h.setContentsMargins(20, 12, 20, 12)
        h.addWidget(logo_label(40))
        h.addSpacing(6)
        h.addWidget(label("रक्षा", "brand"))
        h.addWidget(label("Raksha", "brandSmall"))
        h.addSpacing(24)
        self.search = QLineEdit()
        self.search.setPlaceholderText("🔍  Search site, username or description")
        self.search.setClearButtonEnabled(True)
        self.search.textChanged.connect(self.refresh)
        h.addWidget(self.search, 1)
        h.addSpacing(12)
        h.addWidget(button("＋  Add password", "primary", lambda: self.edit(None)))
        h.addWidget(button("📱  Sync devices", None, win.open_sync))
        h.addWidget(button("🤝  Share", None, win.open_share))
        h.addWidget(button("Settings", None, win.open_settings))
        h.addSpacing(8)
        self.user_chip = label("", "userChip")
        h.addWidget(self.user_chip)
        h.addWidget(button("Sign out", None, win.lock))
        root.addWidget(header)

        self.scroll = QScrollArea()
        self.scroll.setWidgetResizable(True)
        self.body = QWidget()
        self.body.setObjectName("page")
        self.grid = QGridLayout(self.body)
        self.grid.setContentsMargins(20, 16, 20, 20)
        self.grid.setSpacing(14)
        self.scroll.setWidget(self.body)
        root.addWidget(self.scroll, 1)

    # -- rendering
    def resizeEvent(self, ev):
        super().resizeEvent(ev)
        cols = max(1, min(3, (self.width() - 40) // 380))
        if cols != self.columns:
            self.columns = cols
            self.refresh()

    def refresh(self):
        while self.grid.count():
            item = self.grid.takeAt(0)
            w = item.widget()
            if w:
                w.hide()
                w.setParent(None)
                w.deleteLater()
        if self.win.vault is None or not self.win.vault.is_unlocked:
            return
        self.user_chip.setText(f"👤  {self.win.user}")
        entries = self.win.vault.entries()
        q = self.search.text().strip().lower()
        shown = [e for e in entries if not q or q in e.site.lower() or q in e.username.lower()
                 or q in e.description.lower()]
        cols = max(1, self.columns)
        if not shown:
            box = QWidget()
            bl = QVBoxLayout(box)
            bl.addStretch(1)
            bl.addWidget(logo_label(84), 0, Qt.AlignHCenter)
            t = label("No passwords yet" if not entries else "No matches", "h2")
            t.setAlignment(Qt.AlignHCenter)
            bl.addWidget(t)
            s = label('Click "Add password" to save your first one.' if not entries
                      else f'Nothing matches "{self.search.text().strip()}".', "muted")
            s.setAlignment(Qt.AlignHCenter)
            bl.addWidget(s)
            bl.addStretch(1)
            self.grid.addWidget(box, 0, 0, 1, cols)
            self.grid.setRowStretch(0, 1)
            return
        for i, e in enumerate(shown):
            self.grid.addWidget(EntryCard(self, e, self.revealed.get(e.id)), i // cols, i % cols, Qt.AlignTop)
        for c in range(3):
            self.grid.setColumnStretch(c, 1 if c < cols else 0)
        for r in range(self.grid.rowCount() + 1):
            self.grid.setRowStretch(r, 0)
        self.grid.setRowStretch(self.grid.rowCount(), 1)

    def clear_secrets(self):
        self.revealed.clear()
        for t in self.hide_timers.values():
            t.stop()
        self.hide_timers.clear()
        self.search.clear()

    # -- actions
    def view(self, e: Entry):
        holder = {}

        def check(pw: str):
            def ok():
                if self.win.vault.verify(pw):
                    holder["pw"] = self.win.vault.reveal(e.id)
                    return True
                return False
            return self.win.security.attempt(ok)

        dlg = MasterPasswordDialog(self, "View password",
                                   f'Enter your master password to see the password for "{e.site}".', "View", check)
        if dlg.exec() == QDialog.Accepted and "pw" in holder:
            self.revealed[e.id] = holder["pw"]
            timer = QTimer(self)
            timer.setSingleShot(True)
            timer.timeout.connect(lambda: self.hide(e.id))
            timer.start(REVEAL_SECONDS * 1000)
            if e.id in self.hide_timers:
                self.hide_timers[e.id].stop()
            self.hide_timers[e.id] = timer
            self.refresh()

    def hide(self, entry_id: str):
        self.revealed.pop(entry_id, None)
        t = self.hide_timers.pop(entry_id, None)
        if t:
            t.stop()
        self.refresh()

    def copy(self, text: str, sensitive: bool):
        self.win.copy_to_clipboard(text, sensitive)

    def edit(self, e: Entry | None):
        dlg = EditDialog(self, e)
        if dlg.exec() == QDialog.Accepted:
            site, user, pw, desc = dlg.values()
            self.win.vault.upsert(e.id if e else None, site, user, pw, desc)
            self.win.toast("Saved – password encrypted")
            self.refresh()

    def delete(self, e: Entry):
        if QMessageBox.question(self, "Delete password", f'Delete "{e.site}"?\n\nThis cannot be undone.') \
                == QMessageBox.Yes:
            self.hide(e.id)
            self.win.vault.delete(e.id)
            self.refresh()


class SettingsDialog(QDialog):
    def __init__(self, win: "MainWindow"):
        super().__init__(win)
        self.win = win
        self.setWindowTitle("Settings")
        self.resize(640, 720)
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        body = QWidget()
        body.setObjectName("page")
        scroll.setWidget(body)
        outer.addWidget(scroll)
        lay = QVBoxLayout(body)
        lay.setContentsMargins(26, 22, 26, 22)
        lay.setSpacing(8)

        lay.addWidget(label(f"Signed in as  👤 {win.user}", "h2"))
        lay.addSpacing(8)
        lay.addWidget(label("Change master password", "h2"))
        self.cur = PasswordEdit("Current master password")
        self.new = PasswordEdit("New master password (at least 8 characters)")
        self.conf = PasswordEdit("Confirm new master password")
        for w in (self.cur, self.new, self.conf):
            lay.addWidget(w)
        self.err = label("", "error", wrap=True)
        self.err.hide()
        lay.addWidget(self.err)
        lay.addWidget(button("Change master password", "primary", self._change), 0, Qt.AlignLeft)

        lay.addSpacing(16)
        lay.addWidget(label("Backup & restore", "h2"))
        lay.addWidget(label("The backup file is fully encrypted and can only be opened with your master password. "
                            "Backups work across devices: restore a phone backup on this laptop, or the other way round.",
                            "muted", wrap=True))
        row = QHBoxLayout()
        row.addWidget(button("Export encrypted backup", None, self._export))
        row.addWidget(button("Restore from backup", None, self._import))
        row.addStretch(1)
        lay.addLayout(row)

        lay.addSpacing(16)
        lay.addWidget(label("How your passwords are protected", "h2"))
        lay.addWidget(label(
            "• Every entry is encrypted with AES-256-GCM.\n"
            "• The key comes from your master password (PBKDF2, 600,000 rounds) and is never stored.\n"
            f"• Viewing a password asks for your master password again; it hides after {REVEAL_SECONDS} s.\n"
            f"• Copied passwords are cleared from the clipboard after {CLIPBOARD_SECONDS} s.\n"
            f"• The app locks when minimised or after {IDLE_LOCK_MINUTES} minutes without use.\n"
            "• On Windows the window is hidden from screenshots and screen sharing.\n"
            "• Each user's passwords are in a separate file, encrypted with their own master password.\n"
            f"• Your vault is stored at: {win.vault.path}", "muted", wrap=True))

        lay.addSpacing(16)
        lay.addWidget(label("Delete my account", "h2"))
        lay.addWidget(label("Permanently deletes your account and all its passwords from this computer. "
                            "Other users are not affected. Export a backup first if you might need them.",
                            "muted", wrap=True))
        lay.addWidget(button("Delete my account…", "danger", self._delete_account), 0, Qt.AlignLeft)
        lay.addStretch(1)
        close = QHBoxLayout()
        close.setContentsMargins(26, 8, 26, 14)
        close.addStretch(1)
        close.addWidget(button("Close", "flat", self.accept))
        outer.addLayout(close)

    def _delete_account(self):
        def check(pw: str):
            return self.win.security.attempt(lambda: self.win.vault.verify(pw))

        dlg = MasterPasswordDialog(self, "Delete account?",
                                   f'This permanently deletes the account "{self.win.user}" and ALL its saved '
                                   "passwords from this computer. Enter your master password to confirm.",
                                   "Delete forever", check)
        if dlg.exec() == QDialog.Accepted:
            self.accept()
            self.win.delete_account()

    def _change(self):
        if len(self.new.text()) < MIN_MASTER:
            self.err.setText(f"New password: use at least {MIN_MASTER} characters.")
        elif self.new.text() != self.conf.text():
            self.err.setText("New passwords do not match.")
        else:
            error = self.win.security.attempt(lambda: self.win.vault.change_master(self.cur.text(), self.new.text()))
            if not error:
                for w in (self.cur, self.new, self.conf):
                    w.clear()
                self.err.hide()
                QMessageBox.information(self, "Done", "Master password changed.")
                return
            self.err.setText(error)
        self.err.show()

    def _export(self):
        path, _ = QFileDialog.getSaveFileName(self, "Export encrypted backup",
                                              str(Path.home() / f"raksha-backup-{date.today()}.json"),
                                              "Raksha backup (*.json)")
        if path:
            self.win.vault.export_to(Path(path))
            QMessageBox.information(self, "Backup saved", f"Encrypted backup saved to:\n{path}")

    def _import(self):
        path, _ = QFileDialog.getOpenFileName(self, "Restore from backup", str(Path.home()),
                                              "Raksha backup (*.json);;All files (*)")
        if not path:
            return
        data = Path(path).read_bytes()
        state = {}

        def check(pw: str):
            try:
                def ok():
                    res = self.win.vault.import_backup(data, pw)
                    state["done"] = res
                    return res
                return self.win.security.attempt(ok)
            except ValueError as ex:
                return str(ex)

        dlg = MasterPasswordDialog(self, "Restore backup?",
                                   "This REPLACES all passwords currently in the app with the ones in the backup. "
                                   "Enter the master password that was in use when the backup was made.",
                                   "Restore", check)
        if dlg.exec() == QDialog.Accepted and state.get("done"):
            self.accept()
            self.win.lock()
            self.win.toast("Backup restored. Sign in with the backup's master password.")


def qr_pixmap(text: str, size: int) -> QPixmap:
    qr = qrcode.QRCode(border=4, error_correction=qrcode.constants.ERROR_CORRECT_M)
    qr.add_data(text)
    qr.make(fit=True)
    matrix = qr.get_matrix()
    n = len(matrix)
    cell = max(1, size // n)
    pm = QPixmap(cell * n, cell * n)
    pm.fill(Qt.white)
    p = QPainter(pm)
    dark = QColor("#000000")  # plain black on white scans most reliably
    for y, row in enumerate(matrix):
        for x, on in enumerate(row):
            if on:
                p.fillRect(x * cell, y * cell, cell, cell, dark)
    p.end()
    return pm


class _SyncBridge(QObject):
    done = Signal(object, object, object)  # stats, peer, error (emitted from the network thread)


class SyncDialog(QDialog):
    """Shows a one-time QR code; a phone/tablet scans it and both devices merge their passwords."""

    def __init__(self, win: "MainWindow"):
        super().__init__(win)
        self.win = win
        self.setWindowTitle("Sync devices")
        self.setMinimumWidth(500)
        lay = QVBoxLayout(self)
        lay.setContentsMargins(28, 22, 28, 20)
        lay.setSpacing(10)
        lay.addWidget(label("Sync with your phone or tablet", "h2"))
        lay.addWidget(label(f'Account: {win.user}  –  sign in to the same account on the other device.', "muted"))
        steps = label("1.  Connect both devices to the same Wi-Fi.\n"
                      "2.  On the phone/tablet open Raksha → Settings → Sync devices → Scan QR code.\n"
                      "3.  Point the camera at this code.", "muted", wrap=True)
        lay.addWidget(steps)

        self.bridge = _SyncBridge()
        self.bridge.done.connect(self._finished)
        self.host = SyncHost(win.vault, socket.gethostname() or "Laptop", win.user,
                             lambda s, peer, err: self.bridge.done.emit(s, peer, err))
        qr = QLabel()
        qr.setPixmap(qr_pixmap(self.host.uri, 300))
        qr.setAlignment(Qt.AlignCenter)
        qr.setStyleSheet("background:white;border-radius:12px;padding:12px;")
        lay.addWidget(qr, 0, Qt.AlignHCenter)
        self.status = label(f"⏳  Waiting for a device…  (this laptop: {self.host.host}:{self.host.port})", "muted", wrap=True)
        self.status.setAlignment(Qt.AlignHCenter)
        lay.addWidget(self.status)
        lay.addWidget(label("🔒  The code works once, expires in 3 minutes, and everything sent is encrypted with "
                            "a one-time AES-256 key. Windows may ask to allow Raksha on private networks – click Allow.",
                            "muted", wrap=True))
        row = QHBoxLayout()
        row.addStretch(1)
        self.close_btn = button("Cancel", "flat", self.reject)
        row.addWidget(self.close_btn)
        lay.addLayout(row)
        self.qr = qr
        self.host.start()

    def _finished(self, stats, peer, error):
        if error:
            self.status.setText("⚠  " + error)
            self.status.setObjectName("error")
        else:
            self.status.setText(f"✅  Synced with {peer}:  {stats['added']} added,  {stats['updated']} updated,  "
                                f"{stats['deleted']} deleted on this laptop.")
            self.qr.setEnabled(False)
            self.win.home_page.refresh()
        self.status.style().unpolish(self.status)
        self.status.style().polish(self.status)
        self.close_btn.setText("Close")
        self.close_btn.setObjectName("primary")
        self.close_btn.style().unpolish(self.close_btn)
        self.close_btn.style().polish(self.close_btn)

    def done(self, r):
        self.host.cancel()
        super().done(r)


def checklist(rows: list[tuple[str, object]], checked: bool) -> QListWidget:
    lst = QListWidget()
    for text, data in rows:
        it = QListWidgetItem(text)
        it.setFlags(it.flags() | Qt.ItemIsUserCheckable)
        it.setCheckState(Qt.Checked if checked else Qt.Unchecked)
        it.setData(Qt.UserRole, data)
        lst.addItem(it)
    return lst


def checked_data(lst: QListWidget) -> list:
    return [lst.item(i).data(Qt.UserRole) for i in range(lst.count()) if lst.item(i).checkState() == Qt.Checked]


class ShareDialog(QDialog):
    """Share chosen passwords with another person (another user ID), in both directions."""

    def __init__(self, win: "MainWindow"):
        super().__init__(win)
        self.win = win
        self.host: ShareHost | None = None
        self.sent = 0
        self.setWindowTitle("Share passwords")
        self.resize(560, 660)
        self.pages = QStackedWidget()
        root = QVBoxLayout(self)
        root.setContentsMargins(26, 22, 26, 20)
        root.addWidget(self.pages)

        # page 1 – choose what to send
        pick = QWidget()
        pl = QVBoxLayout(pick)
        pl.setContentsMargins(0, 0, 0, 0)
        pl.setSpacing(10)
        pl.addWidget(label("Share passwords with another person", "h2"))
        pl.addWidget(label("Tick the passwords you want to send (or none, if you only want to receive). "
                           "The other person can send you theirs in the same step. Nothing is saved until "
                           "each of you reviews and accepts it.", "muted", wrap=True))
        entries = win.vault.entries()
        self.pick_list = checklist([(f"{e.site}    ·    {e.username or '—'}", e.id) for e in entries], False)
        pl.addWidget(self.pick_list, 1)
        sel = QHBoxLayout()
        sel.addWidget(button("Select all", "flat", lambda: self._set_all(True)))
        sel.addWidget(button("Select none", "flat", lambda: self._set_all(False)))
        sel.addStretch(1)
        pl.addLayout(sel)
        pl.addWidget(label("📷  The other person opens Raksha → Share → Scan QR code on their phone or tablet.",
                           "muted", wrap=True))
        row = QHBoxLayout()
        row.addStretch(1)
        row.addWidget(button("Cancel", "flat", self.reject))
        row.addWidget(button("Show QR code", "primary", self._show_qr))
        pl.addLayout(row)
        self.pages.addWidget(pick)

        # page 2 – QR code
        qrp = QWidget()
        self.ql = QVBoxLayout(qrp)
        self.ql.setContentsMargins(0, 0, 0, 0)
        self.ql.setSpacing(10)
        self.ql.addWidget(label("Ask the other person to scan this", "h2"))
        self.ql.addWidget(label("On their phone or tablet: Raksha → Share → tick what they want to send you → "
                                "Scan QR code.", "muted", wrap=True))
        self.qr = QLabel()
        self.qr.setAlignment(Qt.AlignCenter)
        self.qr.setStyleSheet("background:white;border-radius:12px;padding:12px;")
        self.ql.addWidget(self.qr, 0, Qt.AlignHCenter)
        self.qstatus = label("", "muted", wrap=True)
        self.qstatus.setAlignment(Qt.AlignHCenter)
        self.ql.addWidget(self.qstatus)
        self.ql.addStretch(1)
        qrow = QHBoxLayout()
        qrow.addStretch(1)
        qrow.addWidget(button("Cancel", "flat", self.reject))
        self.ql.addLayout(qrow)
        self.pages.addWidget(qrp)

        # page 3 – review what was received
        rev = QWidget()
        self.rl = QVBoxLayout(rev)
        self.rl.setContentsMargins(0, 0, 0, 0)
        self.rl.setSpacing(10)
        self.rtitle = label("", "h2")
        self.rinfo = label("", "muted", wrap=True)
        self.rl.addWidget(self.rtitle)
        self.rl.addWidget(self.rinfo)
        self.recv_list = QListWidget()
        self.rl.addWidget(self.recv_list, 1)
        rrow = QHBoxLayout()
        rrow.addStretch(1)
        self.discard_btn = button("Discard", "flat", self.reject)
        self.save_btn = button("Save selected", "primary", self._save_selected)
        rrow.addWidget(self.discard_btn)
        rrow.addWidget(self.save_btn)
        self.rl.addLayout(rrow)
        self.pages.addWidget(rev)

        self.bridge = _SyncBridge()
        self.bridge.done.connect(self._exchanged)
        self.received: list[dict] = []
        self.peer = ""

    def _set_all(self, on: bool):
        for i in range(self.pick_list.count()):
            self.pick_list.item(i).setCheckState(Qt.Checked if on else Qt.Unchecked)

    def _show_qr(self):
        ids = checked_data(self.pick_list)
        if ids:
            dlg = MasterPasswordDialog(self, "Confirm sharing",
                                       f"You are about to send {len(ids)} password(s) to another person. "
                                       "Enter your master password to confirm.", "Confirm",
                                       lambda pw: self.win.security.attempt(lambda: self.win.vault.verify(pw)))
            if dlg.exec() != QDialog.Accepted:
                return
        items = self.win.vault.export_items(ids)
        self.sent = len(items)
        self.host = ShareHost(items, socket.gethostname() or "Laptop", self.win.user,
                              lambda got, u, d, err: self.bridge.done.emit(got, (u, d), err))
        self.qr.setPixmap(qr_pixmap(self.host.uri, 300))
        what = f"Sending {self.sent} password(s)" if self.sent else "Only receiving (nothing selected to send)"
        self.qstatus.setText(f"⏳  Waiting for the other person…   {what}.\nThe code works once and expires in 3 minutes.")
        self.pages.setCurrentIndex(1)
        self.host.start()

    def _exchanged(self, got, peer, error):
        if error:
            self.qstatus.setText("⚠  " + error)
            return
        user, device = peer
        self.peer = user or "another user"
        self.received = got or []
        self.recv_list.clear()
        sent_txt = f"You sent {self.sent} password(s) to {self.peer}." if self.sent else f"You didn't send anything."
        if not self.received:
            self.rtitle.setText("Done")
            self.rinfo.setText(f"{sent_txt}  {self.peer} didn't send you any passwords.")
            self.recv_list.hide()
            self.save_btn.hide()
            self.discard_btn.setText("Close")
        else:
            self.rtitle.setText(f"{self.peer} sent you {len(self.received)} password(s)")
            self.rinfo.setText(f"From {self.peer} ({device}).  {sent_txt}\n"
                               "Tick the ones you want to keep, then click Save selected.")
            for i, it in enumerate(self.received):
                desc = f"\n      {it['description']}" if it.get("description") else ""
                row = QListWidgetItem(f"{it['site']}    ·    {it['username'] or '—'}{desc}")
                row.setFlags(row.flags() | Qt.ItemIsUserCheckable)
                row.setCheckState(Qt.Checked)
                row.setData(Qt.UserRole, i)
                self.recv_list.addItem(row)
        self.pages.setCurrentIndex(2)

    def _save_selected(self):
        chosen = [self.received[i] for i in checked_data(self.recv_list)]
        added = self.win.vault.import_items(chosen, self.peer)
        self.received = []
        self.accept()
        self.win.home_page.refresh()
        self.win.toast(f"Saved {added} password(s) from {self.peer}")

    def done(self, r):
        if self.host:
            self.host.cancel()
        self.received = []  # discard anything not accepted
        super().done(r)


# --------------------------------------------------------------------------- main window

class IdleWatcher(QObject):
    def __init__(self, timer: QTimer):
        super().__init__()
        self.timer = timer

    def eventFilter(self, obj, ev):
        if ev.type() in (QEvent.KeyPress, QEvent.MouseButtonPress, QEvent.MouseMove, QEvent.Wheel):
            if self.timer.isActive():
                self.timer.start()
        return False


class MainWindow(QMainWindow):
    def __init__(self, root: Path | None = None):
        super().__init__()
        self.root = root or app_dir()
        self.vault: Vault | None = None   # the signed-in user's vault
        self.user: str | None = None
        self.security: Security | None = None
        self.setWindowTitle("रक्षा · Raksha")
        self.setWindowIcon(QIcon(logo_pixmap(256)))
        self.resize(1180, 760)
        self.setMinimumSize(760, 560)

        self.stack = QStackedWidget()
        self.create_page = CreateAccountPage(self)
        self.sign_in_page = SignInPage(self)
        self.home_page = HomePage(self)
        for p in (self.create_page, self.sign_in_page, self.home_page):
            self.stack.addWidget(p)
        self.setCentralWidget(self.stack)

        self.toast_label = QLabel(self)
        self.toast_label.setStyleSheet("background:#322F35;color:white;border-radius:8px;padding:10px 16px;")
        self.toast_label.hide()

        self.idle = QTimer(self)
        self.idle.setInterval(IDLE_LOCK_MINUTES * 60 * 1000)
        self.idle.setSingleShot(True)
        self.idle.timeout.connect(self.lock)
        self.watcher = IdleWatcher(self.idle)
        QApplication.instance().installEventFilter(self.watcher)

        self.clip_timer = QTimer(self)
        self.clip_timer.setSingleShot(True)
        self.clip_timer.timeout.connect(self._clear_clipboard)
        self._clip_value = None

        if any_user_exists(self.root):
            self.show_sign_in(self._last_user())
        else:
            self.show_create_account()

    def showEvent(self, ev):
        super().showEvent(ev)
        protect_from_capture(self)

    def changeEvent(self, ev):
        super().changeEvent(ev)
        if ev.type() == QEvent.WindowStateChange and self.isMinimized() and self.vault and self.vault.is_unlocked:
            self.lock()

    # -- accounts
    def security_for(self, user_id: str) -> Security:
        return Security(self.root / "security" / f"{user_key(user_id)}.json")

    def _settings_path(self) -> Path:
        return self.root / "settings.json"

    def _last_user(self) -> str:
        try:
            return json.loads(self._settings_path().read_text()).get("lastUser", "")
        except Exception:
            return ""

    def show_sign_in(self, user_id: str = ""):
        self.sign_in_page.reset(user_id if isinstance(user_id, str) else "")
        self.stack.setCurrentWidget(self.sign_in_page)

    def show_create_account(self):
        self.create_page.reset()
        self.stack.setCurrentWidget(self.create_page)

    def signed_in(self, user_id: str, vault: Vault):
        self.user = user_id
        self.vault = vault
        self.security = self.security_for(user_id)
        self.security.reset()
        self.root.mkdir(parents=True, exist_ok=True)
        self._settings_path().write_text(json.dumps({"lastUser": user_id}))
        self.setWindowTitle(f"रक्षा · Raksha – {user_id}")
        self.show_home()

    def delete_account(self):
        user = self.user
        path = self.vault.path
        self.lock()
        path.unlink(missing_ok=True)
        self.security_for(user).path.unlink(missing_ok=True)
        if self._last_user() == user:
            self._settings_path().unlink(missing_ok=True)
        if any_user_exists(self.root):
            self.show_sign_in()
        else:
            self.show_create_account()
        self.toast(f'Account "{user}" was deleted from this computer.')

    def show_home(self):
        self.idle.start()
        self.stack.setCurrentWidget(self.home_page)
        self.home_page.refresh()
        self.home_page.search.setFocus()

    def lock(self):
        self.idle.stop()
        for dlg in self.findChildren(QDialog):
            dlg.reject()
        self.home_page.clear_secrets()
        user = self.user
        if self.vault:
            self.vault.lock()
        self.vault = None
        self.user = None
        self.security = None
        self.setWindowTitle("रक्षा · Raksha")
        self.home_page.refresh()
        if any_user_exists(self.root):
            self.show_sign_in(user or "")
        else:
            self.show_create_account()

    def open_settings(self):
        SettingsDialog(self).exec()

    def open_share(self):
        try:
            ShareDialog(self).exec()
        except OSError as ex:
            QMessageBox.warning(self, "Share", f"Could not start sharing: {ex}")
        self.home_page.refresh()

    def open_sync(self):
        try:
            SyncDialog(self).exec()
        except OSError as ex:
            QMessageBox.warning(self, "Sync", f"Could not start sync: {ex}")
        self.home_page.refresh()

    def copy_to_clipboard(self, text: str, sensitive: bool):
        QApplication.clipboard().setText(text)
        if sensitive:
            self._clip_value = text
            self.clip_timer.start(CLIPBOARD_SECONDS * 1000)
            self.toast(f"Password copied – clipboard clears in {CLIPBOARD_SECONDS} seconds")
        else:
            self.toast("Username copied")

    def _clear_clipboard(self):
        cb = QApplication.clipboard()
        if self._clip_value is not None and cb.text() == self._clip_value:
            cb.clear()
        self._clip_value = None

    def toast(self, text: str):
        self.toast_label.setText(text)
        self.toast_label.adjustSize()
        self.toast_label.move((self.width() - self.toast_label.width()) // 2, self.height() - 70)
        self.toast_label.show()
        self.toast_label.raise_()
        QTimer.singleShot(3000, self.toast_label.hide)

    def closeEvent(self, ev):
        self._clear_clipboard()
        if self.vault:
            self.vault.lock()
        super().closeEvent(ev)


def protect_from_capture(widget: QWidget):
    """Windows 10 2004+: hide the window from screenshots, recording and screen sharing."""
    if sys.platform != "win32":
        return
    try:
        import ctypes
        WDA_EXCLUDEFROMCAPTURE = 0x11
        ctypes.windll.user32.SetWindowDisplayAffinity(int(widget.winId()), WDA_EXCLUDEFROMCAPTURE)
    except Exception:
        pass


def main():
    if sys.platform == "win32":
        try:
            import ctypes
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("Raksha.PasswordManager")
        except Exception:
            pass
    app = QApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    app.setStyleSheet(STYLE)
    win = MainWindow()
    win.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
