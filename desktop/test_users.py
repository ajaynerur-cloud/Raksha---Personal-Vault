"""Multi-user accounts: separate encrypted vaults per user ID on the same device."""
import tempfile
from pathlib import Path
from raksha_vault import Vault, any_user_exists, user_id_error, vault_path_for, normalize_user

def run():
    root = Path(tempfile.mkdtemp())
    assert not any_user_exists(root)
    assert user_id_error("ab") and user_id_error("has space") and not user_id_error("Ravi.K@home")
    assert vault_path_for("  Ravi ", root) == vault_path_for("ravi", root)          # case/space-insensitive
    assert vault_path_for("ravi", root) != vault_path_for("priya", root)
    assert "ravi" not in vault_path_for("ravi", root).name                          # file name doesn't reveal the ID
    ravi = Vault(vault_path_for("ravi", root)); ravi.create("ravi master pw")
    priya = Vault(vault_path_for("priya", root)); priya.create("priya master pw")
    assert any_user_exists(root)
    ravi.upsert(None, "Gmail", "ravi@gmail.com", "r-secret", "")
    priya.upsert(None, "Instagram", "priya_k", "p-secret", "")
    ravi.lock(); priya.lock()
    r2 = Vault(vault_path_for("RAVI", root))
    assert not r2.unlock("priya master pw"), "another user's password must not open the vault"
    assert r2.unlock("ravi master pw") and [e.site for e in r2.entries()] == ["Gmail"]
    p2 = Vault(vault_path_for("priya", root))
    assert p2.unlock("priya master pw") and [e.site for e in p2.entries()] == ["Instagram"]
    raw = vault_path_for("priya", root).read_text()
    assert "Instagram" not in raw and "priya" not in raw
    print("all multi-user tests passed")

def test_users(): run()
if __name__ == "__main__": run()
