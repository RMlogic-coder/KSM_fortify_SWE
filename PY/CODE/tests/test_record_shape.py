"""6C-1: chat, audit and scan records use the Phase 6 shape (firebase/DATA_LAYOUT.md, "Phase 6 layout").

* key = `<UTC yyyymmddThhmmssZ>-<deviceId>`; every record carries `device` and a UTC `time` ending in `Z`
* two keys of one kind on one device in the same second are told apart by moving the later stamp forward (no `-01` suffix)
* history loads across devices and across old (Phase 4) and new keys
* every record the code writes passes the local copy of the Phase 6 rules (needs Node, like test_rules_v2.py).
  The real Firebase emulator has NOT been used for these writes.
"""
import re
import shutil
from datetime import datetime, timedelta, timezone

import pytest

from app import cloud_sync as cs
from app.chat_sync import ChatSync
from app.record_sync import RecordSync

DEV_A = "d-1a2b3c4d"
DEV_B = "d-9f8e7d6c"
KEY_RE = re.compile(r"^[0-9]{8}T[0-9]{6}Z-d-[0-9a-f]{8}$")
TIME_RE = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$")
T0 = datetime(2026, 11, 2, 9, 30, 0, tzinfo=timezone.utc)


def frozen(when=T0):
    return lambda: when


class Tick:
    def __init__(self):
        self.t = 1_000_000

    def __call__(self):
        self.t += 10
        return self.t


def engine(tmp_path, cloud, name="e"):
    root = tmp_path / name
    root.mkdir(exist_ok=True)
    return cs.SyncEngine(cloud, state_path=root / "sync_state.json", clock=Tick())


def chat(tmp_path, cloud, device=DEV_A, now=None, name="e", **kw):
    return ChatSync(engine(tmp_path, cloud, name), switch=lambda: True, background=False, device_id=device, now=now, **kw)


def rec(tmp_path, cloud, device=DEV_A, now=None, name="e"):
    return RecordSync(engine(tmp_path, cloud, name), switch=lambda: True, background=False, device_id=device, now=now)


# ---- the helpers --------------------------------------------------------------------------------------------

def test_utc_text_and_stamp_have_the_shape_the_rules_demand():
    assert cs.utc_iso(T0) == "2026-11-02T09:30:00Z" and cs.utc_stamp(T0) == "20261102T093000Z"
    assert cs.record_key(T0, DEV_A) == "20261102T093000Z-d-1a2b3c4d"
    assert TIME_RE.match(cs.utc_iso()) and KEY_RE.match(cs.record_key(None, DEV_A))


def test_a_time_with_another_zone_is_converted_and_a_naive_time_is_taken_as_utc():
    india = timezone(timedelta(hours=5, minutes=30))
    assert cs.utc_iso(datetime(2026, 11, 2, 15, 0, 0, tzinfo=india)) == "2026-11-02T09:30:00Z"
    assert cs.utc_iso(datetime(2026, 11, 2, 9, 30, 0)) == "2026-11-02T09:30:00Z"
    assert cs.utc_iso(T0.replace(microsecond=999999)) == "2026-11-02T09:30:00Z"      # no fractions


def test_unique_utc_moves_a_repeat_forward_one_second_and_leaves_a_later_time_alone():
    assert cs.unique_utc(None, T0) == T0
    assert cs.unique_utc(T0, T0) == T0 + timedelta(seconds=1)
    assert cs.unique_utc(T0 + timedelta(seconds=2), T0) == T0 + timedelta(seconds=3)       # the clock went back: still moves on
    assert cs.unique_utc(T0, T0 + timedelta(seconds=5)) == T0 + timedelta(seconds=5)


def test_old_keys_sort_before_new_keys_and_new_keys_sort_by_utc_stamp_then_device():
    keys = ["20261102T093000Z-d-9f8e7d6c", "2026-10-01_10:00:00", "20261102T093000Z-d-1a2b3c4d", "20261101T235959Z-d-9f8e7d6c",
            "2026-10-01_10:00:00-01"]
    assert sorted(keys, key=cs.session_sort_key) == ["2026-10-01_10:00:00", "2026-10-01_10:00:00-01", "20261101T235959Z-d-9f8e7d6c",
                                                     "20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c"]


# ---- chat ---------------------------------------------------------------------------------------------------------

def test_every_chat_message_has_a_utc_time_and_the_device_and_the_session_key_ends_with_it(tmp_path):
    cloud = cs.MemoryTreeCloud()
    c = chat(tmp_path, cloud, now=frozen())
    assert c.record("user", "hello") and c.record("assistant", "hi") and c.record_clear()
    sessions = cloud.get(cs.CHAT_ROOT)
    assert sorted(sessions) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093001Z-d-1a2b3c4d"]        # the clear is one second later
    first = sessions["20261102T093000Z-d-1a2b3c4d"]
    assert sorted(first) == ["m000000", "m000001"]
    for msg in list(first.values()) + list(sessions["20261102T093001Z-d-1a2b3c4d"].values()):
        assert set(msg) == {"role", "text", "time", "device"} and msg["device"] == DEV_A and TIME_RE.match(msg["time"])
    assert sessions["20261102T093001Z-d-1a2b3c4d"]["m000000"]["role"] == "marker"
    assert all(KEY_RE.match(k) and k.endswith(m["device"]) for k, s in sessions.items() for m in s.values())


def test_two_devices_at_the_same_second_get_different_sessions(tmp_path):
    cloud = cs.MemoryTreeCloud()
    a = chat(tmp_path, cloud, DEV_A, now=frozen(), name="a")
    b = chat(tmp_path, cloud, DEV_B, now=frozen(), name="b")
    a.record("user", "from A")
    b.record("user", "from B")
    assert sorted(cloud.get(cs.CHAT_ROOT)) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c"]


def test_clearing_three_times_in_one_second_gives_three_distinct_ordered_sessions(tmp_path):
    cloud = cs.MemoryTreeCloud()
    c = chat(tmp_path, cloud, now=frozen())
    for _ in range(3):
        assert c.record_clear()
    names = sorted(cloud.get(cs.CHAT_ROOT))
    assert names == ["20261102T093001Z-d-1a2b3c4d", "20261102T093002Z-d-1a2b3c4d", "20261102T093003Z-d-1a2b3c4d"]
    assert all(KEY_RE.match(n) for n in names)                       # no "-01" suffix: the rules would refuse it


def test_an_unusable_device_id_queues_and_sends_nothing(tmp_path):
    cloud = cs.MemoryTreeCloud()
    for bad in ("", "d-xyz", "D-1A2B3C4D", "d-1a2b3c4", "d-1a2b3c4d5"):
        c = chat(tmp_path, cloud, bad, now=frozen())
        assert c.record("user", "x") is False and c.record_clear() is False
        r = rec(tmp_path, cloud, bad, now=frozen())
        assert r.record_audit("answer") is False and r.record_scan("q", "answer") is False
    assert cloud.tree == {} and cloud.calls == []


def test_the_real_device_id_is_used_when_none_is_given(tmp_path):
    from app import settings_store
    cloud = cs.MemoryTreeCloud()
    c = ChatSync(engine(tmp_path, cloud), switch=lambda: True, background=False, now=frozen())     # the test config folder is a temp one
    c.record("user", "hi")
    (session,) = cloud.get(cs.CHAT_ROOT)
    assert session.endswith(settings_store.device_identity()["device_id"]) and KEY_RE.match(session)


def test_history_is_read_across_devices_and_across_old_and_new_keys_in_time_order(tmp_path):
    cloud = cs.MemoryTreeCloud()
    cloud.set(f"{cs.CHAT_ROOT}/2026-10-01_10:00:00/m000000", {"role": "user", "text": "old question", "time": "2026-10-01 10:00:00"})
    cloud.set(f"{cs.CHAT_ROOT}/2026-10-01_10:00:00/m000001", {"role": "assistant", "text": "old answer", "time": "2026-10-01 10:00:01"})
    a = chat(tmp_path, cloud, DEV_A, now=frozen(T0), name="a")
    b = chat(tmp_path, cloud, DEV_B, now=frozen(T0 + timedelta(minutes=5)), name="b")
    a.record("user", "A says hi")
    a.record("assistant", "A reply")
    b.record("user", "B says hi")
    c = chat(tmp_path, cloud, DEV_A, now=frozen(T0 + timedelta(hours=1)), name="c")                # this PC after a restart
    lines, err = c.load_recent()
    assert err == "" and lines == ["User: old question", "AI: old answer", "User: A says hi", "AI: A reply", "User: B says hi"]


def test_the_context_cleared_marker_still_stops_the_load_with_the_new_keys(tmp_path):
    cloud = cs.MemoryTreeCloud()
    a = chat(tmp_path, cloud, DEV_A, now=frozen(T0), name="a")
    a.record("user", "before the clear")
    a.record_clear()
    a.record("user", "after the clear")
    c = chat(tmp_path, cloud, DEV_A, now=frozen(T0 + timedelta(hours=1)), name="c")
    lines, _ = c.load_recent()
    assert lines == ["User: after the clear"]


def test_the_running_session_is_not_loaded_back(tmp_path):
    cloud = cs.MemoryTreeCloud()
    c = chat(tmp_path, cloud, now=frozen())
    c.record("user", "now")
    assert c.load_recent() == ([], "")


# ---- audits and scans ---------------------------------------------------------------------------------------------

def test_an_audit_and_a_scan_have_the_new_key_a_utc_time_and_the_device(tmp_path):
    cloud = cs.MemoryTreeCloud()
    r = rec(tmp_path, cloud, now=frozen())
    assert r.record_audit("Do these three things today.") and r.record_scan("What error?", "A 404.", monitor=2, model="gemini-x")
    (audit_key, audit), = cloud.get(cs.AUDIT_ROOT).items()
    (scan_key, scan), = cloud.get(cs.SCAN_ROOT).items()
    assert KEY_RE.match(audit_key) and KEY_RE.match(scan_key) and audit_key.endswith(DEV_A) and scan_key.endswith(DEV_A)
    assert set(audit) == {"question", "answer", "time", "device"} and set(scan) == {"question", "answer", "monitor", "model", "time", "device"}
    assert audit["device"] == scan["device"] == DEV_A and TIME_RE.match(audit["time"]) and TIME_RE.match(scan["time"])
    assert "image" not in scan and "screenshot" not in scan


def test_records_from_two_devices_do_not_overwrite_each_other(tmp_path):
    cloud = cs.MemoryTreeCloud()
    rec(tmp_path, cloud, DEV_A, now=frozen(), name="a").record_audit("from A")
    rec(tmp_path, cloud, DEV_B, now=frozen(), name="b").record_audit("from B")
    got = cloud.get(cs.AUDIT_ROOT)
    assert sorted(got) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c"]
    assert {v["answer"] for v in got.values()} == {"from A", "from B"}


def test_an_audit_and_a_scan_in_the_same_second_both_get_distinct_ordered_keys(tmp_path):
    cloud = cs.MemoryTreeCloud()
    r = rec(tmp_path, cloud, now=frozen())
    for i in range(3):
        r.record_audit(f"a{i}")
    assert sorted(cloud.get(cs.AUDIT_ROOT)) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093001Z-d-1a2b3c4d", "20261102T093002Z-d-1a2b3c4d"]


# ---- every record passes the Phase 6 rules (local copy of the rules, Node) ---------------------------------------------------

needs_node = pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is needed for the local rules simulator")


def rules_cloud():
    from test_cloud_tasks import RulesCloud       # same fake as the 6B tests: checks each write against database.rules.json

    class RulesRecordCloud(RulesCloud):
        def set(self, path, value):
            if not self._rules_allow({path: value}):
                raise cs.CloudError("permission_denied")
            super().set(path, value)

    return RulesRecordCloud()


@needs_node
def test_every_chat_audit_and_scan_write_is_accepted_by_the_phase_6_rules(tmp_path):
    cloud = rules_cloud()
    c = chat(tmp_path, cloud, now=frozen())
    r = rec(tmp_path, cloud, now=frozen())
    assert c.record("user", "hello") and c.record("assistant", "hi there") and c.record_clear() and c.record("user", "after the clear")
    assert r.record_audit("Do these three things today.") and r.record_audit("A second audit in the same second.")
    assert r.record_scan("What error is this?", "It is a 404.", monitor=2, model="gemini-2.5-flash-lite")
    for part in (c, r):
        assert part.engine.pending_count() == 0, part.status()
    chat_denied = [d for d in cloud.denied if any(k.startswith(("ksm/chats", "ksm/audits", "ksm/scans")) for k in d[0])]
    assert chat_denied == [], chat_denied
    assert cloud.checked >= 8
    assert len(cloud.get(cs.CHAT_ROOT)) == 2 and len(cloud.get(cs.AUDIT_ROOT)) == 2 and len(cloud.get(cs.SCAN_ROOT)) == 1


@needs_node
def test_two_devices_writing_through_the_rules_both_pass(tmp_path):
    cloud = rules_cloud()
    chat(tmp_path, cloud, DEV_A, now=frozen(), name="a").record("user", "A")
    chat(tmp_path, cloud, DEV_B, now=frozen(), name="b").record("user", "B")
    rec(tmp_path, cloud, DEV_B, now=frozen(), name="b2").record_scan("q", "a", monitor=1, model="m")
    assert [d for d in cloud.denied if any(k.startswith(("ksm/chats", "ksm/audits", "ksm/scans")) for k in d[0])] == []
    assert len(cloud.get(cs.CHAT_ROOT)) == 2


@needs_node
def test_the_rules_check_here_is_not_vacuous_the_old_phase_4_shape_is_refused():
    cloud = rules_cloud()
    old_msg = {"role": "user", "text": "hi", "time": "2026-10-27 06:13:00"}                 # local time, no device
    with pytest.raises(cs.CloudError):
        cloud.set("ksm/chats/2026-10-27_06:13:00/m000000", old_msg)
    with pytest.raises(cs.CloudError):
        cloud.set("ksm/chats/20261102T093000Z-d-1a2b3c4d/m000000", old_msg)               # new key but old body
    with pytest.raises(cs.CloudError):                                                      # the device does not match the key
        cloud.set("ksm/audits/20261102T093000Z-d-1a2b3c4d",
                  {"question": "q", "answer": "a", "time": "2026-11-02T09:30:00Z", "device": DEV_B})
    with pytest.raises(cs.CloudError):                                                      # the old "-01" suffix
        cloud.set("ksm/audits/20261102T093000Z-d-1a2b3c4d-01",
                  {"question": "q", "answer": "a", "time": "2026-11-02T09:30:00Z", "device": DEV_A})
    assert len(cloud.denied) == 4 and cloud.get(cs.CHAT_ROOT) is None and cloud.get(cs.AUDIT_ROOT) is None
