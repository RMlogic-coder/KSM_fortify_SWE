"""Phase 4B: the online-copy engine, tested against an in-memory cloud. No network, no real Firebase."""
import json
import threading

import pytest

from app import cloud_sync as cs
from app import config, firebase_app


def queue(eng, *ids):
    """Queue one small audit record per id (the engine handles chat, audit and scan records; tasks moved to cloud_tasks in 6B-3)."""
    for i in ids:
        assert eng.queue_record(f"ksm/audits/a{i}", {"question": f"q{i}", "answer": f"r{i}"})


class Clock:
    def __init__(self, start=1_000_000):
        self.t = start

    def __call__(self):
        self.t += 10
        return self.t


@pytest.fixture
def parts(tmp_path):
    cloud = cs.MemoryCloud()
    clock = Clock()
    state = tmp_path / "sync_state.json"
    eng = cs.SyncEngine(cloud, state_path=state, clock=clock)
    return eng, cloud, state, clock


def cloud_ids(cloud):
    return sorted(p.rsplit("/", 1)[1][1:] for p in cloud.data if p.startswith("ksm/audits/"))


# ---- upload ------------------------------------------------------------------------------

def test_first_upload_sends_every_record_and_a_time_marker_but_never_the_schema(parts):
    eng, cloud, _, _ = parts
    queue(eng, 1, 2)
    st = eng.flush()
    assert st["state"] == "synced" and st["pending"] == 0
    assert cloud_ids(cloud) == ["1", "2"]
    assert cloud.data["ksm/audits/a1"]["answer"] == "r1"
    assert cloud.data["ksm/meta/last_upload_ms"] > 0
    assert "ksm/meta" not in cloud.data              # the old engine never writes the whole meta node (it holds schema 2 after 6B-3)


def test_the_engine_has_no_task_methods_any_more(parts):
    eng, _, _, _ = parts
    assert not hasattr(eng, "record_tasks") and not hasattr(eng, "pull_tasks")
    assert not hasattr(cs, "task_to_cloud") and not hasattr(cs, "PullResult")


def test_an_old_state_file_with_task_uploads_never_sends_them(tmp_path):
    """A sync_state.json written before 6B-3 can hold whole-task uploads. They must be dropped, not sent over the v2 layout."""
    state = tmp_path / "sync_state.json"
    state.write_text(json.dumps({"version": 1, "tasks": {"1": {"hash": "x", "ms": 5, "deleted": False}}, "outbox": {
        "ksm/tasks/1": {"value": {"id": 1, "title": "old"}, "ms": 5},
        "ksm/chats/s/m1": {"value": {"text": "keep"}, "ms": 6}}}), encoding="utf-8")
    cloud = cs.MemoryCloud()
    eng = cs.SyncEngine(cloud, state_path=state)
    assert eng.pending_count() == 1
    eng.flush()
    assert "ksm/tasks/1" not in cloud.data and cloud.data["ksm/chats/s/m1"]["text"] == "keep"
    assert "tasks" not in json.loads(state.read_text(encoding="utf-8"))


# ---- offline -------------------------------------------------------------------------------

def test_offline_changes_wait_then_arrive_and_nothing_raises(parts):
    eng, cloud, _, _ = parts
    cloud.online = False
    queue(eng, 1)
    st = eng.flush()                                   # must not raise
    assert st["state"] == "offline" and st["pending"] == 1 and st["last_error"]
    cloud.online = True
    st = eng.flush()
    assert st["state"] == "synced" and st["pending"] == 0 and st["last_error"] == ""
    assert cloud_ids(cloud) == ["1"]


def test_outbox_survives_a_restart(parts, tmp_path):
    eng, cloud, state, clock = parts
    cloud.online = False
    queue(eng, 1, 2)
    eng.flush()
    cloud.online = True
    again = cs.SyncEngine(cloud, state_path=state, clock=clock)   # "app restarted"
    assert again.pending_count() == 2
    assert again.flush()["state"] == "synced"
    assert cloud_ids(cloud) == ["1", "2"]


def test_a_failure_halfway_keeps_only_the_unsent_changes(parts):
    eng, cloud, _, _ = parts
    queue(eng, 1, 2, 3)
    real_set = cloud.set
    count = {"n": 0}

    def flaky(path, value):
        count["n"] += 1
        if count["n"] == 2:
            cloud.online = False
        real_set(path, value)

    cloud.set = flaky
    eng.flush()
    assert cloud_ids(cloud) == ["1"] and eng.pending_count() == 2
    cloud.set = real_set
    cloud.online = True
    eng.flush()
    assert cloud_ids(cloud) == ["1", "2", "3"]


def test_damaged_state_file_is_set_aside_and_the_engine_starts_fresh(tmp_path):
    state = tmp_path / "sync_state.json"
    state.write_text("{ not json", encoding="utf-8")
    eng = cs.SyncEngine(cs.MemoryCloud(), state_path=state)
    assert eng.pending_count() == 0
    assert list(tmp_path.glob("sync_state.json.corrupt-*"))


def test_disabled_engine_does_nothing(tmp_path):
    cloud = cs.MemoryCloud()
    eng = cs.SyncEngine(cloud, state_path=tmp_path / "s.json", enabled=False)
    assert eng.queue_record("ksm/chats/a/b", {"text": "x"}) is False
    assert eng.flush()["state"] == "off" and cloud.calls == []


# ---- records for chat / audits / scans -----------------------------------------------------------------

def test_queue_record_uploads_and_redacts_saved_keys(parts):
    eng, cloud, state, _ = parts
    secret = "gsk_" + "a1B2c3D4e5F6g7H8i9J0"
    config.SETTINGS.set("GROQ_API_KEY", secret)
    try:
        assert eng.queue_record("ksm/chats/s1/m1", {"role": "user", "text": f"my key is {secret} ok"})
        assert secret not in state.read_text(encoding="utf-8")            # not even in the outbox file
        eng.flush()
    finally:
        config.SETTINGS.delete("GROQ_API_KEY")
    assert secret not in json.dumps(cloud.data) and "***" in cloud.data["ksm/chats/s1/m1"]["text"]


@pytest.mark.parametrize("bad", ["tasks/1", "ksm", "ksm/a.b", "ksm/a/$x", "ksm//x", "ksm/a b", "../etc"])
def test_queue_record_rejects_bad_paths(parts, bad):
    eng, _, _, _ = parts
    assert eng.queue_record(bad, {"x": 1}) is False and eng.pending_count() == 0


def test_key_helpers():
    assert cs.safe_key("2026-10-27 06:13:00") == "2026-10-27_06:13:00"
    assert cs.safe_key("a.b#c$d[e]") == "a_b_c_d_e_"
    assert cs.valid_path(f"ksm/scans/{cs.time_key()}")


def test_outbox_cap_drops_the_oldest_records(parts, monkeypatch):
    eng, cloud, _, _ = parts
    monkeypatch.setattr(cs, "MAX_OUTBOX", 5)
    for i in range(10):
        eng.queue_record(f"ksm/chats/s/m{i}", {"text": str(i)})
    assert eng.pending_count() == 5
    assert list(eng._outbox)[-1] == "ksm/chats/s/m9" and "ksm/chats/s/m4" not in eng._outbox
    assert eng.status()["dropped"] == 5


def test_concurrent_flushes_send_each_change_once(parts):
    eng, cloud, _, _ = parts
    queue(eng, *range(1, 21))
    threads = [threading.Thread(target=eng.flush) for _ in range(5)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    eng.flush()
    sets = [c for c in cloud.calls if c[0] == "set" and c[1].startswith("ksm/audits/")]
    assert len(sets) == 20 and eng.pending_count() == 0


def test_engine_from_config_is_on_by_default():
    """6C-3: with no switch ever set, the chat and audit/scan online copy is on (it was off before)."""
    eng = cs.engine_from_config(cloud=cs.MemoryCloud())
    assert eng.enabled is True and eng.status()["state"] != "off"


# ---- the real Firebase adapter and the shared app -------------------------------------------------------

class FakeRef:
    def __init__(self, path, store, fail=None):
        self.path, self.store, self.fail = path, store, fail

    def get(self):
        if self.fail:
            raise self.fail
        return self.store.get(self.path)

    def set(self, v):
        if self.fail:
            raise self.fail
        self.store[self.path] = v

    def delete(self):
        if self.fail:
            raise self.fail
        self.store.pop(self.path, None)


def test_firebase_store_round_trip_through_a_fake_reference():
    store = {}
    fb = cs.FirebaseCloudStore(ref_factory=lambda p: FakeRef(p, store))
    fb.set("ksm/x", {"a": 1})
    assert fb.get("ksm/x") == {"a": 1}
    fb.delete("ksm/x")
    assert fb.get("ksm/x") is None


def test_firebase_store_turns_any_failure_into_cloud_error_without_leaking_text():
    fb = cs.FirebaseCloudStore(ref_factory=lambda p: FakeRef(p, {}, fail=RuntimeError("401 Unauthorized")))
    for call in (lambda: fb.get("ksm/x"), lambda: fb.set("ksm/x", {}), lambda: fb.delete("ksm/x")):
        with pytest.raises(cs.CloudError) as e:
            call()
        assert "rejected the key" in str(e.value)


def test_engine_survives_the_real_adapter_failing(tmp_path):
    fb = cs.FirebaseCloudStore(ref_factory=lambda p: FakeRef(p, {}, fail=RuntimeError("timed out")))
    eng = cs.SyncEngine(fb, state_path=tmp_path / "s.json")
    queue(eng, 1)
    st = eng.flush()
    assert st["state"] == "offline" and "internet" in st["last_error"]


def test_shared_firebase_app_is_created_only_once(monkeypatch, tmp_path):
    made = []

    class FakeAdmin:
        def __init__(self):
            self.app = None

        def get_app(self):
            if self.app is None:
                raise ValueError("no app")
            return self.app

        def initialize_app(self, cred, options):
            made.append(options)
            self.app = object()
            return self.app

    class FakeCreds:
        @staticmethod
        def Certificate(path):
            return ("cert", path)

    key = tmp_path / "k.json"
    key.write_text("{}", encoding="utf-8")
    monkeypatch.setattr(firebase_app, "firebase_admin", FakeAdmin())
    monkeypatch.setattr(firebase_app, "credentials", FakeCreds)
    monkeypatch.setattr(config, "FIREBASE_SERVICE_ACCOUNT_PATH", key)
    monkeypatch.setattr(config, "FIREBASE_DATABASE_URL", "https://x-default-rtdb.firebaseio.com/")
    a = firebase_app.get_app()
    b = firebase_app.get_app()
    assert a is b and len(made) == 1                     # bridge + sync would share this one app


def test_shared_app_reports_a_missing_file_and_url_in_plain_words(monkeypatch, tmp_path):
    class FakeAdmin:
        def get_app(self):
            raise ValueError

    monkeypatch.setattr(firebase_app, "firebase_admin", FakeAdmin())
    monkeypatch.setattr(config, "FIREBASE_SERVICE_ACCOUNT_PATH", tmp_path / "missing.json")
    with pytest.raises(firebase_app.FirebaseAppError, match="not found"):
        firebase_app.get_app()
    (tmp_path / "k.json").write_text("{}", encoding="utf-8")
    monkeypatch.setattr(config, "FIREBASE_SERVICE_ACCOUNT_PATH", tmp_path / "k.json")
    monkeypatch.setattr(config, "FIREBASE_DATABASE_URL", "")
    with pytest.raises(firebase_app.FirebaseAppError, match="DATABASE_URL"):
        firebase_app.get_app()
