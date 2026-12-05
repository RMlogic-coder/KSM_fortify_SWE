"""T011: compatibility proof (COMPATIBILITY.md CC1 to CC10, DATA_LAYOUT "Extension slots" M1 to M8, CHG-001).

Proves the four-way matrix with a FROZEN replica of the 6C-4 client (the behavior before Phase 7), against the new code:
  old writer -> new reader | new writer -> old reader | old whole-task `move` keeps `ext` | new writer on old data touches only its own paths.
Everything runs on the in-memory Firebase tree: no network, no real config folder, no real task text (fixtures/compat_v2_tasks.json).
Level reached: L2 (automated). The shared vector `ECOSYSTEM/CONTRACT/test_vectors/compat_matrix.json` covers the same rules for other platforms.
"""
import copy
import json
import subprocess
import sys
from pathlib import Path

import pytest

from app import task_ext
from app.cloud_sync import SERVER_TIME, MemoryTreeCloud, TransactionAbort
from app.cloud_tasks import TaskOps
from app.data_store import apply_op, local_text_from_ms, local_text_from_utc, view_task
from tests.taskhelpers import make_store

FIX = json.loads((Path(__file__).parent / "fixtures" / "compat_v2_tasks.json").read_text(encoding="utf-8"))
RECORDS = FIX["tasks"]
SERVER_MS = 1793700000000        # what the in-memory cloud writes for the server timestamp
TASKS = "ksm/tasks"
OLD_KEYS = {"id", "title", "imp", "urg", "created_at", "expected_at", "history"}


# ============================================================================================================
# FROZEN, DO NOT EDIT: replica of the 6C-4 client (before Phase 7). If the new code needs a different expectation,
# the new code is what is wrong (CC1/CC2), not this replica. Copied from `data_store.view_task` and the `move`
# branch of `cloud_tasks.TaskOps._apply` as they were before T003; it reads KNOWN keys only, like Android's TaskModel.
# ============================================================================================================
def _old_to_int(value):
    try:
        return int(value)
    except (ValueError, TypeError):
        return 0


def old_view_task(tid, rec):
    """FROZEN (6C-4 view_task): the screen's view of a stored task, known keys only."""
    try:
        imp, urg = int(rec["imp"]), int(rec["urg"])
        title = str(rec["title"])
    except (KeyError, ValueError, TypeError):
        return None
    hist = rec.get("history")
    entries = []
    if isinstance(hist, dict):
        for k, v in hist.items():
            if isinstance(v, dict):
                entries.append((_old_to_int(v.get("at_ms")), str(k), str(v.get("line") or "")))
    entries.sort()
    return {
        "id": str(tid), "title": title, "imp": imp, "urg": urg,
        "created_at": local_text_from_utc(rec.get("created_at")),
        "expected_at": local_text_from_utc(rec.get("expected_at")),
        "history": [f"[{local_text_from_ms(at)}] {line}" for at, _, line in entries],
    }


def old_is_done(rec):
    """FROZEN (6C-4): the old client hides a task whose `done` is true, and shows `done_at` as its completion time."""
    return rec.get("done") is True


def old_is_visible(rec):
    """FROZEN (6C-4 _views filter, without the escalation display): not deleted and not done."""
    return isinstance(rec, dict) and rec.get("deleted") is not True and not old_is_done(rec)


def old_move(cloud, tid, imp, urg, key="hold1", at_ms=1793700000001, line=""):
    """FROZEN (6C-4 `move` transaction): copies the stored record and changes only imp, urg, updated_at and history."""
    seen = {"why": ""}

    def raise_to(current):
        if not isinstance(current, dict) or "title" not in current:
            seen["why"] = "missing"
            raise TransactionAbort()
        if current.get("deleted") is True:
            seen["why"] = "deleted"
            raise TransactionAbort()
        new_imp = max(int(current.get("imp") or 1), int(imp))
        new_urg = max(int(current.get("urg") or 1), int(urg))
        if new_imp == current.get("imp") and new_urg == current.get("urg"):
            seen["why"] = "noop"
            raise TransactionAbort()
        new = json.loads(json.dumps(current))
        new["imp"], new["urg"] = new_imp, new_urg
        new["updated_at"] = SERVER_TIME
        hist = new.get("history") if isinstance(new.get("history"), dict) else {}
        hist[key] = {"at_ms": at_ms, "line": line or f"Moved to importance {new_imp}, urgency {new_urg}."}
        new["history"] = hist
        return new
    committed, value = cloud.transaction(f"{TASKS}/{tid}", raise_to)
    return committed, seen["why"], value
# ============================================================================================================
# end of the frozen replica
# ============================================================================================================


class Clock:
    def __init__(self, start=SERVER_MS):
        self.t = start

    def __call__(self):
        self.t += 1
        return self.t


def rec_of(name):
    return copy.deepcopy(RECORDS[name])


def cloud_with(*names, extra=None):
    cloud = MemoryTreeCloud(clock=lambda: SERVER_MS)
    cloud.set("ksm/meta/schema", 2)
    for n in names:
        cloud.set(f"{TASKS}/{n}", rec_of(n))
    for tid, rec in (extra or {}).items():
        cloud.set(f"{TASKS}/{tid}", rec)
    return cloud


def ops_on(cloud):
    return TaskOps(cloud, clock=Clock(SERVER_MS + 1000))


def canon(value):
    return json.dumps(value, sort_keys=True)


def leaves(value, prefix=""):
    """Flat `{path: leaf}` of a nested record."""
    out = {}
    if isinstance(value, dict):
        for k, v in value.items():
            out.update(leaves(v, f"{prefix}{k}/"))
    else:
        out[prefix.rstrip("/")] = value
    return out


def changed_paths(before, after):
    a, b = leaves(before), leaves(after)
    return {p for p in set(a) | set(b) if a.get(p, "<absent>") != b.get(p, "<absent>")}


def history_added(paths):
    """The history paths among `paths` (a new line is two leaves: at_ms and line)."""
    return {p for p in paths if p.startswith("history/")}


def history_keys(paths):
    """How many NEW history lines the changed paths hold."""
    return {p.split("/")[1] for p in paths if p.startswith("history/")}


def stored(cloud, tid):
    return cloud.get(f"{TASKS}/{tid}")


# ---- the replica itself is faithful ---------------------------------------------------------------------------

@pytest.mark.parametrize("name", sorted(RECORDS))
def test_frozen_old_view_equals_the_old_keys_of_the_new_view(name):
    """The new `view_task` only ADDED keys (CC1): its old keys are exactly what the frozen replica shows."""
    new = view_task(name, rec_of(name))
    old = old_view_task(name, rec_of(name))
    assert new is not None and old is not None
    assert {k: new[k] for k in OLD_KEYS} == old
    assert set(old) == OLD_KEYS


# ---- matrix row 1: old writer -> new reader ------------------------------------------------------------------

@pytest.mark.parametrize("name", ["old_plain", "old_done", "old_deleted"])
def test_old_record_reads_as_defaults_in_the_new_reader(name):
    rec = rec_of(name)
    view = view_task(name, rec)
    assert view["ext"] == {}
    for module, version in (("plan", 1), ("work", 1), ("review", 1), ("legacy", 1), ("future_model", 1)):
        assert task_ext.module_of(rec, module, version) is None
        assert task_ext.stored_version(rec, module) is None
    assert task_ext.review_is_current(rec) is False
    assert view["done"] is (name == "old_done")


def test_new_store_reads_old_tasks_without_crashing_or_writing(tmp_path):
    cloud = cloud_with("old_plain", "old_done", "old_deleted")
    before = canon(cloud.tree)
    store = make_store(tmp_path, cloud=cloud)
    visible = {t["id"]: t for t in store.all_tasks()}
    every = {t["id"]: t for t in store.every_task()}
    assert set(visible) == {"old_plain"}                         # done and deleted stay out of the matrix
    assert set(every) == {"old_plain", "old_done"}               # deleted stays hidden everywhere
    assert every["old_plain"]["ext"] == {} and every["old_plain"]["done"] is False
    assert every["old_done"]["done"] is True and every["old_done"]["done_ms"] == FIX["done_ms"]
    assert store.get_task("old_deleted") is None
    assert canon(cloud.tree) == before                           # nothing is written until the owner acts (M1)


# ---- matrix row 2: new writer -> old reader ------------------------------------------------------------------

def test_old_view_stays_correct_while_a_new_client_writes_every_new_thing():
    cloud = MemoryTreeCloud(clock=lambda: SERVER_MS)
    ops = ops_on(cloud)
    res = ops.add_task("Task N", 1, 1, expected_at="2026-11-03T08:00:00Z", created_at="2026-11-01T08:00:00Z",
                       ext={"plan": {"v": 1, "estimate_min": 60}})
    assert res.ok, res.message
    tid = res.task_id

    def old_view():
        return old_view_task(tid, stored(cloud, tid))

    base = old_view()
    assert base["title"] == "Task N" and base["expected_at"] == local_text_from_utc("2026-11-03T08:00:00Z")
    assert (base["imp"], base["urg"]) == (1, 1)

    skey = "s1793606400000-ab12"
    assert ops.set_ext(tid, "work", 1, {f"sessions/{skey}": {"start_ms": 1793606400000, "stop_ms": 1793610000000, "src": "timer",
                                                            "imp": 1, "urg": 1, "dev": "d-00000001"}}, line="Work session stopped (1h 00m)").ok
    assert old_view()["title"] == "Task N"
    assert any(line.endswith("Work session stopped (1h 00m)") for line in old_view()["history"])

    assert ops.set_fields(tid, title="Task N renamed", expected_at="2026-11-04T08:00:00Z", line="Edited: title, deadline").ok
    v = old_view()
    assert v["title"] == "Task N renamed"                                           # CC2: title edit writes `title`
    assert v["expected_at"] == local_text_from_utc("2026-11-04T08:00:00Z")          # CC2: deadline edit writes `expected_at`
    assert (v["imp"], v["urg"]) == (1, 1)                                           # editing never touches the cell

    math = rec_of("new_running_done")["ext"]["review"]["math"]
    done_ms = FIX["done_ms"]
    math["done_ms"], math["at_ms"] = done_ms, done_ms
    fields = task_ext.ext_paths("review", 1, {"math": math})
    assert ops.set_done(tid, True, fields=fields, at_ms=done_ms).ok
    rec = stored(cloud, tid)
    assert old_is_done(rec) is True and rec["done_at"] == done_ms                   # CC2: Done writes `done` and `done_at`
    assert old_is_visible(rec) is False                                             # the old client hides it, like any done task
    assert any(line.endswith("Marked done.") for line in old_view()["history"])
    # the old view is exactly what it would be with no `ext` at all: `ext` is ignored
    bare = {k: v for k, v in rec.items() if k != "ext"}
    assert old_view_task(tid, bare) == old_view()
    assert set(old_view()) == OLD_KEYS

    assert ops.set_done(tid, False).ok                                              # reopen: the old client shows it again
    rec = stored(cloud, tid)
    assert old_is_visible(rec) is True and "ext" in rec


def test_old_client_ignores_ext_of_a_record_with_every_module(tmp_path):
    for name in ("new_full", "new_running_done", "work_v2", "migrated"):
        rec = rec_of(name)
        bare = {k: v for k, v in rec.items() if k != "ext"}
        assert old_view_task(name, rec) == old_view_task(name, bare)


# ---- matrix row 3: the old whole-task `move` keeps `ext` (R7, M3, M7) ---------------------------------------------

@pytest.mark.parametrize("name,imp,urg", [("new_full", 2, 2), ("new_running_done", 3, 3), ("migrated", 2, 3)])
def test_old_move_keeps_ext_and_unknown_fields_byte_for_byte(name, imp, urg):
    extra = {"unknown_top": {"v": 9, "x": 1}}        # a field no client knows: the old transaction copies the record whole
    rec = rec_of(name)
    rec.update(extra)
    cloud = cloud_with(extra={name: rec})
    before = stored(cloud, name)
    committed, why, _ = old_move(cloud, name, imp, urg)
    assert committed, why
    after = stored(cloud, name)
    assert canon(after.get("ext")) == canon(before.get("ext"))           # every module, byte for byte
    assert canon(after["unknown_top"]) == canon(before["unknown_top"])
    changed = changed_paths(before, after)
    expect = {"updated_at"} | ({"imp"} if imp != before["imp"] else set()) | ({"urg"} if urg != before["urg"] else set())
    assert changed - history_added(changed) == expect
    assert len(history_keys(changed)) == 1
    assert (after["imp"], after["urg"]) == (imp, urg)


def test_old_move_keeps_a_running_session_and_the_new_reader_still_reads_it():
    cloud = cloud_with("new_running_done")
    old_move(cloud, "new_running_done", 3, 3)
    rec = stored(cloud, "new_running_done")
    work = task_ext.module_of(rec, "work", 1)
    running = [k for k, s in work["sessions"].items() if "stop_ms" not in s]
    assert len(running) == 1 and len(work["sessions"]) == 2
    assert task_ext.module_of(rec, "plan", 1)["estimate_min"] == 60
    assert task_ext.review_is_current(rec) is True


def test_new_move_also_keeps_ext_the_same_way():
    cloud = cloud_with("new_full")
    before = stored(cloud, "new_full")
    assert ops_on(cloud).move_task("new_full", 2, 2).ok
    after = stored(cloud, "new_full")
    assert canon(after["ext"]) == canon(before["ext"])
    changed = changed_paths(before, after)
    assert changed - history_added(changed) == {"imp", "urg", "updated_at"}


# ---- matrix row 4: a new writer on old data changes only its own paths ------------------------------------------

def _diff(cloud, tid, action):
    before = stored(cloud, tid)
    res = action()
    assert res.ok, res.message
    after = stored(cloud, tid)
    return before, after, changed_paths(before, after)


def test_new_writer_on_old_data_set_ext_plan():
    cloud = cloud_with("old_plain")
    _, after, changed = _diff(cloud, "old_plain",
                              lambda: ops_on(cloud).set_ext("old_plain", "plan", 1, {"estimate_min": 90, "note": "n"}, line="Estimate set to 90 min"))
    assert changed - history_added(changed) == {"ext/plan/v", "ext/plan/estimate_min", "ext/plan/note", "updated_at"}
    assert len(history_keys(changed)) == 1
    assert after["title"] == "Task A" and after["expected_at"] == rec_of("old_plain")["expected_at"]


def test_new_writer_on_old_data_edit_title_and_deadline():
    cloud = cloud_with("old_plain")
    _, _, changed = _diff(cloud, "old_plain",
                          lambda: ops_on(cloud).set_fields("old_plain", title="Renamed", expected_at="2026-11-05T08:00:00Z", line="Edited: title, deadline"))
    assert changed - history_added(changed) == {"title", "expected_at", "updated_at"}
    assert len(history_keys(changed)) == 1


def test_new_writer_on_old_data_done_with_review():
    cloud = cloud_with("old_plain")
    math = rec_of("new_running_done")["ext"]["review"]["math"]
    done_ms = FIX["done_ms"]
    math["done_ms"] = done_ms
    fields = task_ext.ext_paths("review", 1, {"math": math})
    _, after, changed = _diff(cloud, "old_plain", lambda: ops_on(cloud).set_done("old_plain", True, fields=fields, at_ms=done_ms))
    paths = changed - history_added(changed)
    assert {"done", "done_at", "updated_at", "ext/review/v"} <= paths
    assert all(p in {"done", "done_at", "updated_at"} or p.startswith("ext/review/") for p in paths)
    assert len(history_keys(changed)) == 1
    assert after["done"] is True and after["done_at"] == done_ms


def test_new_writer_on_old_data_reopen_touches_only_done_and_history():
    cloud = cloud_with("old_done")
    _, after, changed = _diff(cloud, "old_done", lambda: ops_on(cloud).set_done("old_done", False))
    assert changed - history_added(changed) == {"done", "updated_at"}
    assert after["done"] is False and after["done_at"] == FIX["done_ms"]       # done_at is left as the old client wrote it


def test_new_writer_never_rewrites_another_module():
    cloud = cloud_with("new_full")
    before, after, changed = _diff(cloud, "new_full",
                                   lambda: ops_on(cloud).set_ext("new_full", "work", 1, {"sessions/s1793610000000-zz99": {"start_ms": 1793610000000, "src": "manual", "imp": 1, "urg": 1, "dev": "d-00000002"}}))
    assert canon(after["ext"]["plan"]) == canon(before["ext"]["plan"])                  # R3, R5
    assert canon(after["ext"]["future_model"]) == canon(before["ext"]["future_model"])   # R1, R5, R7
    assert canon(after["ext"]["work"]["sessions"][FIX["session_key"]]) == canon(before["ext"]["work"]["sessions"][FIX["session_key"]])
    assert changed - history_added(changed) == {"ext/work/sessions/s1793610000000-zz99/start_ms",
                                                "ext/work/sessions/s1793610000000-zz99/src", "ext/work/sessions/s1793610000000-zz99/imp",
                                                "ext/work/sessions/s1793610000000-zz99/urg", "ext/work/sessions/s1793610000000-zz99/dev",
                                                "updated_at"}


# ---- cases M1 to M8 of PHASE7_DESIGN 1b -----------------------------------------------------------------------------

def test_m1_old_client_marked_done_lists_without_review_and_without_a_write(tmp_path):
    cloud = cloud_with("old_done")
    before = canon(cloud.tree)
    store = make_store(tmp_path, cloud=cloud)
    task = store.get_task("old_done")
    assert task["done"] is True and task["done_ms"] == FIX["done_ms"]
    assert task["ext"] == {}                                           # no work time, no efficiency to show
    assert task_ext.review_is_current(rec_of("old_done")) is False
    assert any("Marked done." in line for line in task["history"])
    assert canon(cloud.tree) == before


def test_m2_stale_review_is_treated_as_missing():
    rec = rec_of("review_stale")
    assert task_ext.module_of(rec, "review", 1) is not None                      # the module is stored ...
    assert rec["ext"]["review"]["math"]["done_ms"] != rec["done_at"]             # ... but describes an earlier completion
    assert task_ext.review_is_current(rec) is False                              # R8: ignored
    good = rec_of("new_running_done")
    assert good["ext"]["review"]["math"]["done_ms"] == good["done_at"]
    assert task_ext.review_is_current(good) is True
    # a done_ms that is not a plain number is also missing, never an error
    for bad in ("x", None, True, [1]):
        broken = rec_of("new_running_done")
        broken["ext"]["review"]["math"]["done_ms"] = bad
        assert task_ext.review_is_current(broken) is False


def test_m3_old_drag_keeps_ext_of_a_done_task_with_a_running_session():
    cloud = cloud_with("new_running_done")
    before = stored(cloud, "new_running_done")
    committed, why, _ = old_move(cloud, "new_running_done", 3, 3)
    assert committed, why
    assert canon(stored(cloud, "new_running_done")["ext"]) == canon(before["ext"])


def test_m4_old_delete_hides_the_task_for_new_clients_and_keeps_ext(tmp_path):
    cloud = cloud_with("new_full")
    before_ext = canon(stored(cloud, "new_full")["ext"])
    cloud.update(f"{TASKS}/new_full", {"deleted": True, "updated_at": SERVER_TIME})      # what the old client writes
    store = make_store(tmp_path, cloud=cloud)
    assert store.get_task("new_full") is None
    assert "new_full" not in {t["id"] for t in store.every_task()}
    assert canon(stored(cloud, "new_full")["ext"]) == before_ext
    # the new client can still stop a session on it: an ext write on a deleted task is accepted while the marker stays (D021)
    assert ops_on(cloud).set_ext("new_full", "work", 1, {f"sessions/{FIX['session_key']}/stop_ms": FIX["done_ms"]}).ok
    assert stored(cloud, "new_full")["deleted"] is True


def test_m5_old_client_created_task_shows_defaults(tmp_path):
    old_created = {"title": "Task M5", "imp": 1, "urg": 2, "created_at": "2026-11-02T08:00:00Z", "updated_at": SERVER_MS,
                   "history": {"h1": {"at_ms": FIX["created_ms"], "line": "Created."}}}
    cloud = cloud_with(extra={"m5": old_created})
    store = make_store(tmp_path, cloud=cloud)
    task = store.get_task("m5")
    assert task["ext"] == {} and task["done"] is False and task["expected_ms"] is None
    assert task_ext.module_of(old_created, "plan", 1) is None and task_ext.module_of(old_created, "work", 1) is None


def test_m6_higher_version_is_ignored_and_never_written():
    rec = rec_of("work_v2")
    assert task_ext.module_of(rec, "work", 1) is None                            # R2: ignored whole
    assert view_task("work_v2", rec) is not None                                 # the task itself still shows
    cloud = cloud_with("work_v2")
    before = canon(cloud.tree)
    res = ops_on(cloud).set_ext("work_v2", "work", 1, {"sessions/s1793610000000-aaaa": {"start_ms": 1793610000000, "src": "timer", "imp": 1, "urg": 1, "dev": "d-00000001"}})
    assert res.ok is False and res.state == "invalid"
    assert "update the app" in res.message.lower()                               # R9: the button text says so
    assert canon(cloud.tree) == before                                           # nothing written
    # the same completion with a review of another module is not blocked by it
    assert ops_on(cloud).set_ext("work_v2", "plan", 1, {"estimate_min": 30}).ok
    assert canon(stored(cloud, "work_v2")["ext"]["work"]) == canon(rec_of("work_v2")["ext"]["work"])


def test_m6_waiting_operation_on_a_newer_module_shows_nothing():
    snap = {"work_v2": rec_of("work_v2")}
    before = canon(snap)
    op = {"op": "set", "id": "work_v2", "at_ms": SERVER_MS, "key": "hq1", "line": "Work session started",
          "fields": task_ext.ext_paths("work", 1, {"sessions/s1793610000000-aaaa": {"start_ms": 1793610000000, "src": "timer", "imp": 1, "urg": 1, "dev": "d-00000001"}})}
    apply_op(snap, op)
    assert canon(snap) == before                                                 # the cloud would refuse it whole, so the screen shows nothing


def test_m7_unknown_module_survives_every_new_operation():
    cloud = cloud_with("new_full")
    want = canon(stored(cloud, "new_full")["ext"]["future_model"])
    ops = ops_on(cloud)
    assert ops.set_ext("new_full", "plan", 1, {"estimate_min": 75}).ok
    assert ops.set_fields("new_full", title="Task D2", line="Edited: title").ok
    assert ops.move_task("new_full", 2, 2).ok
    math = rec_of("new_running_done")["ext"]["review"]["math"]
    math["done_ms"] = FIX["done_ms"]
    assert ops.set_done("new_full", True, fields=task_ext.ext_paths("review", 1, {"math": math}), at_ms=FIX["done_ms"]).ok
    assert canon(stored(cloud, "new_full")["ext"]["future_model"]) == want
    assert task_ext.module_of(stored(cloud, "new_full"), "future_model", 1) is None      # v3 > 1: never read, never touched


def test_m7_unknown_module_and_fields_do_not_change_what_the_new_reader_shows(tmp_path):
    rec = rec_of("new_full")
    without = copy.deepcopy(rec)
    del without["ext"]["future_model"]
    a, b = view_task("x", rec), view_task("x", without)
    assert {k: a[k] for k in a if k != "ext"} == {k: b[k] for k in b if k != "ext"}
    assert task_ext.module_of(rec, "plan", 1) == task_ext.module_of(without, "plan", 1)
    assert task_ext.module_of(rec, "work", 1) == task_ext.module_of(without, "work", 1)


def test_m8_migrated_task_is_a_normal_done_task_for_old_and_new_readers():
    rec = rec_of("migrated")
    assert old_view_task("m-old-1", rec)["title"] == "Task H" and old_is_done(rec)
    assert task_ext.module_of(rec, "legacy", 1)["done_src"] == "deleted_at"
    assert task_ext.module_of(rec, "work", 1) is None and task_ext.module_of(rec, "review", 1) is None
    assert task_ext.review_is_current(rec) is False                              # no work time, no efficiency (R4)


# ---- the shared vector runs ----------------------------------------------------------------------------------------

def test_shared_compat_vector_passes_in_the_python_runner():
    root = Path(__file__).resolve().parents[3]
    runner = root / "ECOSYSTEM" / "CONTRACT" / "test_vectors" / "run_py.py"
    vector = root / "ECOSYSTEM" / "CONTRACT" / "test_vectors" / "compat_matrix.json"
    if not runner.exists() or not vector.exists():
        pytest.skip("the master folder is not next to PY (this copy of PY was taken out of the zip)")
    done = subprocess.run([sys.executable, str(runner)], capture_output=True, text=True, timeout=120)
    assert done.returncode == 0, done.stdout[-2000:] + done.stderr[-2000:]
    lines = [ln for ln in done.stdout.splitlines() if "compat_matrix" in ln]
    cases = json.loads(vector.read_text(encoding="utf-8"))["cases"]
    assert len(lines) == len(cases) and all(ln.startswith("PASS") for ln in lines), "\n".join(lines)
