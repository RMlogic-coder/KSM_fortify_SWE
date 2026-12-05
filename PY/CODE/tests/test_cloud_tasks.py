"""6B-1: the task operation layer (app/cloud_tasks.py) against the v2 layout.

Covers the acceptance scenarios the desktop can prove alone: S2 (two clients, different changes, both kept), S3 (offline add
arrives exactly once), S4 (two clients move the same task, never a downgrade), S5 (a stale queue never brings back a deleted
task), and "cloud down never raises into the UI". One test also sends every write the layer makes through the local copy of
the Phase 6 rules (needs Node, like test_rules_v2.py); the real emulator has not been used for these writes."""
import json
import re
import shutil
import subprocess
import threading
from datetime import datetime, timezone
from pathlib import Path

import pytest

from app import cloud_sync, cloud_tasks, settings_store
from app.cloud_sync import CloudError, MemoryTreeCloud, TransactionAbort
from app.cloud_tasks import OpResult, TaskOps, history_key, push_id, utc_text

CODE = Path(__file__).resolve().parent.parent
SIM_DIR = CODE / "firebase" / "rules_tests"
START = 1793600000000
TASKS = "ksm/tasks"


class Clock:
    """A clock that moves 1 ms on every look, so every operation gets its own time."""
    def __init__(self, start=START):
        self.t = start

    def __call__(self):
        self.t += 1
        return self.t


def make(cloud=None, queue_path=None, clock=None):
    cloud = cloud if cloud is not None else MemoryTreeCloud(clock=Clock(START))
    return cloud, TaskOps(cloud, queue_path=queue_path, clock=clock or Clock(START + 1000))


def node(cloud, tid):
    return cloud.get(f"{TASKS}/{tid}")


def visible(cloud):
    """What a client would show: every task that is not deleted."""
    return {k: v for k, v in (cloud.get(TASKS) or {}).items() if not v.get("deleted")}


# ---- ids, keys, times --------------------------------------------------------------------------------------

def test_push_ids_are_valid_unique_and_sorted_by_time():
    ids = [push_id(START + i * 5) for i in range(200)]
    assert len(set(ids)) == 200
    assert all(re.fullmatch(r"[A-Za-z0-9_\-]{20}", i) for i in ids)
    assert ids == sorted(ids)                       # created later = sorts later
    assert push_id(START, lambda: 0.0) == push_id(START, lambda: 0.0)   # the random part is injectable


def test_history_keys_have_the_shape_the_rules_accept():
    k = history_key(START)
    assert re.fullmatch(r"h\d{13}-[a-z0-9]{4}", k) and k.startswith(f"h{START}-")


def test_utc_text_reads_every_kind_of_time_the_layer_may_get():
    assert utc_text("2026-11-03T18:29:59Z") == "2026-11-03T18:29:59Z"
    assert utc_text(datetime(2026, 11, 3, 18, 29, 59, tzinfo=timezone.utc)) == "2026-11-03T18:29:59Z"
    # old stored text has no zone and is India time (UTC+05:30): 23:59:59 India = 18:29:59 UTC
    assert utc_text("2026-11-03 23:59:59") == "2026-11-03T18:29:59Z"
    assert utc_text("2026-11-03T23:59:59") == "2026-11-03T18:29:59Z"
    assert utc_text("2026-13-45T10:00:00Z") is None
    assert utc_text("tomorrow") is None and utc_text(None) is None


# ---- add -----------------------------------------------------------------------------------------------------

def test_add_writes_exactly_the_v2_shape_with_utc_times_and_one_history_entry():
    cloud, ops = make()
    r = ops.add_task("Submit lab report", 2, 3, expected_at="2026-11-03 23:59:59")
    assert r.ok and r.state == "sent" and r.task_id
    t = node(cloud, r.task_id)
    assert set(t) == {"title", "imp", "urg", "created_at", "expected_at", "updated_at", "history"}
    assert (t["title"], t["imp"], t["urg"]) == ("Submit lab report", 2, 3)
    assert t["expected_at"] == "2026-11-03T18:29:59Z" and t["created_at"].endswith("Z")
    assert isinstance(t["updated_at"], int) and START < t["updated_at"] < START + 1000   # the cloud's clock, not the device's (which starts at START+1000)
    (key, entry), = t["history"].items()
    assert re.fullmatch(r"h\d{13}-[a-z0-9]{4}", key) and entry["line"] == "Created." and isinstance(entry["at_ms"], int)


def test_add_without_deadline_has_no_expected_at_and_an_old_id_can_be_kept_for_migration():
    cloud, ops = make()
    r = ops.add_task("No deadline", 1, 1, task_id="101")
    assert r.task_id == "101" and "expected_at" not in node(cloud, "101")


def test_two_adds_get_different_ids_and_never_max_plus_one():
    cloud, ops = make()
    a, b = ops.add_task("A", 1, 1), ops.add_task("B", 1, 1)
    assert a.task_id != b.task_id and len(visible(cloud)) == 2


@pytest.mark.parametrize("args", [
    ("", 1, 1), ("   ", 1, 1), (None, 1, 1), ("x" * 501, 1, 1), ("ok", 0, 1), ("ok", 1, 4), ("ok", 2.5, 1),
    ("ok", "2", 1), ("ok", True, 1),
])
def test_add_refuses_bad_input_without_raising_or_writing(args):
    cloud, ops = make()
    r = ops.add_task(*args)
    assert not r.ok and r.state == "invalid" and r.message
    assert not cloud.calls and ops.pending_count() == 0      # the cloud was not even asked
    assert cloud.get(TASKS) is None


def test_add_refuses_a_bad_deadline_a_bad_creation_time_and_a_bad_id():
    cloud, ops = make()
    assert ops.add_task("t", 1, 1, expected_at="soon").state == "invalid"
    assert ops.add_task("t", 1, 1, created_at="yesterday").state == "invalid"
    assert ops.add_task("t", 1, 1, task_id="bad id!").state == "invalid"
    assert cloud.get(TASKS) is None


# ---- S3: offline add arrives exactly once -----------------------------------------------------------------------

def test_s3_offline_add_is_queued_then_arrives_exactly_once_after_reconnecting():
    cloud, ops = make()
    cloud.online = False
    r = ops.add_task("Written on a train", 2, 2)
    assert r.ok and r.state == "queued" and ops.pending_count() == 1
    assert ops.status()["state"] == "offline" and ops.status()["last_error"]
    assert ops.flush()["sent"] == 0 and ops.pending_count() == 1       # still down: nothing lost, nothing raised
    cloud.online = True
    out = ops.flush()
    assert out == {"sent": 1, "left": 0, "error": ""} and ops.status()["state"] == "synced"
    assert len(visible(cloud)) == 1
    assert ops.flush()["sent"] == 0 and len(visible(cloud)) == 1       # a second flush sends nothing


def test_s3_a_duplicate_delivery_of_the_same_add_leaves_one_task_with_one_history_entry():
    cloud, ops = make()
    ops.add_task("Once", 1, 2)
    (tid, first), = cloud.get(TASKS).items()
    ops.cloud.transaction(f"{TASKS}/{tid}", lambda c: (_ for _ in ()).throw(TransactionAbort()))   # sanity: aborts leave data alone
    op = {"op": "add", "id": tid, "task": {"title": "Once", "imp": 1, "urg": 2, "created_at": first["created_at"]},
          "at_ms": 5, "key": "h0000000000005-aaaa", "line": "Created."}
    again = ops._apply(op)                                             # the same operation arrives a second time
    assert again.ok and again.state == "noop"
    assert node(cloud, tid) == first and len(node(cloud, tid)["history"]) == 1


def test_s3_a_move_that_was_queued_behind_an_add_goes_out_in_order():
    cloud, ops = make()
    cloud.online = False
    tid = ops.add_task("Ordered", 1, 1).task_id
    assert ops.move_task(tid, 2, 3).state == "queued"                    # goes behind the add
    assert [o["op"] for o in ops.queued_ops()] == ["add", "move"]
    cloud.online = True
    ops.flush()
    t = node(cloud, tid)
    assert (t["imp"], t["urg"]) == (2, 3) and len(t["history"]) == 2


def test_an_operation_after_a_reconnect_flushes_the_waiting_ones_first():
    cloud, ops = make()
    cloud.online = False
    ops.add_task("First", 1, 1)
    cloud.online = True
    r = ops.add_task("Second", 1, 1)                                     # the queue is not empty: it goes behind
    assert r.ok and r.state == "sent" and ops.pending_count() == 0 and len(visible(cloud)) == 2


# ---- the queue file ------------------------------------------------------------------------------------------------

def test_queued_operations_survive_a_restart_in_order(tmp_path):
    qfile = tmp_path / "ops.json"
    cloud, ops = make(queue_path=qfile)
    cloud.online = False
    tid = ops.add_task("Survives", 1, 1).task_id
    ops.move_task(tid, 1, 2)
    del ops
    cloud2 = MemoryTreeCloud(clock=Clock(START))
    ops2 = TaskOps(cloud2, queue_path=qfile, clock=Clock(START + 5000))   # "the app was restarted"; the cloud is back
    assert [o["op"] for o in ops2.queued_ops()] == ["add", "move"]
    assert ops2.flush() == {"sent": 2, "left": 0, "error": ""}
    assert node(cloud2, tid)["urg"] == 2
    assert json.loads(qfile.read_text())["ops"] == []


def test_a_damaged_queue_file_starts_empty_and_a_copy_is_kept(tmp_path):
    qfile = tmp_path / "ops.json"
    qfile.write_text("{not json", encoding="utf-8")
    cloud, ops = make(queue_path=qfile)
    assert ops.pending_count() == 0
    assert any(p.name.startswith("ops.json.corrupt-") for p in tmp_path.iterdir())
    assert ops.add_task("Still works", 1, 1).state == "sent"


def test_the_queue_has_a_limit_and_refuses_more_in_words(monkeypatch):
    monkeypatch.setattr(cloud_tasks, "MAX_QUEUE", 3)
    cloud, ops = make()
    cloud.online = False
    states = [ops.add_task(f"t{i}", 1, 1).state for i in range(5)]
    assert states == ["queued"] * 3 + ["full"] * 2 and ops.pending_count() == 3


# ---- move: only up, S4 ------------------------------------------------------------------------------------------------

def test_move_raises_both_values_and_writes_one_history_entry():
    cloud, ops = make()
    tid = ops.add_task("M", 1, 1).task_id
    r = ops.move_task(tid, 2, 3)
    t = node(cloud, tid)
    assert r.state == "sent" and (t["imp"], t["urg"]) == (2, 3) and len(t["history"]) == 2
    assert "Moved to importance 2, urgency 3." in [h["line"] for h in t["history"].values()]
    assert isinstance(t["updated_at"], int)


def test_move_never_lowers_a_value_and_a_lower_or_equal_move_writes_nothing():
    cloud, ops = make()
    tid = ops.add_task("Up only", 3, 3).task_id
    before = node(cloud, tid)
    r = ops.move_task(tid, 1, 1)
    assert r.ok and r.state == "noop" and node(cloud, tid) == before
    assert ops.move_task(tid, 3, 3).state == "noop" and node(cloud, tid) == before


def test_move_mixed_takes_the_higher_of_each_axis():
    cloud, ops = make()
    tid = ops.add_task("Mixed", 1, 3).task_id
    ops.move_task(tid, 2, 1)                                             # imp goes up, urg stays at 3
    t = node(cloud, tid)
    assert (t["imp"], t["urg"]) == (2, 3)


def test_s4_two_clients_move_the_same_task_the_higher_value_wins_whatever_the_order():
    for order in ("a_then_b", "b_then_a"):
        cloud = MemoryTreeCloud(clock=Clock(START))
        a = TaskOps(cloud, clock=Clock(START + 1000))
        b = TaskOps(cloud, clock=Clock(START + 2000))
        tid = a.add_task("Shared", 1, 1).task_id
        first, second = (a, b) if order == "a_then_b" else (b, a)
        wanted = {id(a): (2, 3), id(b): (3, 2)}
        first.move_task(tid, *wanted[id(first)])
        second.move_task(tid, *wanted[id(second)])
        t = node(cloud, tid)
        assert (t["imp"], t["urg"]) == (3, 3), order                      # never a downgrade, same result in both orders


def test_s4_many_moves_from_two_threads_end_at_the_highest_values_with_one_history_entry_each():
    cloud = MemoryTreeCloud(clock=Clock(START))
    a, b = TaskOps(cloud, clock=Clock(START + 1000)), TaskOps(cloud, clock=Clock(START + 100000))
    tid = a.add_task("Race", 1, 1).task_id
    results = []

    def run(ops, pairs):
        for p in pairs:
            results.append(ops.move_task(tid, *p).state)
    ta = threading.Thread(target=run, args=(a, [(1, 2), (2, 2), (2, 3), (1, 1)] * 10))
    tb = threading.Thread(target=run, args=(b, [(2, 1), (3, 1), (3, 2), (1, 1)] * 10))
    ta.start(); tb.start(); ta.join(); tb.join()
    t = node(cloud, tid)
    assert (t["imp"], t["urg"]) == (3, 3)
    assert len(t["history"]) == 1 + results.count("sent")                 # Created + one per move that really changed something
    assert set(results) <= {"sent", "noop"}


def test_a_transaction_that_firebase_retries_with_stale_data_still_gives_the_right_answer():
    """Firebase may call the update function more than once (first with a guess). The function must have no side effects."""
    class Retrying(MemoryTreeCloud):
        def transaction(self, path, update_fn):
            try:
                update_fn({"title": "stale", "imp": 1, "urg": 1, "updated_at": 1})     # the discarded first attempt
            except TransactionAbort:
                pass
            return super().transaction(path, update_fn)
    cloud, ops = make(Retrying(clock=Clock(START)))
    tid = ops.add_task("Retry", 1, 1).task_id
    assert ops.move_task(tid, 2, 2).state == "sent"
    assert (node(cloud, tid)["imp"], node(cloud, tid)["urg"]) == (2, 2)


# ---- S2: two clients, different changes, both kept ------------------------------------------------------------------

def test_s2_two_clients_change_different_tasks_and_both_changes_are_kept():
    cloud = MemoryTreeCloud(clock=Clock(START))
    phone, pc = TaskOps(cloud, clock=Clock(START + 1000)), TaskOps(cloud, clock=Clock(START + 2000))
    t1, t2 = phone.add_task("one", 1, 1).task_id, phone.add_task("two", 1, 1).task_id
    phone.set_fields(t1, title="one (edited on phone)")
    pc.move_task(t2, 2, 2)
    assert node(cloud, t1)["title"] == "one (edited on phone)" and node(cloud, t2)["imp"] == 2


def test_s2_two_clients_change_different_fields_of_the_same_task_and_both_are_kept():
    cloud = MemoryTreeCloud(clock=Clock(START))
    a, b = TaskOps(cloud, clock=Clock(START + 1000)), TaskOps(cloud, clock=Clock(START + 2000))
    tid = a.add_task("Same task", 1, 1, expected_at="2026-11-10T10:00:00Z").task_id
    a.set_fields(tid, title="Renamed")
    b.set_fields(tid, expected_at="2026-12-01T09:00:00Z")
    b.set_done(tid)
    t = node(cloud, tid)
    assert t["title"] == "Renamed" and t["expected_at"] == "2026-12-01T09:00:00Z" and t["done"] is True


def test_a_field_change_writes_only_the_touched_fields_in_one_update():
    cloud, ops = make()
    tid = ops.add_task("Narrow", 2, 2).task_id
    seen = []
    real = cloud.update
    cloud.update = lambda path, mapping: (seen.append((path, dict(mapping))), real(path, mapping))[1]
    ops.set_fields(tid, title="Narrow v2")
    (path, mapping), = seen
    assert path == f"{TASKS}/{tid}" and set(mapping) == {"title", "updated_at"}
    assert mapping["updated_at"] == cloud_sync.SERVER_TIME


def test_set_fields_can_clear_the_deadline_and_refuses_an_empty_change():
    cloud, ops = make()
    tid = ops.add_task("Due", 1, 1, expected_at="2026-11-10T10:00:00Z").task_id
    assert ops.set_fields(tid, expected_at=None).state == "sent" and "expected_at" not in node(cloud, tid)
    assert ops.set_fields(tid).state == "invalid"
    assert ops.set_fields(tid, title="  ").state == "invalid"
    assert ops.set_fields(tid, expected_at="whenever").state == "invalid"


def test_set_fields_with_a_note_adds_a_history_line():
    cloud, ops = make()
    tid = ops.add_task("Note", 1, 1).task_id
    ops.set_fields(tid, title="Note 2", line="Renamed.")
    assert "Renamed." in [h["line"] for h in node(cloud, tid)["history"].values()]


# ---- done, delete, history, S5 -----------------------------------------------------------------------------------------

def test_done_keeps_the_task_and_its_cell_and_can_be_reopened():
    cloud, ops = make()
    tid = ops.add_task("Finish me", 2, 3).task_id
    ops.set_done(tid)
    t = node(cloud, tid)
    assert t["done"] is True and isinstance(t["done_at"], int) and (t["imp"], t["urg"]) == (2, 3)
    assert "Marked done." in [h["line"] for h in t["history"].values()]
    ops.set_done(tid, False)
    t = node(cloud, tid)
    assert t["done"] is False and "Reopened." in [h["line"] for h in t["history"].values()]


def test_delete_is_a_marker_the_node_and_its_history_stay():
    cloud, ops = make()
    tid = ops.add_task("Bye", 1, 1).task_id
    r = ops.delete_task(tid)
    t = node(cloud, tid)
    assert r.state == "sent" and t["deleted"] is True and t["title"] == "Bye" and t["history"]
    assert visible(cloud) == {}
    assert ops.delete_task(tid).ok                                       # deleting twice is harmless


def test_history_entries_are_added_and_a_retry_with_the_same_key_writes_once():
    cloud, ops = make()
    tid = ops.add_task("Log", 1, 1).task_id
    ops.append_history(tid, "Called the lab.", key="h0000000000042-abcd")
    ops.append_history(tid, "Called the lab.", key="h0000000000042-abcd")
    lines = [h["line"] for h in node(cloud, tid)["history"].values()]
    assert lines.count("Called the lab.") == 1 and len(lines) == 2
    assert ops.append_history(tid, "").state == "invalid"
    assert ops.append_history(tid, "x" * 5000).ok                        # long lines are cut, not refused
    assert max(len(h["line"]) for h in node(cloud, tid)["history"].values()) <= cloud_tasks.LINE_MAX


def test_s5_a_stale_queue_never_brings_back_or_changes_a_deleted_task():
    cloud = MemoryTreeCloud(clock=Clock(START))
    phone, pc = TaskOps(cloud, clock=Clock(START + 1000)), TaskOps(cloud, clock=Clock(START + 2000))
    tid = phone.add_task("Doomed", 1, 1).task_id
    pc_cloud_up = cloud
    cloud.online = False
    assert pc.move_task(tid, 3, 3).state == "queued"                      # the PC was offline and moved it
    assert pc.add_task("Doomed", 1, 1, task_id=tid).state == "queued"      # and replays an old add of the same id
    cloud.online = True
    assert phone.delete_task(tid).state == "sent"                         # the phone deleted it meanwhile
    out = pc.flush()                                                      # the PC comes back
    t = node(pc_cloud_up, tid)
    assert out["left"] == 0 and t["deleted"] is True and (t["imp"], t["urg"]) == (1, 1)   # not moved, not resurrected
    assert visible(cloud) == {}


def test_operations_on_a_task_that_is_not_in_firebase_are_dropped_and_write_nothing():
    cloud, ops = make()
    for r in (ops.move_task("nope", 2, 2), ops.delete_task("nope"), ops.set_done("nope"),
              ops.append_history("nope", "x"), ops.set_fields("nope", title="x")):
        assert r.state == "missing" and not r.ok
    assert cloud.get(TASKS) is None                                        # no half-built task node appeared
    assert ops.pending_count() == 0


def test_a_queued_operation_for_a_missing_task_is_dropped_and_the_ones_behind_it_still_go():
    cloud, ops = make()
    cloud.online = False
    ops.delete_task("ghost")
    ops.add_task("Real", 1, 1)
    cloud.online = True
    assert ops.flush() == {"sent": 2, "left": 0, "error": ""} and len(visible(cloud)) == 1


# ---- the cloud misbehaving: never raises into the UI ------------------------------------------------------------------

def test_with_the_cloud_down_no_operation_raises_and_all_are_queued():
    cloud, ops = make()
    tid = ops.add_task("Before", 1, 1).task_id
    cloud.online = False
    results = [ops.add_task("a", 1, 1), ops.move_task(tid, 2, 2), ops.delete_task(tid), ops.set_done(tid),
               ops.append_history(tid, "x"), ops.set_fields(tid, title="y")]
    assert all(r.ok and r.state == "queued" for r in results)
    assert ops.pending_count() == 6 and ops.flush()["left"] == 6


def test_a_surprising_error_from_the_cloud_is_contained_and_the_operation_is_dropped_not_retried_forever():
    class Broken(MemoryTreeCloud):
        def transaction(self, path, fn):
            raise RuntimeError("bug in the cloud adapter")
    cloud, ops = make(Broken(clock=Clock(START)))
    r = ops.add_task("x", 1, 1)
    assert not r.ok and r.state == "error" and ops.pending_count() == 0 and ops.status()["rejected"] == 1


def test_a_surprising_error_in_the_queue_does_not_block_the_operations_behind_it():
    class Flaky(MemoryTreeCloud):
        boom = True

        def transaction(self, path, fn):
            if self.boom and path.endswith("/bad"):
                raise ValueError("odd")
            return super().transaction(path, fn)
    cloud, ops = make(Flaky(clock=Clock(START)))
    cloud.online = False
    ops.add_task("bad", 1, 1, task_id="bad")
    ops.add_task("good", 1, 1, task_id="good")
    cloud.online = True
    out = ops.flush()
    assert out["left"] == 0 and node(cloud, "good") and node(cloud, "bad") is None and ops.status()["rejected"] == 1


def test_a_key_pasted_into_a_title_or_a_line_never_leaves_the_machine(monkeypatch):
    monkeypatch.setattr(settings_store, "redact_text", lambda t, store=None: str(t).replace("SECRETKEY123", "***"))
    cloud, ops = make()
    tid = ops.add_task("use SECRETKEY123 now", 1, 1).task_id
    ops.append_history(tid, "key SECRETKEY123 pasted")
    ops.set_fields(tid, title="again SECRETKEY123")
    assert "SECRETKEY123" not in json.dumps(cloud.tree)
    cloud.online = False
    ops2 = TaskOps(cloud, clock=Clock(START + 9000))
    ops2.append_history(tid, "queued SECRETKEY123")
    assert "SECRETKEY123" not in json.dumps(ops2.queued_ops())


def test_the_interface_of_the_stores_gained_update_and_the_fake_firebase_adapter_passes_it_on():
    seen = {}

    class Ref:
        def __init__(self, path):
            self.path = path

        def update(self, mapping):
            seen["call"] = (self.path, mapping)

    cloud_sync.FirebaseCloudStore(ref_factory=lambda p: Ref(p)).update("ksm/tasks/x", {"title": "t"})
    assert seen["call"] == ("ksm/tasks/x", {"title": "t"})

    class Bad:
        def update(self, mapping):
            raise RuntimeError("timed out")
    with pytest.raises(CloudError):
        cloud_sync.FirebaseCloudStore(ref_factory=lambda p: Bad()).update("ksm/tasks/x", {"a": 1})
    mem = cloud_sync.MemoryCloud()
    mem.update("ksm/tasks/x", {"a": 1, "b": None})
    assert mem.data == {"ksm/tasks/x/a": 1}


# ---- every write passes the Phase 6 rules (local copy of the rules, Node) -------------------------------------------------

RULES_JS = r"""
const path = require('path');
const dir = process.argv[1];
const { RulesSim, loadRules } = require(path.join(dir, 'rules_sim.js'));
const rules = loadRules(path.join(dir, '..', 'database.rules.json'));
let s = '';
process.stdin.on('data', d => s += d).on('end', () => {
  const { tree, updates } = JSON.parse(s);
  const out = {};
  for (const mode of ['loose', 'strict']) out[mode] = new RulesSim(rules, { mode }).tryWrite(tree, updates, { uid: 'xrjnpc7fcCNxCKzqwdwXze94ds02' });
  console.log(JSON.stringify(out));
});
"""


class RulesCloud(MemoryTreeCloud):
    """A fake cloud that checks every write against database.rules.json (the local simulator) before applying it.
    A write the rules would refuse is recorded in `denied`; it is then NOT applied, like the real server."""

    def __init__(self):
        super().__init__(clock=Clock(START))
        self.denied: list = []
        self.checked = 0

    def _rules_allow(self, updates: dict) -> bool:
        self.checked += 1
        p = subprocess.run(["node", "-e", RULES_JS, str(SIM_DIR)], input=json.dumps({"tree": self.tree or None, "updates": updates}),
                           capture_output=True, text=True, timeout=60)
        assert p.returncode == 0, p.stderr
        res = json.loads(p.stdout)
        ok = res["loose"]["allowed"] and res["strict"]["allowed"]
        if not ok:
            self.denied.append((updates, res))
        return ok

    def update(self, path, mapping):
        if not self._rules_allow({f"{path}/{rel}": v for rel, v in mapping.items()}):
            raise CloudError("permission_denied")
        super().update(path, mapping)

    def transaction(self, path, update_fn):
        current = self._node(path)
        try:
            new = update_fn(json.loads(json.dumps(current)) if current is not None else None)
        except TransactionAbort:
            return False, current
        if not self._rules_allow({path: new}):
            raise CloudError("permission_denied")
        return super().transaction(path, lambda _c: new)


@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is needed for the local rules simulator")
def test_every_write_the_layer_makes_is_accepted_by_the_phase_6_rules():
    cloud = RulesCloud()
    ops = TaskOps(cloud, clock=Clock(START + 1000))
    a = ops.add_task("Submit lab report", 2, 2, expected_at="2026-11-03 23:59:59")
    b = ops.add_task("No deadline", 1, 1, task_id="101")
    assert a.state == "sent" and b.state == "sent"
    assert ops.move_task(a.task_id, 3, 3).state == "sent"
    assert ops.move_task(a.task_id, 1, 1).state == "noop"                  # nothing is written, so nothing is checked
    assert ops.set_fields(a.task_id, title="Submit final lab report", line="Renamed.").state == "sent"
    assert ops.set_fields(a.task_id, expected_at="2026-12-01T10:00:00Z").state == "sent"
    assert ops.set_fields(a.task_id, expected_at=None).state == "sent"       # clearing the deadline
    assert ops.append_history(a.task_id, "Called the lab.").state == "sent"
    assert ops.set_done(a.task_id).state == "sent"
    assert ops.set_done(a.task_id, False).state == "sent"
    assert ops.delete_task(a.task_id).state == "sent"
    assert ops.append_history(a.task_id, "note after delete").state == "sent"   # the rules still allow history on a deleted task
    assert ops.delete_task(b.task_id).state == "sent"
    assert cloud.denied == [], cloud.denied
    assert cloud.checked >= 12 and ops.status()["rejected"] == 0
    assert node(cloud, a.task_id)["deleted"] is True


@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is needed for the local rules simulator")
def test_the_rules_check_in_this_file_is_not_vacuous_it_does_refuse_bad_writes():
    cloud = RulesCloud()
    ops = TaskOps(cloud, clock=Clock(START + 1000))
    tid = ops.add_task("Checked", 2, 3).task_id
    node_path = f"{TASKS}/{tid}"
    with pytest.raises(CloudError):
        cloud.update(node_path, {"urg": 1, "updated_at": cloud_sync.SERVER_TIME})      # a lower urgency
    with pytest.raises(CloudError):
        cloud.update(node_path, {"title": "no server clock"})                           # updated_at missing
    with pytest.raises(CloudError):
        cloud.update(node_path, {"extra": 1, "updated_at": cloud_sync.SERVER_TIME})     # a field the shape does not have
    assert len(cloud.denied) == 3 and node(cloud, tid)["urg"] == 3 and node(cloud, tid)["title"] == "Checked"
