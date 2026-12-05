"""Phase 6B-3: the one-time move of the tasks to the v2 layout. Everything runs on the in-memory Firebase tree and on synthetic tasks in
a temp folder: no network, no real keys, never the owner's `matrix_data_pro.json`."""
import json
import os
import time
from datetime import datetime, timezone

import pytest

from app import cloud_sync as cs
from app import migration_v2 as mg
from app.cloud_tasks import IST, TaskOps, history_key
from app.data_store import local_text_from_utc, view_task
from tests.taskhelpers import make_store

NOW = datetime(2026, 11, 2, 8, 0, 0, tzinfo=timezone.utc)


def local_tasks():
    """14 tasks shaped like the owner's file: int ids (not dense), India-time text, `[stamp] [TAG] text` history lines."""
    ids = [101, 103, 104, 105, 106, 107, 108, 109, 110, 111, 115, 116, 13, 14]
    out = []
    for n, i in enumerate(ids):
        out.append({"id": i, "title": f"Task number {i}", "imp": 1 + n % 3, "urg": 3 - n % 3,
                    "created_at": f"2026-03-{10 + n:02d} 17:32:12",
                    "expected_at": f"2026-04-{10 + n:02d} 23:59:59" if n % 4 else "",
                    "history": [f"[2026-03-{10 + n:02d} 17:32:12] [AUTO] Vetted via ANDROID_APP"]
                    + ([f"[2026-08-25 15:36:21] [MANUAL] Migrated: 2,2 -> 2,3"] if n % 2 else [])})
    return out


@pytest.fixture
def env(tmp_path):
    data = tmp_path / "data"
    data.mkdir()
    path = data / "matrix_data_pro.json"
    path.write_text(json.dumps(local_tasks(), indent=2), encoding="utf-8")
    return cs.MemoryTreeCloud(), path, tmp_path


def run(env_, **kw):
    cloud, path, _ = env_
    return mg.migrate(cloud, path, device_id="d-12345678", now=NOW, **kw)


# ---- conversion ---------------------------------------------------------------------------------------------------------------

def test_india_time_becomes_utc_exactly():
    assert mg.stamp_ms("2026-03-16 17:32:12") == int(datetime(2026, 3, 16, 12, 2, 12, tzinfo=timezone.utc).timestamp() * 1000)
    w = []
    rec = mg.convert_task({"id": 101, "title": "T", "imp": 3, "urg": 3, "created_at": "2026-03-16 17:32:12",
                           "expected_at": "2026-03-29 23:59:59", "history": ["[2026-03-16 17:32:12] [AUTO] Vetted"]}, "2026-11-02T08:00:00Z", w)
    assert rec["created_at"] == "2026-03-16T12:02:12Z" and rec["expected_at"] == "2026-03-29T18:29:59Z"
    assert rec["history"] == {"L000": {"at_ms": mg.utc_ms("2026-03-16T12:02:12Z"), "line": "[AUTO] Vetted"}}
    assert w == []


def test_a_history_line_without_a_stamp_keeps_its_text_and_takes_created_at():
    w = []
    rec = mg.convert_task({"id": "7", "title": "T", "imp": 1, "urg": 1, "created_at": "2026-03-16 17:32:12",
                           "history": ["no stamp here", "[bad stamp] text", "[2026-13-45 99:99:99] x"]}, "2026-11-02T08:00:00Z", w)
    at = mg.utc_ms("2026-03-16T12:02:12Z")
    assert rec["history"] == {"L000": {"at_ms": at, "line": "no stamp here"}, "L001": {"at_ms": at, "line": "[bad stamp] text"},
                              "L002": {"at_ms": at, "line": "[2026-13-45 99:99:99] x"}}


def test_a_task_with_odd_data_is_fixed_or_skipped_and_the_report_says_so():
    w = []
    assert mg.convert_task({"id": "bad id!", "title": "T"}, "2026-11-02T08:00:00Z", w) is None
    assert mg.convert_task({"id": 1, "title": "  "}, "2026-11-02T08:00:00Z", w) is None
    rec = mg.convert_task({"id": 2, "title": "x" * 600, "imp": 4, "urg": "z", "created_at": "garbage", "expected_at": "garbage"},
                          "2026-11-02T08:00:00Z", w)
    assert (rec["imp"], rec["urg"]) == (3, 1) and len(rec["title"]) == 500 and "expected_at" not in rec
    assert rec["created_at"] == "2026-11-02T08:00:00Z"
    assert len(w) >= 6


# ---- the migration (choice A) -------------------------------------------------------------------------------------------------------

def test_A_migrates_all_14_tasks_every_history_line_and_sets_schema_2_last(env):
    cloud, path, tmp = env
    rep = run(env)
    assert rep.status == "migrated" and len(rep.written) == 14 and rep.warnings == []
    tasks = cloud.tree["ksm"]["tasks"]
    assert sorted(tasks, key=lambda t: (len(t), t)) == sorted(map(str, [t["id"] for t in local_tasks()]), key=lambda t: (len(t), t))
    for old in local_tasks():
        new = tasks[str(old["id"])]
        assert new["title"] == old["title"] and (new["imp"], new["urg"]) == (old["imp"], old["urg"])
        assert new["created_at"].endswith("Z") and isinstance(new["updated_at"], int)
        assert ("expected_at" in new) == bool(old["expected_at"])
        assert sorted(new["history"]) == [f"L{i:03d}" for i in range(len(old["history"]))]
        assert "id" not in new and "deleted" not in new
    assert sum(len(t["history"]) for t in tasks.values()) == sum(len(t["history"]) for t in local_tasks()) == rep.history_lines
    meta = cloud.tree["ksm"]["meta"]
    assert meta["schema"] == 2 and meta["migrated_at"] == "2026-11-02T08:00:00Z" and meta["migrated_by"] == "d-12345678"
    # the schema is the LAST write: every task set comes before the meta update
    names = [(c[0], c[1]) for c in cloud.calls if c[0] in ("set", "update")]
    assert names[-1] == ("update", "ksm/meta") and all(n[1].startswith("ksm/tasks/") for n in names[:-1])


def test_A_makes_a_backup_first_and_it_equals_the_original(env):
    cloud, path, tmp = env
    original = path.read_bytes()
    rep = run(env)
    backups = list((path.parent / "backups").glob("matrix_data_pro.pre-6B3-*.json"))
    assert len(backups) == 1 and str(backups[0]) == rep.backup and backups[0].read_bytes() == original
    assert path.read_bytes() == original                                    # the source file is never changed


def test_no_online_write_happens_when_the_backup_cannot_be_made(env, monkeypatch):
    cloud, path, tmp = env
    monkeypatch.setattr(mg, "backup_local", lambda *a, **k: (_ for _ in ()).throw(OSError("disk full")))
    rep = run(env)
    assert rep.status == "failed" and "NOT changed" in rep.message
    assert cloud.tree == {} and not [c for c in cloud.calls if c[0] in ("set", "update", "delete")]


def test_the_migrated_data_reads_back_the_same_on_screen(env):
    """Every time shown on screen is the same instant as before: the old text read as India time, shown in this computer's zone."""
    cloud, path, tmp = env
    run(env)
    for old in local_tasks():
        view = view_task(str(old["id"]), cloud.tree["ksm"]["tasks"][str(old["id"])])
        same = lambda text: datetime.strptime(text, "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST).astimezone().strftime("%Y-%m-%d %H:%M:%S")  # noqa: E731
        assert view["created_at"] == same(old["created_at"])
        assert view["expected_at"] == (same(old["expected_at"]) if old["expected_at"] else "")
        assert [h.split("] ", 1)[1] for h in view["history"]] == [h.split("] ", 1)[1] for h in old["history"]]
        assert [h.split("] ", 1)[0][1:] for h in view["history"]] == [same(h[1:20]) for h in old["history"]]


@pytest.mark.skipif(not hasattr(time, "tzset"), reason="needs time.tzset (not on Windows)")
def test_on_an_india_time_computer_the_screen_shows_the_old_text_exactly(env, monkeypatch):
    cloud, path, tmp = env
    run(env)
    old_tz = os.environ.get("TZ")
    monkeypatch.setenv("TZ", "Asia/Kolkata")
    time.tzset()
    try:
        for old in local_tasks():
            rec = cloud.tree["ksm"]["tasks"][str(old["id"])]
            assert local_text_from_utc(rec["created_at"]) == old["created_at"]
            if old["expected_at"]:
                assert local_text_from_utc(rec["expected_at"]) == old["expected_at"]
            view = view_task(str(old["id"]), rec)
            assert view["history"] == old["history"]
    finally:
        if old_tz is None:
            monkeypatch.delenv("TZ")
        time.tzset()


def test_a_second_run_changes_nothing_and_never_backs_up_again(env):
    cloud, path, tmp = env
    run(env)
    before = json.dumps(cloud.tree, sort_keys=True)
    cloud.calls.clear()
    rep = run(env)
    assert rep.status == "already" and json.dumps(cloud.tree, sort_keys=True) == before
    assert [c for c in cloud.calls if c[0] != "get"] == []
    assert len(list((path.parent / "backups").glob("*.json"))) == 1


def test_a_run_that_stopped_halfway_is_finished_by_the_next_run_without_undoing_anything(env):
    cloud, path, tmp = env
    real_set, n = cloud.set, {"n": 0}

    def dying(p, v):
        n["n"] += 1
        if n["n"] == 6:
            raise cs.CloudError("Wi-Fi dropped")
        real_set(p, v)

    cloud.set = dying
    rep = run(env)
    assert rep.status == "failed" and "NOT changed" in rep.message
    assert len(cloud.tree["ksm"]["tasks"]) == 5 and "meta" not in cloud.tree["ksm"]       # schema was never written
    cloud.set = real_set
    # a client edits one already-written task meanwhile (a push to the history)
    done = sorted(cloud.tree["ksm"]["tasks"])[0]
    ops = TaskOps(cloud, tmp / "ops.json")
    assert ops.append_history(done, "Edited after the first run", key="h0000000000001-zzzz").ok
    edited = json.dumps(cloud.tree["ksm"]["tasks"][done], sort_keys=True)
    rep2 = run(env)
    assert rep2.status == "migrated" and done in rep2.kept and len(rep2.kept) == 5 and len(rep2.written) == 9
    assert len(cloud.tree["ksm"]["tasks"]) == 14 and cloud.tree["ksm"]["meta"]["schema"] == 2
    assert json.dumps(cloud.tree["ksm"]["tasks"][done], sort_keys=True) == edited          # not overwritten


def test_a_cloud_that_cannot_be_read_changes_nothing(env):
    cloud, path, tmp = env
    cloud.online = False
    rep = run(env)
    assert rep.status == "failed"
    assert not list((path.parent / "backups").glob("*")) if (path.parent / "backups").exists() else True


def test_the_schema_is_never_lowered_or_touched_when_it_is_already_2_or_more(env):
    cloud, path, tmp = env
    cloud.set("ksm/meta/schema", 3)
    rep = run(env)
    assert rep.status == "already" and cloud.tree["ksm"]["meta"]["schema"] == 3 and "tasks" not in cloud.tree["ksm"]


def test_a_missing_local_file_stops_before_any_write(env):
    cloud, path, tmp = env
    path.unlink()
    rep = run(env)
    assert rep.status == "failed" and "--fresh" in rep.message and cloud.tree == {}


def test_a_broken_local_file_stops_before_any_write(env):
    cloud, path, tmp = env
    path.write_text("{ not json", encoding="utf-8")
    rep = run(env)
    assert rep.status == "failed" and "NOT changed" in rep.message and "tasks" not in cloud.tree.get("ksm", {})
    assert "meta" not in cloud.tree.get("ksm", {})


def test_dry_run_changes_nothing_and_makes_no_backup(env):
    cloud, path, tmp = env
    rep = run(env, dry_run=True)
    assert rep.status == "dry_run" and len(rep.written) == 14 and "Would write 14" in rep.message
    assert cloud.tree == {} and not (path.parent / "backups").exists()
    assert [c for c in cloud.calls if c[0] != "get"] == []


# ---- old Phase 4 cloud records --------------------------------------------------------------------------------------------------------

def old_record(i, **kw):
    rec = {"id": i, "title": f"Cloud task {i}", "imp": 2, "urg": 2, "created_at": "2026-10-27 10:00:00",
           "expected_at": "2026-11-01 10:00:00", "history": ["[2026-10-27 10:00:00] [MANUAL] Created."],
           "updated_at_ms": 1790000000000, "deleted": False}
    rec.update(kw)
    return rec


def test_old_phase_4_cloud_records_are_converted_too(env):
    cloud, path, tmp = env
    cloud.set("ksm/tasks/900", old_record(900))
    cloud.set("ksm/tasks/901", {"id": 901, "deleted": True, "updated_at_ms": 1790000000000})     # an old delete marker
    rep = run(env)
    assert rep.status == "migrated" and len(rep.written) == 16
    t = cloud.tree["ksm"]["tasks"]["900"]
    assert t["created_at"] == "2026-10-27T04:30:00Z" and "updated_at_ms" not in t and "id" not in t and "deleted" not in t
    assert t["history"]["L000"]["line"] == "[MANUAL] Created."
    tomb = cloud.tree["ksm"]["tasks"]["901"]
    assert tomb["deleted"] is True and tomb["title"] == mg.DELETED_TITLE and mg.is_v2_record(tomb)
    store = make_store(tmp, cloud)
    assert "900" in [x["id"] for x in store.all_tasks()] and "901" not in [x["id"] for x in store.all_tasks()]


def test_a_task_in_both_places_is_merged_without_lowering_anything(env):
    cloud, path, tmp = env
    cloud.set("ksm/tasks/101", old_record(101, imp=3, urg=1, history=["[2026-03-10 17:32:12] [AUTO] Vetted via ANDROID_APP", "[2026-10-01 09:00:00] only in the cloud"]))
    rep = run(env)
    t = cloud.tree["ksm"]["tasks"]["101"]
    local = next(x for x in local_tasks() if x["id"] == 101)
    assert t["title"] == "Cloud task 101"                                                 # the cloud record is the base
    assert (t["imp"], t["urg"]) == (max(3, local["imp"]), max(1, local["urg"]))
    lines = [h["line"] for h in t["history"].values()]
    assert lines.count("[AUTO] Vetted via ANDROID_APP") == 1 and "only in the cloud" in lines     # the same line is not added twice
    assert len(rep.written) == 14


def test_a_local_task_beats_an_old_delete_marker_with_the_same_id_and_the_report_says_so(env):
    cloud, path, tmp = env
    cloud.set("ksm/tasks/101", {"id": 101, "deleted": True, "updated_at_ms": 1790000000000})
    rep = run(env)
    t = cloud.tree["ksm"]["tasks"]["101"]
    assert t["title"] == "Task number 101" and "deleted" not in t
    assert any("101" in w and "delete marker" in w for w in rep.warnings)


def test_a_list_of_dense_integer_cloud_ids_is_understood():
    class ListCloud:                                    # what the real database returns for keys 1 and 2
        @staticmethod
        def get(path):
            return [None, old_record(1), old_record(2)]
    assert sorted(mg._cloud_tasks(ListCloud())) == ["1", "2"]


# ---- choice B -------------------------------------------------------------------------------------------------------------------------

def test_B_fresh_writes_schema_2_with_no_tasks_and_never_reads_or_backs_up_the_local_file(env):
    cloud, path, tmp = env
    original = path.read_bytes()
    rep = run(env, fresh=True)
    assert rep.status == "migrated" and rep.written == [] and "tasks" not in cloud.tree["ksm"]
    assert cloud.tree["ksm"]["meta"]["schema"] == 2
    assert path.read_bytes() == original and not (path.parent / "backups").exists()
    assert run(env, fresh=True).status == "already"
    store = make_store(tmp, cloud)
    assert store.ready and store.all_tasks() == []


# ---- the app picks it up --------------------------------------------------------------------------------------------------------------

def test_the_running_store_notices_schema_2_and_shows_the_14_tasks(env):
    cloud, path, tmp = env
    store = make_store(tmp, cloud, schema=None)
    assert store.ready is False and store.status()["migration_needed"] is True
    run(env)
    store._watch_tick()                                                                   # the 15-second watchdog
    assert store.ready is True and len(store.all_tasks()) == 14
    first = store.all_tasks()[0]
    assert first["history"] and first["history"][0].startswith("[")
    added = store.add_task("after migration", 1, 1, "2030-01-01 10:00:00")                # and it can write again
    assert added["id"] not in {str(t["id"]) for t in local_tasks()}


def test_command_line_dry_run_then_real_run_then_second_run(env, capsys):
    cloud, path, tmp = env
    assert mg.main(["--dry-run", "--local", str(path)], cloud=cloud) == 0
    assert "[DRY_RUN]" in capsys.readouterr().out and cloud.tree == {}
    assert mg.main(["--local", str(path)], cloud=cloud) == 0
    out = capsys.readouterr().out
    assert "[MIGRATED]" in out and "Backup of your task file" in out
    assert mg.main(["--local", str(path)], cloud=cloud) == 0 and "[ALREADY]" in capsys.readouterr().out
    assert mg.main(["--local", str(tmp / "nope.json")], cloud=cs.MemoryTreeCloud()) == 1


# ---- the two small fixes found on the owner's PC ---------------------------------------------------------------------------------------

def test_same_millisecond_history_entries_keep_their_creation_order():
    keys = [history_key(1_790_000_000_000) for _ in range(200)]
    assert keys == sorted(keys) and len(set(keys)) == 200
    assert all(len(k) == len("h1790000000000-abcd") for k in keys)


def test_created_sorts_before_migrated_even_in_the_same_millisecond(tmp_path):
    cloud = cs.MemoryTreeCloud()
    ops = TaskOps(cloud, tmp_path / "q.json", clock=lambda: 1_790_000_000_000)             # a frozen clock: every entry has the same at_ms
    tid = ops.add_task("a", 1, 1, "2030-01-01 10:00:00").task_id
    for i in range(30):                                                                    # rounds cover the random start of the counter
        ops.move_task(tid, 2, 1, line=f"[MANUAL] step {i}") if i == 0 else ops.append_history(tid, f"[MANUAL] step {i}")
    view = view_task(tid, cloud.tree["ksm"]["tasks"][tid])
    texts = [h.split("] ", 1)[1] for h in view["history"]]
    assert texts[0] == "Created." and texts[1] == "[MANUAL] step 0" and texts[2:] == [f"[MANUAL] step {i}" for i in range(1, 30)]
