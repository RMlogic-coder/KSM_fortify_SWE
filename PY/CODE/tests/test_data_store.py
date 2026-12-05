"""Phase 6B-2: TaskStore is a cache of Firebase (`ksm/tasks`, layout v2) fed by a live listener; every change is an operation
sent through `cloud_tasks.TaskOps`. All tests run on the in-memory Firebase tree: no network, no real keys, no owner data."""
import json
import threading
from datetime import datetime

import pytest

from app import cloud_sync as cs
from app.cloud_tasks import TaskOps
from app.data_store import MIGRATION_TEXT, TaskStore, TaskStoreError, apply_op, local_text_from_utc, view_task, _tree_to_snap
from tests.taskhelpers import make_store

FUTURE = "2030-01-01 10:00:00"


def other_device(cloud, tmp_path, name="other"):
    """A second client: its own operation layer on the same Firebase."""
    return TaskOps(cloud, tmp_path / f"{name}.json")


# ---- the guard: never work on a half-converted layout ------------------------------------------------------------------------

@pytest.mark.parametrize("schema", [None, 0, 1])
def test_without_schema_2_the_store_shows_nothing_refuses_changes_and_says_migration_needed(tmp_path, schema):
    cloud = cs.MemoryTreeCloud()
    cloud.set("ksm/tasks/101", {"title": "old", "imp": 1, "urg": 1})        # whatever is there stays untouched
    s = make_store(tmp_path, cloud, schema=schema)
    before = json.dumps(cloud.tree, sort_keys=True)
    assert s.ready is False and s.all_tasks() == []
    assert s.load_warning == MIGRATION_TEXT
    assert s.status()["state"] == "migration" and s.status()["migration_needed"] is True
    for call in (lambda: s.add_task("x", 1, 1, FUTURE), lambda: s.delete_task("101"), lambda: s.migrate_task("101", 2, 1)):
        with pytest.raises(TaskStoreError) as e:
            call()
        assert "migration" in str(e.value).lower()
    assert json.dumps(cloud.tree, sort_keys=True) == before                 # nothing written
    assert not [c for c in cloud.calls if c[0] == "listen"]                 # no listener opened


def test_the_store_wakes_up_when_the_layout_becomes_v2(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud, schema=1)
    assert not s.ready
    cloud.set("ksm/meta/schema", 2)
    s._watch_tick()                                  # the watchdog looks again (here called by hand)
    assert s.ready and s.status()["state"] == "synced"
    s.add_task("now it works", 2, 2, FUTURE)
    assert [t["title"] for t in s.all_tasks()] == ["now it works"]


# ---- add / read ---------------------------------------------------------------------------------------------------------------

def test_add_task_writes_the_v2_shape_and_the_screen_gets_the_old_shape(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("Submit report", 3, 2, FUTURE, origin="MANUAL")
    node = cloud.tree["ksm"]["tasks"][t["id"]]
    assert set(node) == {"title", "imp", "urg", "created_at", "expected_at", "updated_at", "history"}
    assert node["created_at"].endswith("Z") and node["expected_at"].endswith("Z")
    assert len(node["history"]) == 1 and list(node["history"].values())[0]["line"] == "[MANUAL] Created."
    assert isinstance(t["id"], str) and not t["id"].isdigit()
    assert (t["imp"], t["urg"], t["title"]) == (3, 2, "Submit report")
    assert t["expected_at"] == FUTURE                                       # UTC in Firebase, the same local text on screen
    datetime.strptime(t["created_at"], "%Y-%m-%d %H:%M:%S")
    assert t["history"][0].endswith("] [MANUAL] Created.") and t["history"][0].startswith("[20")
    assert s.all_tasks() == [t]
    assert json.loads(s.as_json())[0]["title"] == "Submit report"


def test_add_task_bad_input_raises_the_old_errors_and_writes_nothing(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    with pytest.raises(ValueError):
        s.add_task("x", 1, 1, "not a date")
    with pytest.raises(TaskStoreError):
        s.add_task("   ", 1, 1, FUTURE)
    with pytest.raises(TaskStoreError):
        s.add_task("x", 4, 1, FUTURE)
    assert "tasks" not in cloud.tree.get("ksm", {})


def test_a_task_from_another_device_arrives_through_the_listener(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    seen = []
    s.subscribe(lambda: seen.append(1))
    other = other_device(cloud, tmp_path)
    r = other.add_task("From the phone", 2, 3, "2030-02-02T10:00:00Z")
    assert r.ok and [t["title"] for t in s.all_tasks()] == ["From the phone"] and seen
    other.set_done(r.task_id)
    assert s.all_tasks() == []                                              # a done task is kept in Firebase but not drawn
    other.set_done(r.task_id, False)
    assert len(s.all_tasks()) == 1


def test_history_is_a_list_of_lines_sorted_by_time(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("h", 1, 1, FUTURE)
    other = TaskOps(cloud, tmp_path / "o.json", clock=lambda: 1_900_000_000_000)
    other.append_history(t["id"], "late note")
    other2 = TaskOps(cloud, tmp_path / "o2.json", clock=lambda: 1_000_000_000_000)
    other2.append_history(t["id"], "early note")
    lines = s.all_tasks()[0]["history"]
    assert [l.split("] ", 1)[1] for l in lines] == ["early note", "[MANUAL] Created.", "late note"] or \
           [l.split("] ", 1)[1] for l in lines][-1] == "late note"
    assert lines[0].endswith("early note") and lines[-1].endswith("late note")


def test_unreadable_records_and_lists_are_handled(tmp_path):
    assert _tree_to_snap(None) == {} and _tree_to_snap("x") == {}
    assert set(_tree_to_snap([None, {"title": "a", "imp": 1, "urg": 1}, {"nope": 1}])) == {"1"}
    assert set(_tree_to_snap({"a": {"title": "a", "imp": 1, "urg": 1}, "b": {"title": "no levels"}})) == {"a"}
    assert view_task("z", {"title": "t", "imp": "x", "urg": 1}) is None
    assert local_text_from_utc("garbage") == "" and local_text_from_utc(None) == ""


# ---- S5: a stale copy never brings a deleted task back ---------------------------------------------------------------------

def _stale_cache(path, schema, tasks):
    path.write_text(json.dumps({"version": 1, "schema": schema, "tasks": tasks}), encoding="utf-8")


def test_S5_a_task_missing_from_firebase_disappears_and_is_never_uploaded(tmp_path):
    ghost = {"title": "Ghost", "imp": 2, "urg": 2, "created_at": "2026-10-01T00:00:00Z",
             "history": {"h1": {"at_ms": 1, "line": "Created."}}}
    _stale_cache(tmp_path / "t_cache.json", 2, {"ghost": ghost})
    cloud = cs.MemoryTreeCloud()
    cloud.set("ksm/meta/schema", 2)
    cloud.set("ksm/tasks/real", {"title": "Real", "imp": 1, "urg": 1, "created_at": "2026-10-02T00:00:00Z",
                                 "updated_at": 5, "history": {"h1": {"at_ms": 1, "line": "Created."}}})
    s = make_store(tmp_path, cloud, schema=None, start=False)
    assert [t["title"] for t in s.all_tasks()] == ["Ghost"]                 # before the first snapshot the saved copy is shown
    s.start()
    assert [t["title"] for t in s.all_tasks()] == ["Real"]
    assert "ghost" not in cloud.tree["ksm"]["tasks"]
    assert not [c for c in cloud.calls if c[0] in ("set", "update", "transaction") and "ghost" in c[1]]


def test_S5_a_deleted_task_stays_deleted_even_with_an_old_copy_and_an_old_queue(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("Doomed", 2, 2, FUTURE)
    old_copy = (tmp_path / "t_cache.json").read_text(encoding="utf-8")
    other = other_device(cloud, tmp_path)
    assert other.delete_task(t["id"]).ok
    assert s.all_tasks() == []
    s.stop()
    (tmp_path / "t_cache.json").write_text(old_copy, encoding="utf-8")      # the machine comes back with an OLD saved copy
    again = make_store(tmp_path, cloud, schema=None, start=False)
    assert [x["title"] for x in again.all_tasks()] == ["Doomed"]            # only until the first snapshot
    again.start()
    assert again.all_tasks() == []
    assert cloud.tree["ksm"]["tasks"][t["id"]]["deleted"] is True           # the marker is untouched, nothing came back
    r = again._ops.move_task(t["id"], 3, 3)                                  # and a late move cannot revive it
    assert r.state == "deleted" and cloud.tree["ksm"]["tasks"][t["id"]]["imp"] == 2


# ---- offline: the queue ---------------------------------------------------------------------------------------------------------

def test_offline_add_is_shown_at_once_queued_and_sent_exactly_once_after_reconnect(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    cloud.online = False
    t = s.add_task("Written offline", 2, 1, FUTURE)                         # must not raise
    assert [x["title"] for x in s.all_tasks()] == ["Written offline"]
    assert s.status()["pending"] == 1 and s.status()["state"] == "offline"
    assert (tmp_path / "t_queue.json").exists()
    cloud.online = True
    s._connect()                                                            # reconnect: flush
    cloud.online = True
    assert s.status()["pending"] == 0
    nodes = cloud.tree["ksm"]["tasks"]
    assert list(nodes) == [t["id"]] and nodes[t["id"]]["title"] == "Written offline"
    s._connect()
    assert len(cloud.tree["ksm"]["tasks"]) == 1                             # a second flush adds nothing


def test_queue_survives_a_restart_and_is_flushed_on_start(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    cloud.online = False
    t = s.add_task("Before the crash", 1, 1, FUTURE)
    s.stop()
    cloud.online = True
    again = make_store(tmp_path, cloud)                                     # same files, new process
    assert again.status()["pending"] == 0
    assert cloud.tree["ksm"]["tasks"][t["id"]]["title"] == "Before the crash"


def test_cloud_down_never_raises_into_the_ui(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("A", 1, 1, FUTURE)
    cloud.online = False
    assert s.add_task("B", 1, 1, FUTURE)["title"] == "B"
    assert s.migrate_task(t["id"], 2, 1) is not None
    s.delete_task(t["id"])
    s.sync_now()
    assert isinstance(s.status(), dict) and s.status()["state"] == "offline" and s.status()["last_error"]
    assert [x["title"] for x in s.all_tasks()] == ["B"]                     # the waiting delete is shown too


def test_start_without_network_uses_the_saved_copy_when_it_is_layout_v2(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    s.add_task("Remembered", 1, 1, FUTURE)
    s.stop()
    cloud.online = False
    again = make_store(tmp_path, cloud, schema=None, start=False)
    cloud.online = False
    again.start()
    assert again.ready and [t["title"] for t in again.all_tasks()] == ["Remembered"]
    assert again.add_task("Offline add", 1, 1, FUTURE)["title"] == "Offline add"
    assert again.status()["state"] == "offline"


def test_start_without_network_and_without_a_saved_copy_waits_and_refuses_changes_politely(tmp_path):
    cloud = cs.MemoryTreeCloud()
    cloud.online = False
    s = make_store(tmp_path, cloud, schema=None, start=False)
    cloud.online = False
    s.start()
    assert not s.ready and s.all_tasks() == [] and "Waiting" in s.load_warning
    with pytest.raises(TaskStoreError):
        s.add_task("x", 1, 1, FUTURE)
    assert s.status()["state"] == "offline"


# ---- delete / move ----------------------------------------------------------------------------------------------------------------

def test_delete_marks_the_task_and_never_removes_the_node(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("Gone soon", 1, 1, FUTURE)
    s.delete_task(t["id"])
    assert s.all_tasks() == []
    node = cloud.tree["ksm"]["tasks"][t["id"]]
    assert node["deleted"] is True and node["title"] == "Gone soon"
    s.delete_task(t["id"])                                                  # twice: fine
    s.delete_task("never-existed")                                          # unknown: not an error


def test_migrate_rules_are_kept_and_the_history_line_is_written(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("a", 2, 2, FUTURE)
    assert s.migrate_task(t["id"], 1, 2) is None                            # not down in importance
    assert s.migrate_task(t["id"], 2, 1) is None                            # not down in urgency
    b = s.add_task("b", 1, 1, FUTURE)
    assert s.migrate_task(b["id"], 3, 1) is None                            # not two importance steps
    moved = s.migrate_task(b["id"], 2, 3)
    assert (moved["imp"], moved["urg"]) == (2, 3)
    assert moved["history"][-1].endswith("[MANUAL] Migrated: 1,1 -> 2,3")
    assert s.migrate_task("missing-id", 3, 3) is None
    stored = cloud.tree["ksm"]["tasks"][b["id"]]
    assert (stored["imp"], stored["urg"]) == (2, 3)


def test_S4_two_devices_moving_at_once_never_lower_anything(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("race", 1, 1, FUTURE)
    s._handle.close()                                                       # this PC's view is now stale (it still shows 1,1)
    other = other_device(cloud, tmp_path)
    assert other.move_task(t["id"], 1, 3).ok                                # the phone raised urgency meanwhile
    assert s.migrate_task(t["id"], 2, 1) is not None                        # this PC asks for (2,1) from its stale view
    stored = cloud.tree["ksm"]["tasks"][t["id"]]
    assert (stored["imp"], stored["urg"]) == (2, 3)                         # both wins: nothing was lowered
    assert len(stored["history"]) == 3


def test_a_move_of_a_task_the_other_device_just_deleted_returns_none(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    t = s.add_task("x", 1, 1, FUTURE)
    s._handle.close()                                                       # stale view: it still shows the task
    other_device(cloud, tmp_path).delete_task(t["id"])
    assert [x["id"] for x in s.all_tasks()] == [t["id"]]
    assert s.migrate_task(t["id"], 2, 1) is None                            # the transaction refuses a deleted task
    assert cloud.tree["ksm"]["tasks"][t["id"]]["imp"] == 1


# ---- cache file, listener, watchdog --------------------------------------------------------------------------------------------

def test_the_cache_is_written_after_every_snapshot_and_a_damaged_one_is_kept_aside(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    s.add_task("cached", 1, 1, FUTURE)
    data = json.loads((tmp_path / "t_cache.json").read_text(encoding="utf-8"))
    assert data["schema"] == 2 and len(data["tasks"]) == 1
    s.stop()
    (tmp_path / "t_cache.json").write_text("{ broken", encoding="utf-8")
    again = make_store(tmp_path, cloud, schema=None, start=False)
    assert again.all_tasks() == [] and list(tmp_path.glob("t_cache.json.corrupt-*"))
    again.start()
    assert [t["title"] for t in again.all_tasks()] == ["cached"]            # Firebase is the truth: all is back


def test_a_dead_listener_is_replaced_and_waiting_changes_are_sent(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    s._handle._alive = lambda: False                                        # what the SDK does silently after a failed reconnect
    cloud.online = False
    s._ops.add_task("while dead", 1, 1, "2030-01-01T10:00:00Z")
    cloud.online = True
    s._watch_tick()
    assert [c for c in cloud.calls if c[0] == "listen"].__len__() == 2
    assert s.status()["state"] == "synced" and len(cloud.tree["ksm"]["tasks"]) == 1


def test_the_old_engine_never_lowers_the_schema(tmp_path):
    cloud = cs.MemoryTreeCloud()
    cloud.set("ksm/meta", {"schema": 2, "migrated_by": "d-00000001"})
    eng = cs.SyncEngine(cloud, state_path=tmp_path / "state.json")
    eng.queue_record("ksm/chats/20261101T083000Z-d-4f9a1c2b/m000000", {"role": "user", "text": "hi", "time": "t"})
    eng.flush()
    assert cloud.tree["ksm"]["meta"]["schema"] == 2 and cloud.tree["ksm"]["meta"]["last_upload_ms"] > 0


def test_listener_events_from_many_threads_leave_a_consistent_cache(tmp_path):
    cloud = cs.MemoryTreeCloud()
    s = make_store(tmp_path, cloud)
    errors = []

    def work(n):
        try:
            ops = other_device(cloud, tmp_path, f"d{n}")
            for i in range(5):
                ops.add_task(f"t{n}-{i}", 1, 1, "2030-01-01T10:00:00Z")
        except Exception as e:  # noqa: BLE001
            errors.append(e)
    threads = [threading.Thread(target=work, args=(n,)) for n in range(4)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    assert not errors and len(s.all_tasks()) == 20 == len(cloud.tree["ksm"]["tasks"])


def test_apply_op_mirrors_the_rules_of_the_operation_layer():
    snap = {}
    apply_op(snap, {"op": "add", "id": "a", "task": {"title": "t", "imp": 1, "urg": 1, "created_at": "2026-01-01T00:00:00Z"},
                    "at_ms": 5, "key": "h5-aaaa", "line": "Created."})
    apply_op(snap, {"op": "add", "id": "a", "task": {"title": "other", "imp": 3, "urg": 3}, "at_ms": 6, "key": "k"})
    assert snap["a"]["title"] == "t"                                        # a second add never replaces
    apply_op(snap, {"op": "move", "id": "a", "imp": 2, "urg": 1, "at_ms": 7, "key": "h7-aaaa", "line": "m"})
    apply_op(snap, {"op": "move", "id": "a", "imp": 1, "urg": 1, "at_ms": 8, "key": "h8-aaaa", "line": "down"})
    assert (snap["a"]["imp"], snap["a"]["urg"]) == (2, 1) and "h8-aaaa" not in snap["a"]["history"]
    apply_op(snap, {"op": "delete", "id": "a", "at_ms": 9})
    apply_op(snap, {"op": "move", "id": "a", "imp": 3, "urg": 3, "at_ms": 10, "key": "h10-aaaa"})
    assert snap["a"]["deleted"] is True and snap["a"]["imp"] == 2
    apply_op(snap, {"op": "history", "id": "missing", "line": "x", "key": "k", "at_ms": 1})   # missing task: nothing happens
    assert "missing" not in snap


def test_the_webapi_shows_refusals_instead_of_raising(tmp_path):
    from types import SimpleNamespace
    from app.gui.web_api import WebAPI
    fake = SimpleNamespace(available=False)
    api = WebAPI(make_store(tmp_path, schema=1), fake, fake, fake)
    assert api.add_task("x", 1, 1, "2030-01-01", "10:00:00")["ok"] is False
    assert "migration" in api.add_task("x", 1, 1, "2030-01-01", "10:00:00")["error"].lower()
    assert api.delete_task("101")["ok"] is False
    assert api.migrate_task("101", 2, 1)["ok"] is False
    snap = json.loads(api.get_snapshot())
    assert snap["tasks"] == [] and "migration" in snap["data_warning"].lower()


def test_the_webapi_roundtrip_with_text_ids(tmp_path):
    from types import SimpleNamespace
    from app.gui.web_api import WebAPI
    fake = SimpleNamespace(available=False)
    api = WebAPI(make_store(tmp_path), fake, fake, fake)
    assert api.add_task("Via API", 1, 1, "2030-01-01", "10:00:00") == {"ok": True}
    tid = json.loads(api.get_snapshot())["tasks"][0]["id"]
    assert isinstance(tid, str) and api.migrate_task(tid, 2, 1) == {"ok": True}
    assert api.migrate_task(tid, 1, 1)["ok"] is False
    assert api.delete_task(tid) == {"ok": True}
    assert json.loads(api.get_snapshot())["tasks"] == []
