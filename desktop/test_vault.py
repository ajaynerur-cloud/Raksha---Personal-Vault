"""Run: python -m pytest desktop/test_vault.py   (or just: python test_vault.py)"""
import json, tempfile
from pathlib import Path
from raksha_vault import Vault, generate_password, NOT_A_VAULT

def run():
    d = Path(tempfile.mkdtemp())
    v = Vault(d / "vault.json")
    assert not v.exists()
    v.create("correct horse battery")
    v.upsert(None, "Gmail", "me@gmail.com", "S3cret!pw", "Personal email")
    v.upsert(None, "Bank", "user1", "B@nk-pass", "Savings")
    raw = (d / "vault.json").read_text()
    assert "S3cret!pw" not in raw and "Gmail" not in raw and "me@gmail.com" not in raw, "plaintext on disk!"
    assert [e.site for e in v.entries()] == ["Bank", "Gmail"]
    v.lock()
    assert not v.unlock("wrong password")
    assert v.unlock("correct horse battery")
    gmail = next(e for e in v.entries() if e.site == "Gmail")
    assert v.verify("correct horse battery") and not v.verify("nope")
    assert v.reveal(gmail.id) == "S3cret!pw"
    v.upsert(gmail.id, "Gmail", "me@gmail.com", None, "Changed")   # keep password
    assert v.reveal(gmail.id) == "S3cret!pw"
    assert v.change_master("correct horse battery", "new master pw")
    v.lock(); assert not v.unlock("correct horse battery"); assert v.unlock("new master pw")
    v.export_to(d / "backup.json")
    v2 = Vault(d / "other.json")
    assert not v2.import_backup((d / "backup.json").read_bytes(), "wrong one")
    assert v2.import_backup((d / "backup.json").read_bytes(), "new master pw")
    assert v2.unlock("new master pw") and len(v2.entries()) == 2
    try: v2.import_backup(b"{}", "x"); raise AssertionError
    except ValueError as e: assert str(e) == NOT_A_VAULT
    # tampering is detected
    obj = json.loads((d / "vault.json").read_text()); obj["wrappedKey"] = obj["wrappedKey"][:-6] + "AAAA=="
    (d / "t.json").write_text(json.dumps(obj)); assert not Vault(d / "t.json").unlock("new master pw")
    pw = generate_password(); assert len(pw) == 20 and any(c.isdigit() for c in pw) and any(c.isupper() for c in pw)
    # same JSON layout as the Android app
    assert set(obj) == {"format", "cipher", "kdf", "wrappedKey", "entries"} and obj["format"] == "securevault-v1"
    assert set(obj["entries"][0]) == {"id", "site", "username", "description", "password", "updatedAt"}
    print("all vault tests passed")

def test_vault(): run()
if __name__ == "__main__": run()
