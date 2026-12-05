"""T004: Done, Reopen, Edit task and the completed list in TaskStore (in-memory Firebase tree, no network)."""
import json
from datetime import datetime, timedelta, timezone

import pytest

from app import cloud_tasks
from app.cloud_sync import MemoryTreeCloud
from app.data_store import TaskStoreError
from tests.taskhelpers import make_store

START = 1793600000000
TASKS = "ksm/tasks"


class Clock:
    def __init__(self, start=START):
        self.t = start

    def __call__(self):
        self.t += 1
        return self.t


def setup(tmp_path, **kw):
    cloud = MemoryTreeCloud(clock=Clock(START))
    store = make_store(tmp_path, cloud=cloud, **kw)
    return cloud, store


def far(days=60):
    return (datetime.now() + timedelta(days=days)).strftime("%Y-%m-%d %H:%M:%S")


def raw(cloud, tid):
    return cloud.get(f"{TASKS}/{tid}")


def write_calls(cloud):
    return [c for c in cloud.calls if c[0] in ("set", "update", "transaction")]


# ---- Done and Reopen ----------------------------------------------------------------------------------------

def test_done_hides_from_all_tasks_lists_in_done_tasks_newest_first(tmp_path):
    cloud, store = setup(tmp_path)
    a, b, c = (store.add_task(n, 2, 1, far()) for n in "ABC")
    store.set_done(a["id"])
    store.set_done(c["id"])
    store.sync_now()
    assert [t["id"] for t in store.all_tasks()] == [b["id"]]
    done = store.done_tasks()
    assert [t["id"] for t in done] == [c["id"], a["id"]]            # newest completion first
    assert all(t["done"] and isinstance(t["done_ms"], int) for t in done)
    assert done[0]["done_ms"] > done[1]["done_ms"]
    assert raw(cloud, a["id"])["done"] is True and isinstance(raw(cloud, a["id"])["done_at"], int)


def test_reopen_brings_it_back_in_the_same_cell_with_all_history(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 2, 3, far())
    before = store.get_task(t["id"])
    store.set_done(t["id"])
    back = store.reopen_task(t["id"])
    assert back["done"] is False and (back["imp"], back["urg"]) == (2, 3)
    assert [t2["id"] for t2 in store.all_tasks()] == [t["id"]]
    assert store.done_tasks() == []
    assert back["history"][:len(before["history"])] == before["history"]
    assert any(h.endswith("Marked done.") for h in back["history"]) and back["history"][-1].endswith("Reopened.")


def test_done_passes_extra_ext_fields_in_the_same_update(tmp_path):
    from app import task_ext
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far())
    extra = task_ext.ext_paths("review", 1, {"math": {"f": "f1", "done_ms": 1}})
    cloud.calls.clear()
    store.set_done(t["id"], extra_fields=extra)
    assert len([c for c in cloud.calls if c[0] == "update"]) == 1
    assert raw(cloud, t["id"])["ext"]["review"]["math"]["f"] == "f1"
    assert store.get_task(t["id"])["ext"]["review"]["v"] == 1


def test_done_and_reopen_refuse_missing_deleted_and_wrong_state_without_writing(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far())
    d = store.add_task("D", 1, 1, far())
    store.delete_task(d["id"])
    store.sync_now()
    cloud.calls.clear()
    for fn, arg in ((store.set_done, "nope"), (store.set_done, d["id"]), (store.reopen_task, "nope"),
                    (store.reopen_task, d["id"]), (store.reopen_task, t["id"])):
        with pytest.raises(TaskStoreError):
            fn(arg)
    store.set_done(t["id"])
    cloud.calls.clear()
    with pytest.raises(TaskStoreError):
        store.set_done(t["id"])                                       # already done
    assert write_calls(cloud) == []


def test_not_ready_store_refuses(tmp_path):
    cloud, store = setup(tmp_path, schema=None)
    for call in (lambda: store.set_done("x"), lambda: store.reopen_task("x"), lambda: store.edit_task("x", title="y")):
        with pytest.raises(TaskStoreError):
            call()
    assert store.done_tasks() == []


def test_auto_escalation_skips_done_tasks(tmp_path):
    cloud, store = setup(tmp_path)
    soon = (datetime.now() + timedelta(hours=5)).strftime("%Y-%m-%d %H:%M:%S")
    t = store.add_task("Soon", 1, 1, soon)
    store.set_done(t["id"])
    assert store.run_auto_escalation() in (True, False)
    assert raw(cloud, t["id"])["urg"] == 1


# ---- Edit ---------------------------------------------------------------------------------------------------

def test_edit_changes_everything_with_one_update_and_one_history_line(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("Old", 2, 2, far(10))
    n_hist = len(raw(cloud, t["id"])["history"])
    new_due = far(20)
    cloud.calls.clear()
    v = store.edit_task(t["id"], title="New title", expected_at=new_due, estimate_min=90, note="remember this")
    assert len([c for c in cloud.calls if c[0] == "update"]) == 1
    r = raw(cloud, t["id"])
    assert r["title"] == "New title" and r["ext"]["plan"] == {"v": 1, "estimate_min": 90, "note": "remember this"}
    assert len(r["history"]) == n_hist + 1
    line = sorted(r["history"].items())[-1][1]["line"]
    assert line.startswith("Edited: ") and 'title "Old" -> "New title"' in line and "estimate none -> 90 min" in line and "deadline" in line
    assert v["expected_at"] == new_due and v["title"] == "New title"
    assert (r["imp"], r["urg"]) == (2, 2)                                 # never touched


def test_edit_can_clear_deadline_estimate_and_note(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far(), estimate_min=30, note="n")
    assert raw(cloud, t["id"])["ext"]["plan"] == {"v": 1, "estimate_min": 30, "note": "n"}
    v = store.edit_task(t["id"], expected_at=None, estimate_min=None, note=None)
    r = raw(cloud, t["id"])
    assert "expected_at" not in r and v["expected_at"] == ""
    assert r["ext"]["plan"] == {"v": 1}
    line = sorted(r["history"].items())[-1][1]["line"]
    assert "deadline" in line and "-> none" in line and "estimate 30 -> none" in line and "note removed" in line


def test_edit_validates_input_and_writes_nothing_on_refusal(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far())
    snap = json.dumps(raw(cloud, t["id"]), sort_keys=True)
    for kw in ({"estimate_min": 0}, {"estimate_min": 14401}, {"estimate_min": 1.5}, {"estimate_min": True}, {"estimate_min": "90"},
               {"note": "x" * 2001}, {"title": "   "}, {"title": "x" * 501}):
        with pytest.raises(TaskStoreError):
            store.edit_task(t["id"], **kw)
    with pytest.raises(ValueError):
        store.edit_task(t["id"], expected_at="tomorrow")
    assert json.dumps(raw(cloud, t["id"]), sort_keys=True) == snap


def test_edit_history_line_is_cut_to_the_limit(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("a" * 500, 1, 1, far())
    store.edit_task(t["id"], title="b" * 500)
    line = sorted(raw(cloud, t["id"])["history"].items())[-1][1]["line"]
    assert len(line) <= cloud_tasks.LINE_MAX and line.endswith("…")


def test_edit_nothing_changed_writes_nothing(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far(), estimate_min=10)
    cloud.calls.clear()
    store.edit_task(t["id"], title="A", estimate_min=10, expected_at=t["expected_at"])
    store.edit_task(t["id"])
    assert write_calls(cloud) == []


def test_edit_refuses_done_deleted_and_missing(tmp_path):
    cloud, store = setup(tmp_path)
    a = store.add_task("A", 1, 1, far())
    b = store.add_task("B", 1, 1, far())
    store.set_done(a["id"])
    store.delete_task(b["id"])
    store.sync_now()
    cloud.calls.clear()
    for tid in (a["id"], b["id"], "nope"):
        with pytest.raises(TaskStoreError):
            store.edit_task(tid, title="X")
    assert write_calls(cloud) == []
    store.reopen_task(a["id"])
    assert store.edit_task(a["id"], title="X")["title"] == "X"


def test_extending_a_deadline_does_not_lower_an_escalated_urgency(tmp_path):
    cloud, store = setup(tmp_path)
    soon = (datetime.now() + timedelta(hours=5)).strftime("%Y-%m-%d %H:%M:%S")
    t = store.add_task("A", 2, 1, soon)
    assert store.run_auto_escalation() is True
    assert raw(cloud, t["id"])["urg"] == 3
    v = store.edit_task(t["id"], expected_at=far(90))
    assert raw(cloud, t["id"])["urg"] == 3 and v["urg"] == 3 and v["imp"] == 2


def test_add_task_with_estimate_and_note_and_newer_plan_is_not_overwritten(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far(), estimate_min=45, note="why")
    assert t["ext"]["plan"] == {"v": 1, "estimate_min": 45, "note": "why"}
    with pytest.raises(TaskStoreError):
        store.add_task("B", 1, 1, far(), estimate_min=0)
    cloud.update(f"{TASKS}/{t['id']}", {"ext/plan/v": 2})
    store.sync_now()
    with pytest.raises(TaskStoreError) as e:
        store.edit_task(t["id"], estimate_min=5)
    assert "update the app" in str(e.value).lower()
    assert store.edit_task(t["id"], title="Still editable")["title"] == "Still editable"


# ---- offline, unknown modules ----------------------------------------------------------------------------------

def test_a_done_write_made_offline_replays_once(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far())
    cloud.online = False
    store.set_done(t["id"])
    assert store.pending_count() == 1
    assert store.get_task(t["id"])["done"] is True and store.all_tasks() == []       # shown at once on top of the cache
    cloud.online = True
    store._ops.flush()
    store.sync_now()
    r = raw(cloud, t["id"])
    assert r["done"] is True
    assert [h["line"] for h in r["history"].values()].count("Marked done.") == 1
    store._ops.flush()
    assert [h["line"] for h in raw(cloud, t["id"])["history"].values()].count("Marked done.") == 1


def test_unknown_ext_modules_survive_done_reopen_and_edit(tmp_path):
    cloud, store = setup(tmp_path)
    t = store.add_task("A", 1, 1, far())
    cloud.update(f"{TASKS}/{t['id']}", {"ext/future_model/v": 9, "ext/future_model/x": "keep", "ext/work/v": 2, "unknown_top": 1})
    store.sync_now()
    store.edit_task(t["id"], title="B", estimate_min=5)
    store.set_done(t["id"])
    store.reopen_task(t["id"])
    store.sync_now()
    r = raw(cloud, t["id"])
    assert r["ext"]["future_model"] == {"v": 9, "x": "keep"} and r["ext"]["work"] == {"v": 2} and r["unknown_top"] == 1
    assert r["ext"]["plan"]["estimate_min"] == 5


def test_all_tasks_still_hides_done_and_deleted_and_delete_migrate_unchanged(tmp_path):
    cloud, store = setup(tmp_path)
    a = store.add_task("A", 1, 1, far())
    b = store.add_task("B", 1, 1, far())
    store.set_done(b["id"])
    assert [t["id"] for t in store.all_tasks()] == [a["id"]]
    assert store.migrate_task(a["id"], 2, 1)["imp"] == 2
    assert store.migrate_task(b["id"], 2, 1) is None                     # done: not on the matrix
    store.delete_task(a["id"])
    assert store.all_tasks() == []
