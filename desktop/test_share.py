"""Sharing selected passwords between two DIFFERENT users, in both directions, over a real socket."""
import tempfile, threading
from pathlib import Path
from raksha_vault import Vault, vault_path_for
from raksha_sync import ShareHost, share_as_client, SyncHost

def run():
    root = Path(tempfile.mkdtemp())
    ravi = Vault(vault_path_for("ravi", root)); ravi.create("ravi master pw")
    priya = Vault(vault_path_for("priya", root)); priya.create("priya master pw")
    ravi.upsert(None, "Netflix", "family@gmail.com", "nf-pass", "Family plan")
    ravi.upsert(None, "SBI Net Banking", "ravik1984", "bank-secret", "Private!")
    priya.upsert(None, "Home Wi-Fi", "admin", "wifi-pass", "Router")
    priya.upsert(None, "Instagram", "priya_k", "insta", "")
    pick = lambda v, *sites: [e.id for e in v.entries() if e.site in sites]

    # Priya shows the QR (sends Wi-Fi); Ravi scans (sends only Netflix, NOT the bank)
    got = {}; ev = threading.Event()
    host = ShareHost(priya.export_items(pick(priya, "Home Wi-Fi")), "Laptop", "priya",
                     lambda items, u, d, err: (got.update(items=items, u=u, d=d, err=err), ev.set()))
    host.start()
    uri = host.uri.replace(f"h={host.host}", "h=127.0.0.1")
    received, peer_user, peer_dev = share_as_client(uri, ravi.export_items(pick(ravi, "Netflix")), "Pixel 8", "ravi")
    assert ev.wait(5) and got["err"] is None
    assert peer_user == "priya" and got["u"] == "ravi" and got["d"] == "Pixel 8"
    assert [i["site"] for i in received] == ["Home Wi-Fi"]
    assert [i["site"] for i in got["items"]] == ["Netflix"]          # bank password was NOT sent
    # nothing is saved until accepted
    assert [e.site for e in priya.entries()] == ["Home Wi-Fi", "Instagram"]
    assert priya.import_items(got["items"], "ravi") == 1
    assert ravi.import_items(received, "priya") == 1
    assert ravi.import_items(received, "priya") == 0                  # duplicate skipped
    n = next(e for e in priya.entries() if e.site == "Netflix")
    assert priya.reveal(n.id) == "nf-pass" and "shared by ravi" in n.description
    assert sorted(e.site for e in ravi.entries()) == ["Home Wi-Fi", "Netflix", "SBI Net Banking"]
    assert "SBI Net Banking" not in [e.site for e in priya.entries()]
    # a sync code is rejected by share, with a helpful message
    sh = SyncHost(ravi, "Laptop", "ravi", lambda *a: None)
    try: share_as_client(sh.uri, [], "Phone", "priya"); raise AssertionError
    except ValueError as e: assert "Sync code" in str(e)
    finally: sh.cancel()
    print("all share tests passed")

def test_share(): run()
if __name__ == "__main__": run()
