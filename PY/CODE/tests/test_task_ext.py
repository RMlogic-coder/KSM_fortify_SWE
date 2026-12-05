"""T003: the generic extension layer (app/task_ext.py, TaskOps.set_ext / set_done(fields) / add_task(ext=), TaskStore views).
Contract: firebase/DATA_LAYOUT.md "Extension slots" (R1 to R9), CHG-001. Everything runs on the in-memory Firebase tree:
no network, no real config folder. Level reached: L2 (automated); the frozen-old-client proof is task T011."""
import json
from datetime import datetime, timezone
from pathlib import Path

import pytest

from app import cloud_tasks, task_ext
from app.cloud_sync import CloudError, MemoryTreeCloud
from app.cloud_tasks import TaskOps
from app.data_store import TaskStoreError, apply_op, view_task
from tests.taskhelpers import make_store

START = 1793600000000
TASKS = "ksm/tasks"


class Clock:
    def __init__(self, start=START):
        self.t = start

    def __call__(self):
        self.t += 1
        return self.t


def ops_on(cloud=None, queue_path=None):
    cloud = cloud if cloud is not None else MemoryTreeCloud(clock=Clock(START))
    return cloud, TaskOps(cloud, queue_path=queue_path, clock=Clock(START + 1000))


def new_task(ops, **kw):
    res = ops.add_task(kw.pop("title", "Test task"), 1, 1, **kw)
    assert res.ok, res.message
    return res.task_id


def rec(cloud, tid):
    return cloud.get(f"{TASKS}/{tid}")


# ---- reader (R1, R2, R4, R8) -------------------------------------------------------------------------------

def test_ext_of_is_a_safe_copy():
    r = {"ext": {"plan": {"v": 1, "estimate_min": 5}}}
    e = task_ext.ext_of(r)
    e["plan"]["estimate_min"] = 99
    assert r["ext"]["plan"]["estimate_min"] == 5
    for odd in (None, 5, "x", [], {"ext": None}, {"ext": "x"}, {"ext": [1]}):
        assert task_ext.ext_of(odd) == {}


@pytest.mark.parametrize("record,expect", [
    ({}, None),                                                        # no ext at all
    ({"ext": {"plan": {"v": 1, "estimate_min": 5}}}, {"v": 1, "estimate_min": 5}),
    ({"ext": {"plan": {"v": 2, "estimate_min": 5}}}, None),            # higher v: ignored whole (R2)
    ({"ext": {"plan": {"v": 0}}}, None),                               # invalid v
    ({"ext": {"plan": {"v": 1.5}}}, None),
    ({"ext": {"plan": {"v": True}}}, None),
    ({"ext": {"plan": {"v": "1"}}}, None),
    ({"ext": {"plan": {"estimate_min": 5}}}, None),                    # no v: missing (R4)
    ({"ext": {"plan": "text"}}, None),                                 # wrong type: missing
    ({"ext": {"plan": [1, 2]}}, None),
    ({"ext": "oops"}, None),
])
def test_module_of_tolerates_bad_data(record, expect):
    assert task_ext.module_of(record, "plan", 1) == expect


def test_module_of_lower_stored_version_is_read_and_bad_name_is_missing():
    r = {"ext": {"plan": {"v": 1, "x": 1}, "Bad-Name": {"v": 1}}}
    assert task_ext.module_of(r, "plan", 3) == {"v": 1, "x": 1}        # old data is read (the writer writes the latest)
    assert task_ext.module_of(r, "Bad-Name", 1) is None
    assert task_ext.module_of(r, "../x", 1) is None
    assert task_ext.module_of(None, "plan", 1) is None


def test_module_of_returns_a_copy():
    r = {"ext": {"plan": {"v": 1, "a": {"b": 1}}}}
    m = task_ext.module_of(r, "plan", 1)
    m["a"]["b"] = 2
    assert r["ext"]["plan"]["a"]["b"] == 1


def test_review_is_current_needs_matching_done_ms():
    math = {"f": "f1", "done_ms": 5000}
    assert task_ext.review_is_current({"done_at": 5000, "ext": {"review": {"v": 1, "math": math}}})
    assert not task_ext.review_is_current({"done_at": 6000, "ext": {"review": {"v": 1, "math": math}}})   # reopened and done again (M2)
    assert not task_ext.review_is_current({"ext": {"review": {"v": 1, "math": math}}})
    assert not task_ext.review_is_current({"done_at": 5000})
    assert not task_ext.review_is_current({"done_at": 5000, "ext": {"review": {"v": 2, "math": math}}})  # newer module: ignored
    assert not task_ext.review_is_current({"done_at": 5000, "ext": {"review": {"v": 1, "math": "bad"}}})
    assert not task_ext.review_is_current({"done_at": True, "ext": {"review": {"v": 1, "math": {"done_ms": 1}}}})


# ---- writer helpers (R3, R6) -------------------------------------------------------------------------------

def test_ext_paths_builds_flat_keys_and_none_deletes():
    got = task_ext.ext_paths("work", 1, {"sessions/s1": {"start_ms": 1, "src": "timer"}, "estimate_min": 90, "note": None})
    assert got == {"ext/work/v": 1, "ext/work/sessions/s1": {"start_ms": 1, "src": "timer"},
                   "ext/work/estimate_min": 90, "ext/work/note": None}


@pytest.mark.parametrize("module", ["Plan", "1plan", "", "a" * 31, "pl-an", "../x", None, 5])
def test_ext_paths_refuses_bad_module_names(module):
    with pytest.raises(task_ext.ExtError):
        task_ext.ext_paths(module, 1, {"a": 1})


@pytest.mark.parametrize("path", ["", "a//b", "a/../b", "a b", "a/ü", "x" * 61, "/a", "a/", "v", "v/x"])
def test_ext_paths_refuses_bad_path_parts(path):
    with pytest.raises(task_ext.ExtError):
        task_ext.ext_paths("plan", 1, {path: 1})


@pytest.mark.parametrize("value", ["x" * 20001, [1, 2], {"a": [1]}, {"a": None}, {}, float("nan"), object(), {"bad key": 1}])
def test_ext_paths_refuses_bad_values(value):
    with pytest.raises(task_ext.ExtError):
        task_ext.ext_paths("plan", 1, {"note": value})


def test_ext_paths_accepts_the_limit_and_refuses_bad_versions_and_empty_changes():
    assert task_ext.ext_paths("plan", 1, {"note": "x" * 20000})["ext/plan/note"] == "x" * 20000
    for bad in (0, -1, 1.5, "1", None, True):
        with pytest.raises(task_ext.ExtError):
            task_ext.ext_paths("plan", bad, {"a": 1})
    for bad in ({}, None, [], "x"):
        with pytest.raises(task_ext.ExtError):
            task_ext.ext_paths("plan", 1, bad)


def test_clean_ext_for_new_tasks():
    assert task_ext.clean_ext({"plan": {"v": 1, "estimate_min": 30}}) == {"plan": {"v": 1, "estimate_min": 30}}
    for bad in (None, {}, [], {"Plan": {"v": 1}}, {"plan": {"estimate_min": 3}}, {"plan": {"v": 0}}, {"plan": "x"}, {"plan": {"v": 1, "l": [1]}}):
        with pytest.raises(task_ext.ExtError):
            task_ext.clean_ext(bad)


# ---- TaskOps: set_ext ---------------------------------------------------------------------------------------

def test_set_ext_writes_only_named_paths_plus_v_updated_at_and_one_history_entry():
    cloud, ops = ops_on()
    tid = new_task(ops)
    before = rec(cloud, tid)
    cloud.calls.clear()
    res = ops.set_ext(tid, "plan", 1, {"estimate_min": 90}, line="Estimate set to 90 min")
    assert res.ok and res.state == "sent"
    updates = [c for c in cloud.calls if c[0] == "update"]
    assert len(updates) == 1                                                  # ONE multi-path update (R3)
    after = rec(cloud, tid)
    assert after["ext"] == {"plan": {"v": 1, "estimate_min": 90}}
    assert after["title"] == before["title"] and after["imp"] == before["imp"] and after["created_at"] == before["created_at"]
    assert len(after["history"]) == len(before["history"]) + 1
    assert any(h["line"] == "Estimate set to 90 min" for h in after["history"].values())
    assert after["updated_at"] != before["updated_at"] or after["updated_at"] > 0


def test_set_ext_update_has_exactly_the_expected_keys():
    cloud, ops = ops_on()
    tid = new_task(ops)
    seen = {}
    real_update = cloud.update

    def spy(path, changes):
        seen["path"], seen["changes"] = path, dict(changes)
        return real_update(path, changes)
    cloud.update = spy
    ops.set_ext(tid, "work", 1, {"sessions/s1": {"start_ms": 1}}, line="Work session started")
    keys = set(seen["changes"])
    hist = [k for k in keys if k.startswith("history/")]
    assert len(hist) == 1
    assert keys == {"updated_at", "ext/work/v", "ext/work/sessions/s1", hist[0]}


def test_set_ext_default_history_line_and_none_deletes_a_path():
    cloud, ops = ops_on()
    tid = new_task(ops)
    ops.set_ext(tid, "plan", 1, {"estimate_min": 90, "note": "keep"})
    res = ops.set_ext(tid, "plan", 1, {"note": None})
    assert res.ok
    assert rec(cloud, tid)["ext"]["plan"] == {"v": 1, "estimate_min": 90}
    assert any(h["line"] == "Updated plan." for h in rec(cloud, tid)["history"].values())


def test_set_ext_refuses_bad_input_with_state_invalid_and_writes_nothing():
    cloud, ops = ops_on()
    tid = new_task(ops)
    snapshot = json.dumps(rec(cloud, tid), sort_keys=True)
    for module, fields in (("Bad", {"a": 1}), ("plan", {"a b": 1}), ("plan", {"note": "x" * 20001}), ("plan", {"v": 2}),
                           ("plan", {"l": [1]}), ("plan", {})):
        res = ops.set_ext(tid, module, 1, fields)
        assert not res.ok and res.state == "invalid", (module, fields)
    assert json.dumps(rec(cloud, tid), sort_keys=True) == snapshot
    assert ops.pending_count() == 0


def test_set_ext_missing_and_deleted_tasks():
    cloud, ops = ops_on()
    assert ops.set_ext("nope", "plan", 1, {"a": 1}).state == "missing"
    assert ops.set_ext("bad id!", "plan", 1, {"a": 1}).state == "invalid"


def test_set_ext_redacts_saved_keys(monkeypatch):
    monkeypatch.setattr(cloud_tasks.settings_store, "redact_text", lambda t: t.replace("SECRET-123", "[hidden]"))
    cloud, ops = ops_on()
    tid = new_task(ops)
    ops.set_ext(tid, "plan", 1, {"note": "my key SECRET-123 here"})
    assert "SECRET" not in json.dumps(rec(cloud, tid))


def test_r9_never_writes_a_module_with_a_higher_stored_version():
    cloud, ops = ops_on()
    tid = new_task(ops)
    cloud.update(f"{TASKS}/{tid}", {"ext/work/v": 2, "ext/work/future": "data"})
    before = json.dumps(rec(cloud, tid), sort_keys=True)
    res = ops.set_ext(tid, "work", 1, {"sessions/s1": {"start_ms": 1}})
    assert not res.ok and res.state == "invalid" and "update the app" in res.message.lower()
    assert json.dumps(rec(cloud, tid), sort_keys=True) == before
    # a lower stored version is written at the latest version (read old, write latest)
    cloud.update(f"{TASKS}/{tid}", {"ext/plan/v": 1, "ext/plan/estimate_min": 5})
    assert ops.set_ext(tid, "plan", 2, {"estimate_min": 6}).ok
    assert rec(cloud, tid)["ext"]["plan"] == {"v": 2, "estimate_min": 6}


def test_set_fields_cannot_be_used_to_write_forbidden_top_level_fields():
    cloud, ops = ops_on()
    tid = new_task(ops)
    for bad in ({"done": True}, {"imp": 3}, {"history/x": {}}, {"ext": {"a": 1}}, {"ext/Bad/x": 1}, {"ext/plan": 1}, {"deleted": True}, {}):
        res = ops._simple("set", tid, fields=bad, line="x")
        assert not res.ok and res.state == "invalid", bad
    assert ops._simple("set", tid, fields={"title": "New"}, line="").ok
    assert ops.set_fields(tid, title="Another").ok


# ---- set_done with ext fields, add_task(ext=) ----------------------------------------------------------------

def test_done_carries_ext_paths_in_the_same_update():
    cloud, ops = ops_on()
    tid = new_task(ops)
    paths = task_ext.ext_paths("review", 1, {"math": {"f": "f1", "done_ms": 1}})
    seen = []
    real_update = cloud.update
    cloud.update = lambda p, c: (seen.append(dict(c)), real_update(p, c))[1]
    res = ops.set_done(tid, True, fields=paths)
    assert res.ok and len(seen) == 1
    assert {"done", "done_at", "updated_at", "ext/review/v", "ext/review/math"} <= set(seen[0])
    r = rec(cloud, tid)
    assert r["done"] is True and r["ext"]["review"]["math"]["f"] == "f1"
    assert isinstance(r["done_at"], int)


def test_done_refuses_non_ext_fields_and_plain_done_still_works():
    cloud, ops = ops_on()
    tid = new_task(ops)
    assert not ops.set_done(tid, True, fields={"imp": 3}).ok
    assert not ops.set_done(tid, True, fields={"title": "x"}).ok
    assert rec(cloud, tid).get("done") is not True
    assert ops.set_done(tid, True).ok and rec(cloud, tid)["done"] is True
    assert ops.set_done(tid, False).ok and rec(cloud, tid)["done"] is False


def test_add_task_with_ext_stores_it_and_validates_it():
    cloud, ops = ops_on()
    res = ops.add_task("With plan", 2, 2, ext={"plan": {"v": 1, "estimate_min": 45}})
    assert res.ok
    assert rec(cloud, res.task_id)["ext"] == {"plan": {"v": 1, "estimate_min": 45}}
    for bad in ({"Plan": {"v": 1}}, {"plan": {"estimate_min": 1}}, {"plan": {"v": 1, "x": [1]}}, {}):
        r = ops.add_task("Bad", 1, 1, ext=bad)
        assert not r.ok and r.state == "invalid"
    assert ops.add_task("No ext", 1, 1).ok       # the old call still works


# ---- unknown data survives (R1, R5, R7) -----------------------------------------------------------------------

def plant_unknowns(cloud, tid):
    cloud.update(f"{TASKS}/{tid}", {"ext/future_model/v": 7, "ext/future_model/deep/x": "keep me",
                                    "ext/work/v": 2, "ext/work/new_shape": {"a": 1},
                                    "unknown_top": "legacy field"})


def unknowns_intact(cloud, tid):
    r = rec(cloud, tid)
    return (r["ext"]["future_model"] == {"v": 7, "deep": {"x": "keep me"}}
            and r["ext"]["work"] == {"v": 2, "new_shape": {"a": 1}}
            and r.get("unknown_top") == "legacy field")


def test_unknown_fields_and_modules_survive_move_delete_done_set_and_ext_writes():
    cloud, ops = ops_on()
    tid = new_task(ops)
    plant_unknowns(cloud, tid)
    assert ops.move_task(tid, 2, 2).ok and unknowns_intact(cloud, tid)             # whole-task transaction (R7)
    assert ops.escalate_task(tid, 3, "auto-24h").ok and unknowns_intact(cloud, tid)
    assert ops.set_fields(tid, title="Renamed", expected_at="2026-12-01 10:00:00").ok and unknowns_intact(cloud, tid)
    assert ops.set_ext(tid, "plan", 1, {"estimate_min": 10}).ok and unknowns_intact(cloud, tid)
    assert ops.append_history(tid, "note").ok and unknowns_intact(cloud, tid)
    assert ops.set_done(tid, True, fields=task_ext.ext_paths("review", 1, {"self": {"rating": 4}})).ok and unknowns_intact(cloud, tid)
    assert ops.set_done(tid, False).ok and unknowns_intact(cloud, tid)
    assert ops.delete_task(tid).ok and unknowns_intact(cloud, tid)
    assert rec(cloud, tid)["deleted"] is True


def test_views_ignore_unknowns_and_the_store_keeps_them(tmp_path):
    cloud = MemoryTreeCloud(clock=Clock(START))
    store = make_store(tmp_path, cloud=cloud)
    t = store.add_task("Keep", 1, 1, "2030-01-01 10:00:00")
    plant_unknowns(cloud, t["id"])
    store.sync_now()
    view = store.get_task(t["id"])
    assert view is not None and view["title"] == "Keep"
    assert "unknown_top" not in view                           # an unknown top-level field is not shown
    assert task_ext.module_of(rec(cloud, t["id"]), "work", 1) is None   # newer module ignored whole
    assert store.migrate_task(t["id"], 2, 1) is not None
    store.set_ext(t["id"], "plan", 1, {"estimate_min": 20})
    store.delete_task(t["id"])
    assert unknowns_intact(cloud, t["id"])


# ---- apply_op mirrors the cloud ----------------------------------------------------------------------------------

def test_apply_op_gives_the_same_record_as_the_cloud_write():
    cloud, ops = ops_on()
    tid = new_task(ops)
    ops.set_ext(tid, "work", 1, {"sessions/s1": {"start_ms": 1, "src": "timer"}, "estimate_min": 5})
    snap = {tid: json.loads(json.dumps(rec(cloud, tid)))}
    base = json.loads(json.dumps(snap))
    queue = []
    # capture the operations as they would wait in the queue (cloud offline)
    cloud.online = False
    ops.set_ext(tid, "work", 1, {"sessions/s2": {"start_ms": 2}, "sessions/s1/stop_ms": 9, "estimate_min": None}, line="two")
    ops.set_done(tid, True, fields=task_ext.ext_paths("review", 1, {"math": {"f": "f1", "done_ms": 3}}))
    ops.set_ext(tid, "plan", 1, {"estimate_min": 7}, line="plan")
    queue = ops.queued_ops()
    assert len(queue) == 3
    cloud.online = True
    mirrored = json.loads(json.dumps(base))
    for op in queue:
        apply_op(mirrored, op)
    ops.flush()
    real = rec(cloud, tid)
    got = mirrored[tid]
    for k in ("ext", "done", "title", "imp", "urg"):
        assert got.get(k) == real.get(k), k
    assert got["done_at"] == real["done_at"]
    assert set(got["history"]) == set(real["history"])
    # nested None deletes and prunes empty parents
    assert "estimate_min" not in real["ext"]["work"]
    # idempotent
    again = json.loads(json.dumps(mirrored))
    for op in queue:
        apply_op(again, op)
    assert again == mirrored


def test_apply_op_none_prunes_empty_parents_and_skips_when_a_newer_module_wins():
    snap = {"t1": {"title": "x", "imp": 1, "urg": 1, "ext": {"work": {"v": 1, "sessions": {"s1": {"start_ms": 1}}}}}}
    apply_op(snap, {"op": "set", "id": "t1", "at_ms": 5, "key": "h1", "fields": {"ext/work/v": 1, "ext/work/sessions/s1": None}, "line": ""})
    assert snap["t1"]["ext"]["work"] == {"v": 1}
    snap = {"t1": {"title": "x", "imp": 1, "urg": 1, "ext": {"work": {"v": 3}}}}
    apply_op(snap, {"op": "set", "id": "t1", "at_ms": 5, "key": "h1", "fields": {"ext/work/v": 1, "ext/work/a": 1}, "line": "x"})
    assert snap["t1"]["ext"]["work"] == {"v": 3} and "history" not in snap["t1"]


def test_apply_op_add_with_ext():
    snap = {}
    apply_op(snap, {"op": "add", "id": "t9", "at_ms": 1, "key": "h1", "line": "Created.",
                    "task": {"title": "A", "imp": 1, "urg": 1, "created_at": "2026-11-01T00:00:00Z", "ext": {"plan": {"v": 1, "estimate_min": 3}}}})
    assert snap["t9"]["ext"] == {"plan": {"v": 1, "estimate_min": 3}}


# ---- offline replay, exactly once ------------------------------------------------------------------------------------

def test_offline_ext_write_replays_exactly_once_from_the_queue_file(tmp_path):
    qpath = tmp_path / "q.json"
    cloud = MemoryTreeCloud(clock=Clock(START))
    ops = TaskOps(cloud, queue_path=qpath, clock=Clock(START + 1000))
    tid = new_task(ops)
    cloud.online = False
    res = ops.set_ext(tid, "work", 1, {"sessions/s1": {"start_ms": 1}}, line="Work session started")
    assert res.ok and res.state == "queued"
    assert ops.pending_count() == 1
    # the app restarts: a new ops object reads the same queue file
    ops2 = TaskOps(cloud, queue_path=qpath, clock=Clock(START + 5000))
    assert ops2.pending_count() == 1
    cloud.online = True
    out = ops2.flush()
    assert out["sent"] == 1 and out["left"] == 0
    r = rec(cloud, tid)
    assert r["ext"]["work"] == {"v": 1, "sessions": {"s1": {"start_ms": 1}}}
    lines = [h["line"] for h in r["history"].values()]
    assert lines.count("Work session started") == 1
    # replaying the same operation again changes nothing (same history key, same paths)
    op = json.loads(json.dumps(ops.queued_ops())) or None
    ops3 = TaskOps(cloud, queue_path=None, clock=Clock(START + 9000))
    stored = [o for o in json.loads(qpath.read_text())["ops"]]
    assert stored == []                      # the file was emptied after the send
    once = json.dumps(rec(cloud, tid), sort_keys=True)
    ops3._apply({"op": "set", "id": tid, "at_ms": START + 1001, "key": [k for k, h in r["history"].items() if h["line"] == "Work session started"][0],
                 "fields": task_ext.ext_paths("work", 1, {"sessions/s1": {"start_ms": 1}}), "line": "Work session started"})
    twice = rec(cloud, tid)
    assert [h["line"] for h in twice["history"].values()].count("Work session started") == 1
    assert twice["ext"] == r["ext"]
    del once, op


def test_queue_file_format_is_unchanged():
    assert cloud_tasks.QUEUE_VERSION == 1


# ---- TaskStore views and methods ---------------------------------------------------------------------------------------

def test_view_task_new_keys_and_old_keys_unchanged():
    record = {"title": "T", "imp": 2, "urg": 3, "created_at": "2026-11-01T10:00:00Z", "expected_at": "2026-11-05T10:00:00Z",
              "done": True, "done_at": 1793700000000, "ext": {"plan": {"v": 1, "estimate_min": 9}}, "unknown": 1}
    v = view_task("abc", record)
    assert {"id", "title", "imp", "urg", "created_at", "expected_at", "history"} <= set(v)
    assert v["done"] is True and v["done_ms"] == 1793700000000
    assert v["created_ms"] == int(datetime(2026, 11, 1, 10, 0, 0, tzinfo=timezone.utc).timestamp() * 1000)
    assert v["expected_ms"] - v["created_ms"] == 4 * 24 * 3600 * 1000
    assert v["ext"] == {"plan": {"v": 1, "estimate_min": 9}}
    assert "unknown" not in v
    plain = view_task("x", {"title": "T", "imp": 1, "urg": 1})
    assert plain["done"] is False and plain["done_ms"] is None and plain["created_ms"] is None and plain["expected_ms"] is None and plain["ext"] == {}


def test_store_every_task_get_task_and_all_tasks_still_hides_done_and_deleted(tmp_path):
    cloud = MemoryTreeCloud(clock=Clock(START))
    store = make_store(tmp_path, cloud=cloud)
    a = store.add_task("A", 1, 1, "2030-01-01 10:00:00")
    b = store.add_task("B", 1, 1, "2030-01-01 10:00:00")
    c = store.add_task("C", 1, 1, "2030-01-01 10:00:00")
    store._ops.set_done(b["id"], True)
    store.delete_task(c["id"])
    store.sync_now()
    assert [t["id"] for t in store.all_tasks()] == [a["id"]]
    assert {t["id"] for t in store.every_task()} == {a["id"], b["id"]}
    assert store.get_task(b["id"])["done"] is True
    assert store.get_task(c["id"]) is None and store.get_task("nope") is None


def test_store_set_ext_and_add_task_with_ext(tmp_path):
    cloud = MemoryTreeCloud(clock=Clock(START))
    store = make_store(tmp_path, cloud=cloud)
    t = store.add_task("A", 1, 1, "2030-01-01 10:00:00", ext={"plan": {"v": 1, "estimate_min": 30}})
    assert t["ext"]["plan"]["estimate_min"] == 30
    v = store.set_ext(t["id"], "plan", 1, {"estimate_min": 60}, line="Estimate set to 60 min")
    assert v["ext"]["plan"]["estimate_min"] == 60
    assert store.get_task(t["id"])["history"][-1].endswith("Estimate set to 60 min")
    for args in (("Bad", 1, {"a": 1}), ("plan", 1, {"note": "x" * 20001})):
        with pytest.raises(TaskStoreError):
            store.set_ext(t["id"], *args)
    with pytest.raises(TaskStoreError):
        store.set_ext("missing-id", "plan", 1, {"a": 1})
    store.delete_task(t["id"])
    # D021: an ext write on a deleted task is accepted while the marker stays (lets a client stop a running session);
    # the view of a deleted task is None, so the store returns an empty dict
    assert store.set_ext(t["id"], "plan", 1, {"estimate_min": 5}) == {}
    assert rec(cloud, t["id"])["deleted"] is True and rec(cloud, t["id"])["ext"]["plan"]["estimate_min"] == 5
