"""End-to-end sync test: two vaults (different master passwords) sync over a real TCP socket."""
import socket, tempfile, threading, time
from pathlib import Path
from raksha_vault import Vault
from raksha_sync import SyncHost, sync_as_client, parse_uri, send_frame, AAD_CLIENT

def run():
    d = Path(tempfile.mkdtemp())
    laptop = Vault(d / "laptop.json"); laptop.create("laptop master")
    phone = Vault(d / "phone.json"); phone.create("phone master 123")
    laptop.upsert(None, "Gmail", "me@gmail.com", "gm-1", "email")
    laptop.upsert(None, "Old site", "u", "old", "to be deleted")
    phone.upsert(None, "Netflix", "me", "nf-1", "tv")
    sync_once(laptop, phone)
    names = lambda v: sorted(e.site for e in v.entries())
    assert names(laptop) == names(phone) == ["Gmail", "Netflix", "Old site"], (names(laptop), names(phone))
    # edits on both sides + delete on phone
    time.sleep(0.01)
    g = next(e for e in phone.entries() if e.site == "Gmail"); phone.upsert(g.id, "Gmail", "me@gmail.com", "gm-2", "email (new pw)")
    o = next(e for e in phone.entries() if e.site == "Old site"); phone.delete(o.id)
    n = next(e for e in laptop.entries() if e.site == "Netflix"); laptop.upsert(n.id, "Netflix", "me", "nf-2", "tv")
    laptop.upsert(None, "Bank", "b", "bk", "savings")
    stats = sync_once(laptop, phone)
    assert names(laptop) == names(phone) == ["Bank", "Gmail", "Netflix"], (names(laptop), names(phone))
    for v in (laptop, phone):
        pw = {e.site: v.reveal(e.id) for e in v.entries()}
        assert pw == {"Bank": "bk", "Gmail": "gm-2", "Netflix": "nf-2"}, pw
    # deleted entry does not come back after another sync
    sync_once(laptop, phone)
    assert names(laptop) == ["Bank", "Gmail", "Netflix"]
    # vaults still open with their OWN master passwords
    laptop.lock(); phone.lock()
    assert laptop.unlock("laptop master") and phone.unlock("phone master 123")
    # a different account is refused on both sides, and nothing is merged
    priya = Vault(Path(tempfile.mkdtemp()) / "priya.json"); priya.create("priya master")
    priya.upsert(None, "Instagram", "p", "x", "")
    try:
        sync_as_client(priya, "raksha-sync://v1?h=127.0.0.1&p=1&k=" + "A" * 43 + "&n=L&u=ravi", "Phone", "priya")
        raise AssertionError("mismatched QR should be refused")
    except ValueError as e:
        assert "signed in as" in str(e)
    done = {}; ev = threading.Event()
    host = SyncHost(laptop, "Laptop", "ravi", lambda s, peer, err: (done.update(err=err), ev.set())); host.start()
    h, port, *_ = parse_uri(host.uri)
    forged = host.uri.replace(f"h={h}", "h=127.0.0.1").replace("u=ravi", "u=priya")   # bypass the client check
    try:
        sync_as_client(priya, forged, "Phone", "priya"); raise AssertionError
    except ValueError as e:
        assert "signed in as" in str(e)
    assert ev.wait(5) and "not" in done["err"]
    assert names(laptop) == ["Bank", "Gmail", "Netflix"] and [e.site for e in priya.entries()] == ["Instagram"]
    print("all sync tests passed", stats)

def sync_once(host_vault, client_vault):
    done = {}
    ev = threading.Event()
    host = SyncHost(host_vault, "Laptop", "ravi", lambda s, peer, err: (done.update(s=s, peer=peer, err=err), ev.set()))
    host.start()
    h, port, key, name, user = parse_uri(host.uri)
    assert user == "ravi"
    # an attacker on the network without the key is ignored
    with socket.create_connection(("127.0.0.1", port)) as bad:
        send_frame(bad, b"\0" * 32, AAD_CLIENT, {"type": "push", "device": "evil", "records": []})
    time.sleep(0.2)
    uri = host.uri.replace(f"h={h}", "h=127.0.0.1")
    stats, peer = sync_as_client(client_vault, uri, "Phone", "ravi")
    assert ev.wait(5) and done["err"] is None and done["peer"] == "Phone" and peer == "Laptop"
    return {"host": done["s"], "client": stats}

def test_sync(): run()
if __name__ == "__main__": run()
