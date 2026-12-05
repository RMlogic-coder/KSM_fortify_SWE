"""6B-4: automatic escalation (DATA_LAYOUT rule 7), computed from `expected_at` and the real time and saved through the operation
layer by the "only goes up" rule with the fixed history keys `auto-24h` and `auto-1w`.

All on the in-memory Firebase tree: no network, no real keys, no owner data. Proves: the thresholds; done and deleted tasks are
skipped; two clients bumping at once leave ONE urgency change and ONE history line; the desktop time warp (Warp) never writes;
offline bumps are queued and arrive once; a stale cache cannot bring back a missing task; every write passes the Phase 6 rules."""
import shutil
import threading
import time
from datetime import datetime, timedelta, timezone

import pytest

from app import cloud_sync as cs
from app.cloud_tasks import AUTO_KEYS, TaskOps
from app.data_store import escalation_for
from app.gui.web_api import WebAPI
from tests.taskhelpers import make_store

NOW = datetime(2026, 11, 2, 12, 0, 0, tzinfo=timezone.utc)
WRITES = ("set", "update", "transaction", "delete")


def iso(dt):
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def rec(left, urg=1, imp=2, **extra):
    """A stored task record whose deadline is `left` after NOW."""
    r = {"title": "t", "imp": imp, "urg": urg, "created_at": iso(NOW - timedelta(days=30)), "expected_at": iso(NOW + left)}
    r.update(extra)
    return r


def fix_clock(*stores, now=NOW):
    """Put a fixed REAL clock under the stores (the Warp offset is still added on top for the screen)."""
    box = {"now": now}
    for s in stores:
        s._utc_now = lambda: box["now"]
    return box


def add(cloud, left, urg=1, imp=2, tid=None, tmp_path=None, **extra):
    """A task made by another device through the operation layer (so the store sees it only through its listener)."""
    ops = TaskOps(cloud)
    r = ops.add_task("Task", imp, urg, expected_at=iso(NOW + left), task_id=tid)
    assert r.state == "sent"
    if extra:
        cloud.update(f"ksm/tasks/{r.task_id}", dict(extra, updated_at=cs.SERVER_TIME))
    return r.task_id


def node(cloud, tid):
    return cloud.get(f"ksm/tasks/{tid}")


def auto_lines(cloud, tid):
    return {k: v["line"] for k, v in (node(cloud, tid).get("history") or {}).items() if k in AUTO_KEYS}


def writes(cloud):
    return [c for c in cloud.calls if c[0] in WRITES]


# ---- the rule itself (pure) ---------------------------------------------------------------------------------------------------

@pytest.mark.parametrize("left, urg, expected", [
    (timedelta(hours=24), 1, (3, "auto-24h")),                 # exactly 24 hours left counts ("24 hours or less")
    (timedelta(hours=24, seconds=1), 1, (2, "auto-1w")),       # one second more is the week window
    (timedelta(hours=3), 2, (3, "auto-24h")),
    (timedelta(days=7), 1, (2, "auto-1w")),                    # exactly 7 days counts
    (timedelta(days=7, seconds=1), 1, None),                   # just outside
    (timedelta(days=3), 2, None),                              # already at the week level
    (timedelta(days=3), 3, None),                              # never lowered
    (timedelta(hours=1), 3, None),
    (-timedelta(days=40), 1, (3, "auto-24h")),                 # overdue = 24 hours or less left
    (-timedelta(days=40), 2, (3, "auto-24h")),
])
def test_thresholds(left, urg, expected):
    got = escalation_for(rec(left, urg=urg), NOW)
    assert (got[0], got[1]) == expected if expected else got is None
    if expected:
        assert got[2].startswith("[AUTO] Urgency raised to") and 1 <= len(got[2]) <= 1000


def test_done_and_deleted_tasks_and_unusable_records_are_never_escalated():
    soon = timedelta(hours=2)
    assert escalation_for(rec(soon, done=True), NOW) is None
    assert escalation_for(rec(soon, done=True, done_at=1), NOW) is None
    assert escalation_for(rec(soon, deleted=True), NOW) is None
    assert escalation_for(rec(soon, done=False), NOW) is not None          # a reopened task is escalated again
    no_deadline = rec(soon)
    del no_deadline["expected_at"]
    assert escalation_for(no_deadline, NOW) is None
    for bad in ("", "tomorrow", "2026-11-03 18:29:59", "2026-11-03T18:29:59", 12345, None):
        assert escalation_for(rec(soon, expected_at=bad), NOW) is None, bad
    assert escalation_for(rec(soon, urg="x"), NOW) is None
    assert escalation_for("not a record", NOW) is None and escalation_for(None, NOW) is None


# ---- saving ----------------------------------------------------------------------------------------------------------------------

def test_24h_left_saves_urgency_3_with_one_auto_24h_history_line(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=3), urg=1, imp=2)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    assert s.run_auto_escalation() is True
    t = node(cloud, tid)
    assert (t["imp"], t["urg"]) == (2, 3)                                  # importance untouched
    assert list(auto_lines(cloud, tid)) == ["auto-24h"] and auto_lines(cloud, tid)["auto-24h"].startswith("[AUTO]")
    assert isinstance(t["updated_at"], int)
    assert [x["urg"] for x in s.all_tasks()] == [3]


def test_a_week_left_saves_urgency_2_with_auto_1w(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(days=5), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    s.run_auto_escalation()
    assert node(cloud, tid)["urg"] == 2 and list(auto_lines(cloud, tid)) == ["auto-1w"]


def test_a_task_far_in_the_future_or_already_urgent_writes_nothing(tmp_path):
    cloud = cs.MemoryTreeCloud()
    add(cloud, timedelta(days=30), urg=1)
    add(cloud, timedelta(hours=1), urg=3)
    add(cloud, timedelta(days=3), urg=2)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    before = len(writes(cloud))
    assert s.run_auto_escalation() is False
    assert len(writes(cloud)) == before


def test_both_windows_in_time_leave_two_different_lines_and_running_again_writes_nothing(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(days=5), urg=1)
    s = make_store(tmp_path, cloud)
    box = fix_clock(s)
    s.run_auto_escalation()
    assert node(cloud, tid)["urg"] == 2 and set(auto_lines(cloud, tid)) == {"auto-1w"}
    n = len(writes(cloud))
    assert s.run_auto_escalation() is False and len(writes(cloud)) == n   # the same state again: no write, no network round trip
    box["now"] = NOW + timedelta(days=4, hours=12)                        # now about 12 hours are left
    assert s.run_auto_escalation() is True
    assert node(cloud, tid)["urg"] == 3 and set(auto_lines(cloud, tid)) == {"auto-1w", "auto-24h"}


def test_the_same_state_is_not_sent_again_on_every_screen_refresh(tmp_path):
    cloud = cs.MemoryTreeCloud()
    add(cloud, timedelta(hours=3), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    s.run_auto_escalation()
    n = len(writes(cloud))
    for _ in range(20):
        s.run_auto_escalation()
    assert len(writes(cloud)) == n


def test_a_done_or_deleted_task_is_not_escalated_and_nothing_is_written_for_it(tmp_path):
    cloud = cs.MemoryTreeCloud()
    done = add(cloud, timedelta(hours=2), urg=1, done=True, done_at=1793600000000)
    gone = add(cloud, timedelta(hours=2), urg=1, deleted=True)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    before = len(writes(cloud))
    assert s.run_auto_escalation() is False
    assert len(writes(cloud)) == before
    assert node(cloud, done)["urg"] == 1 and node(cloud, gone)["urg"] == 1
    assert not auto_lines(cloud, done) and not auto_lines(cloud, gone)
    assert s.all_tasks() == []                                             # neither is shown either


def test_a_task_marked_done_by_another_device_just_before_is_not_changed_by_a_stale_cache(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=2), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    TaskOps(cloud).delete_task(tid)                                        # another device deletes it
    s._snap[tid].pop("deleted", None)                                      # ... but this cache has not heard yet
    s.run_auto_escalation()
    t = node(cloud, tid)
    assert t["deleted"] is True and t["urg"] == 1 and not auto_lines(cloud, tid)   # the transaction saw the delete and wrote nothing


def test_a_stale_cache_never_brings_back_a_task_that_is_missing_in_firebase(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    s._snap["ghost"] = rec(timedelta(hours=2))                             # in the cache only
    before = dict(cloud.tree)
    s.run_auto_escalation()
    assert cloud.get("ksm/tasks/ghost") is None and cloud.tree == before


# ---- two clients at once ----------------------------------------------------------------------------------------------------------

def test_two_clients_bumping_one_after_the_other_leave_one_urgency_change_and_one_history_line(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=3), urg=1)
    a = make_store(tmp_path, cloud, name="a")
    b = make_store(tmp_path, cloud, name="b")
    fix_clock(a, b)
    b._snap[tid]["urg"] = 1                                                # b still believes urgency is 1
    a.run_auto_escalation()
    b._snap[tid]["urg"] = 1
    b.run_auto_escalation()                                                # b's operation finds it already raised
    t = node(cloud, tid)
    assert t["urg"] == 3
    assert [k for k in t["history"] if k in AUTO_KEYS] == ["auto-24h"] and len(t["history"]) == 2   # Created + one auto line


def test_two_clients_bumping_at_the_very_same_moment_from_two_threads_leave_one_history_line(tmp_path):
    for round_no in range(15):
        cloud = cs.MemoryTreeCloud()
        tid = add(cloud, timedelta(hours=3), urg=1)
        a = make_store(tmp_path, cloud, name=f"a{round_no}")
        b = make_store(tmp_path, cloud, name=f"b{round_no}")
        fix_clock(a, b)
        gate = threading.Barrier(2)

        def go(store):
            gate.wait()
            store.run_auto_escalation()
        ts = [threading.Thread(target=go, args=(x,)) for x in (a, b)]
        [t.start() for t in ts]
        [t.join() for t in ts]
        t = node(cloud, tid)
        assert t["urg"] == 3 and [k for k in t["history"] if k in AUTO_KEYS] == ["auto-24h"], round_no
        assert len(t["history"]) == 2


def test_even_a_forced_second_write_with_the_same_key_leaves_one_line_not_two():
    """The fixed key is the second safety: two operations that both got through (for example an old queued one) still share one entry."""
    cloud = cs.MemoryTreeCloud()
    ops_a, ops_b = TaskOps(cloud, clock=lambda: 1793600000001), TaskOps(cloud, clock=lambda: 1793600099999)
    tid = ops_a.add_task("T", 2, 1, expected_at=iso(NOW + timedelta(hours=3))).task_id
    assert ops_a.escalate_task(tid, 3, "auto-24h", line="[AUTO] first").state == "sent"
    cloud.update(f"ksm/tasks/{tid}", {"urg": 3, "updated_at": cs.SERVER_TIME})
    ops_b._apply({"op": "history", "id": tid, "at_ms": 1793600099999, "key": "auto-24h", "line": "[AUTO] second"})
    assert len([k for k in node(cloud, tid)["history"] if k == "auto-24h"]) == 1


def test_escalate_task_refuses_bad_input_and_never_lowers_or_changes_importance():
    cloud = cs.MemoryTreeCloud()
    ops = TaskOps(cloud)
    tid = ops.add_task("T", 3, 3).task_id
    for args in ((tid, 4, "auto-24h"), (tid, 0, "auto-24h"), (tid, "3", "auto-24h"), (tid, 3, "h1793600000000-abcd"), (tid, 3, "auto-3d"),
                 ("bad id!", 3, "auto-24h")):
        assert ops.escalate_task(*args).state == "invalid", args
    before = node(cloud, tid)
    r = ops.escalate_task(tid, 2, "auto-1w")                               # lower than stored: nothing happens
    assert r.state == "noop" and node(cloud, tid) == before
    low = ops.add_task("L", 2, 1).task_id
    ops.escalate_task(low, 3, "auto-24h")
    assert (node(cloud, low)["imp"], node(cloud, low)["urg"]) == (2, 3)


# ---- Warp never writes ------------------------------------------------------------------------------------------------------------------

@pytest.mark.parametrize("days, hours", [(30, 0), (0, 0.001), (-3, 0), (0, -1)])
def test_warp_not_zero_writes_nothing_but_the_screen_shows_the_warped_urgency(tmp_path, days, hours):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(days=20), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    s.set_time_warp(days=days, hours=hours)
    before = len(writes(cloud)), dict(cloud.tree)
    assert s.run_auto_escalation() is False
    assert (len(writes(cloud)), cloud.tree) == before and node(cloud, tid)["urg"] == 1 and not auto_lines(cloud, tid)
    assert s.warped is True


def test_the_screen_follows_the_warp_without_writing_and_real_saving_resumes_at_zero(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(days=20), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    assert [t["urg"] for t in s.all_tasks()] == [1]
    s.set_time_warp(days=19.5)                                             # about 12 hours left on the warped clock
    assert [t["urg"] for t in s.all_tasks()] == [3]                        # shown ...
    assert s.run_auto_escalation() is False and node(cloud, tid)["urg"] == 1   # ... never saved
    s.set_time_warp(days=0)
    assert [t["urg"] for t in s.all_tasks()] == [1]                        # real time again: far in the future
    assert s.run_auto_escalation() is False and node(cloud, tid)["urg"] == 1


def test_the_saved_value_comes_from_the_real_clock_not_the_warp(tmp_path):
    """With Warp zero the real clock decides. A warp that is switched on and off again leaves no trace in Firebase."""
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(days=20), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    s.set_time_warp(days=19.9)
    s.run_auto_escalation()
    s.set_time_warp(days=0)
    s.run_auto_escalation()
    assert node(cloud, tid)["urg"] == 1 and not auto_lines(cloud, tid)


def test_warp_switched_on_while_a_send_is_waiting_stops_the_write(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=2), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    todo = [(tid, (3, "auto-24h", "[AUTO] x"))]
    s.set_time_warp(hours=1)
    s._send_escalations(todo)
    assert node(cloud, tid)["urg"] == 1 and not auto_lines(cloud, tid)


# ---- offline, background, guard ------------------------------------------------------------------------------------------------------------

def test_offline_the_bump_is_queued_shown_at_once_and_arrives_exactly_once_after_reconnecting(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=3), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    cloud.online = False
    assert s.run_auto_escalation() is True                                 # never raises
    assert s.pending_count() == 1 and [t["urg"] for t in s.all_tasks()] == [3]
    s.run_auto_escalation()
    assert s.pending_count() == 1                                          # not queued twice
    cloud.online = True
    s.sync_now()
    assert s.pending_count() == 0
    t = node(cloud, tid)
    assert t["urg"] == 3 and [k for k in t["history"] if k in AUTO_KEYS] == ["auto-24h"]


def test_a_queued_bump_that_lost_the_race_after_reconnecting_writes_nothing_more(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=3), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    cloud.online = False
    s.run_auto_escalation()
    cloud.online = True
    TaskOps(cloud).escalate_task(tid, 3, "auto-24h", line="[AUTO] from another device")   # the other client gets there first
    s.sync_now()
    t = node(cloud, tid)
    assert t["urg"] == 3 and t["history"]["auto-24h"]["line"] == "[AUTO] from another device" and s.pending_count() == 0
    assert len([k for k in t["history"] if k in AUTO_KEYS]) == 1


def test_a_failing_send_does_not_raise_and_is_tried_again_only_after_a_pause(tmp_path, monkeypatch):
    cloud = cs.MemoryTreeCloud()
    add(cloud, timedelta(hours=3), urg=1)
    s = make_store(tmp_path, cloud)
    fix_clock(s)
    monkeypatch.setattr(s._ops, "escalate_task", lambda *a, **k: (_ for _ in ()).throw(RuntimeError("boom")))
    assert s.run_auto_escalation() is True                                 # contained
    assert s.run_auto_escalation() is False                                # paused (no hammering every second)
    s._esc_next = 0.0
    monkeypatch.undo()
    assert s.run_auto_escalation() is True


def test_nothing_is_written_while_the_store_is_not_ready(tmp_path):
    cloud = cs.MemoryTreeCloud()
    cloud.set("ksm/tasks/101", rec(timedelta(hours=2)))
    s = make_store(tmp_path, cloud, schema=1)
    fix_clock(s)
    before = dict(cloud.tree)
    assert s.run_auto_escalation() is False and cloud.tree == before


def test_the_screen_refresh_does_not_wait_for_the_network_when_the_store_runs_in_the_background(tmp_path):
    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=3), urg=1)
    s = make_store(tmp_path, cloud, background=True)
    for _ in range(100):
        if s.ready and s.all_tasks():
            break
        time.sleep(0.05)
    fix_clock(s)
    gate, entered = threading.Event(), threading.Event()
    real = s._ops.escalate_task

    def slow(*a, **k):
        entered.set()
        gate.wait(5)
        return real(*a, **k)
    s._ops.escalate_task = slow
    t0 = time.time()
    assert s.run_auto_escalation() is True
    assert time.time() - t0 < 1.0                                          # returned while the send is still blocked
    assert entered.wait(3) and node(cloud, tid)["urg"] == 1
    assert s.run_auto_escalation() is True                                 # a second refresh does not start a second worker
    gate.set()
    for _ in range(100):
        if node(cloud, tid)["urg"] == 3:
            break
        time.sleep(0.05)
    assert node(cloud, tid)["urg"] == 3 and len([k for k in node(cloud, tid)["history"] if k in AUTO_KEYS]) == 1
    s.stop()


def test_the_screen_refresh_of_the_webapi_saves_the_escalation(tmp_path):
    import json
    from app import config

    class Fake:
        available = False

    cloud = cs.MemoryTreeCloud()
    tid = add(cloud, timedelta(hours=3), urg=1)
    store = make_store(tmp_path, cloud)
    fix_clock(store)
    api = WebAPI(store, Fake(), Fake(), Fake())
    snap = json.loads(api.get_snapshot())
    assert [t["urg"] for t in snap["tasks"]] == [3] and node(cloud, tid)["urg"] == 3
    api.apply_warp(30, 0)                                                  # the Warp tool from the screen
    tid2 = add(cloud, timedelta(days=60), urg=1)
    api.get_snapshot()
    assert node(cloud, tid2)["urg"] == 1


# ---- every escalation write passes the Phase 6 rules (local copy of the rules, Node) ------------------------------------------------------------

@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is needed for the local rules simulator")
def test_every_escalation_write_is_accepted_by_the_phase_6_rules(tmp_path):
    from test_cloud_tasks import RulesCloud
    cloud = RulesCloud()
    tid = TaskOps(cloud).add_task("Rules", 2, 1, expected_at=iso(NOW + timedelta(days=5))).task_id
    s = make_store(tmp_path, cloud)
    box = fix_clock(s)
    s.run_auto_escalation()
    box["now"] = NOW + timedelta(days=4, hours=12)
    s.run_auto_escalation()
    assert cloud.denied == [], cloud.denied
    t = node(cloud, tid)
    assert t["urg"] == 3 and set(k for k in t["history"] if k in AUTO_KEYS) == {"auto-1w", "auto-24h"} and cloud.checked >= 3
