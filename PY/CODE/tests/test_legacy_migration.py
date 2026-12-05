"""T012: legacy migration tool. All data is invented (no real task text). Only MemoryTreeCloud is used, never the real Firebase."""
import copy
import json
from datetime import datetime, timedelta, timezone

import pytest

from app import legacy_migration as lm
from app.cloud_sync import CloudError, MemoryTreeCloud

from taskhelpers import make_store

UTC = timezone.utc
IST = timezone(timedelta(hours=5, minutes=30))
NOW = datetime(2026, 11, 9, 12, 0, 0, tzinfo=UTC)
NOW_MS = int(NOW.timestamp()) * 1000
MIG_TEXT = "2026-11-02T07:29:00Z"
MIG_MS = lm.parse_when(MIG_TEXT)
BATCH = "lm-20261109-1200"


def ms(text):
    return lm.parse_when(text)


def hist(created_text, extra=None):
    h = {"L000": {"at_ms": ms(created_text), "line": "Created."}}
    if extra:
        h["L001"] = {"at_ms": ms(created_text) + 1000, "line": extra}
    return h


def make_cloud():
    """Eight invented tasks: 3 real deleted (one after the migration, one before with a deadline, one before without), 2 tests, 1 stub,
    1 recent active, 1 old overdue active."""
    c = MemoryTreeCloud(clock=lambda: NOW_MS)
    t = {
        "201": {"title": "Alpha report", "imp": 3, "urg": 3, "created_at": "2026-10-20T08:00:00Z", "expected_at": "2026-10-30T18:29:59Z", "deleted": True,
                "updated_at": MIG_MS + 3 * 24 * 3600 * 1000, "history": hist("2026-10-20T08:00:00Z", "Raised urgency")},
        "202": {"title": "Beta homework", "imp": 2, "urg": 3, "created_at": "2026-03-16T12:02:12Z", "expected_at": "2026-03-29T18:29:59Z", "deleted": True,
                "updated_at": MIG_MS + 4 * 60 * 1000, "history": hist("2026-03-16T12:02:12Z")},
        "203": {"title": "Test 2", "imp": 1, "urg": 1, "created_at": "2026-10-01T08:00:00Z", "deleted": True, "updated_at": MIG_MS + 1000,
                "history": hist("2026-10-01T08:00:00Z")},
        "204": {"title": "(deleted task)", "imp": 1, "urg": 1, "created_at": "2026-10-01T08:00:00Z", "deleted": True, "updated_at": MIG_MS + 1000},
        "205": {"title": "Gamma recent", "imp": 2, "urg": 2, "created_at": "2026-11-05T08:00:00Z", "expected_at": "2026-11-20T18:29:59Z", "updated_at": NOW_MS - 5000,
                "history": {"h1793000000000-aaaa": {"at_ms": 1793000000000, "line": "Created."}}},
        "206": {"title": "Delta old", "imp": 3, "urg": 3, "created_at": "2026-03-16T12:30:00Z", "expected_at": "2026-03-31T18:29:59Z", "updated_at": MIG_MS,
                "history": hist("2026-03-16T12:30:00Z")},
        "207": {"title": "varad", "imp": 1, "urg": 1, "created_at": "2026-10-01T09:00:00Z", "deleted": True, "updated_at": MIG_MS + 2000},
        "208": {"title": "Epsilon no date", "imp": 2, "urg": 2, "created_at": "2026-03-17T09:00:00Z", "deleted": True, "updated_at": MIG_MS + 5 * 60 * 1000,
                "history": hist("2026-03-17T09:00:00Z")},
    }
    c.set("ksm/tasks", t)
    c.set("ksm/meta", {"schema": 2, "migrated_at": MIG_TEXT})
    return c


def edited_plan(c, **changes):
    """The inventory, with the owner's edits: 201 migrate as recommended, 202 migrate, 206 migrate in place with a date."""
    plan = lm.inventory(c, NOW, IST)
    rows = {r["id"]: r for r in plan["tasks"]}
    rows["206"].update(action="migrate", done_at="2026-03-30 10:00", done_src="owner")
    rows["208"].update(action="skip")
    for tid, ch in changes.items():
        rows[tid].update(ch)
    return plan


def cloud_tree(c):
    return copy.deepcopy(c.tree)


# ---------------------------------------------------------------- (1) inventory

def test_inventory_classifies_and_recommends():
    plan = lm.inventory(make_cloud(), NOW, IST)
    rows = {r["id"]: r for r in plan["tasks"]}
    assert plan["plan_version"] == 1 and len(rows) == 8
    assert {k: (r["group"], r["action"]) for k, r in rows.items()} == {
        "201": ("real-deleted", "migrate"), "202": ("real-deleted", "migrate"), "203": ("test", "skip"), "204": ("placeholder", "drop"),
        "205": ("recent-active", "leave"), "206": ("old-active", "decide"), "207": ("test", "skip"), "208": ("real-deleted", "decide")}
    assert rows["201"]["done_src"] == "deleted_at" and ms(rows["201"]["done_at"]) > MIG_MS
    assert rows["202"]["done_src"] == "due" and rows["202"]["done_at"] == "2026-03-29T18:29:59Z" and ms(rows["202"]["done_at"]) < MIG_MS
    assert rows["208"]["done_at"] is None
    assert rows["201"]["state"] == "deleted" and rows["205"]["state"] == "active"
    assert all(len(r["title_hint"]) <= lm.TITLE_HINT_MAX + 1 for r in plan["tasks"])
    assert all(r["rating"] is None and r["copy_history"] is True and r["cell"] == "last_known" for r in plan["tasks"])
    json.dumps(plan)                                    # a plain, writable plan


def test_inventory_changes_nothing_and_refuses_wrong_schema():
    c = make_cloud()
    before = cloud_tree(c)
    lm.inventory(c, NOW, IST)
    assert cloud_tree(c) == before
    c.set("ksm/meta/schema", 1)
    with pytest.raises(lm.LegacyError):
        lm.inventory(c, NOW, IST)


def test_inventory_long_title_is_shortened():
    c = make_cloud()
    c.set("ksm/tasks/201/title", "A" * 100)
    row = next(r for r in lm.inventory(c, NOW, IST)["tasks"] if r["id"] == "201")
    assert len(row["title_hint"]) <= lm.TITLE_HINT_MAX + 1 and row["title_hint"].endswith("…")


# ---------------------------------------------------------------- (2) dry run

def test_dry_run_prints_exact_writes_and_changes_nothing():
    c = make_cloud()
    plan = edited_plan(c)
    before = cloud_tree(c)
    res = lm.dry_run(c, plan, BATCH, NOW, IST)
    assert res["ok"] and res["write_count"] == 3 and res["phrase"] == "MIGRATE 3 TASKS"
    text = "\n".join(res["lines"])
    assert "ksm/tasks/m-201" in text and "ksm/tasks/m-202" in text and "ksm/tasks/206" in text and '".sv"' in text
    assert cloud_tree(c) == before and not any(k in ("set", "update", "delete", "transaction") for k, _ in c.calls[-3:])


@pytest.mark.parametrize("change, expect", [
    ({"201": {"action": "decide"}}, "still `decide`"),
    ({"201": {"done_at": "2026-10-19T08:00:00Z"}}, "before created_at"),
    ({"201": {"done_at": "2026-12-01T00:00:00Z"}}, "in the future"),
    ({"201": {"rating": 0}}, "rating"),
    ({"201": {"rating": 6}}, "rating"),
    ({"201": {"rating": True}}, "rating"),
    ({"201": {"rating": "4"}}, "rating"),
    ({"201": {"done_at": "garbage"}}, "unreadable"),
    ({"201": {"done_src": "maybe"}}, "done_src"),
    ({"201": {"note": "x" * 501}}, "note"),
    ({"201": {"cell": [4, 1]}}, "cell"),
    ({"206": {"cell": [3, 3]}}, "in place"),
    ({"201": {"action": "wibble"}}, "unknown action"),
])
def test_dry_run_refuses_bad_rows(change, expect):
    c = make_cloud()
    res = lm.dry_run(c, edited_plan(c, **change), BATCH, NOW, IST)
    assert not res["ok"]
    assert expect in "\n".join(res["lines"])


def test_dry_run_refuses_undecided_rows_from_the_raw_inventory():
    c = make_cloud()
    res = lm.dry_run(c, lm.inventory(c, NOW, IST), BATCH, NOW, IST)       # 206 and 208 are still `decide`
    assert not res["ok"] and "still `decide`" in "\n".join(res["lines"])


def test_dry_run_refuses_a_stale_plan():
    c = make_cloud()
    plan = edited_plan(c)
    c.set("ksm/tasks/206/deleted", True)                                  # state changed after the plan was made
    assert "stale plan" in "\n".join(lm.dry_run(c, plan, BATCH, NOW, IST)["lines"])
    c2 = make_cloud()
    plan2 = edited_plan(c2)
    c2.set("ksm/tasks/201/created_at", "2026-10-21T08:00:00Z")            # `created` differs
    res = lm.dry_run(c2, plan2, BATCH, NOW, IST)
    assert not res["ok"] and "`created` differs" in "\n".join(res["lines"])


def test_dry_run_refuses_a_taken_id_and_duplicate_rows_and_bad_batch():
    c = make_cloud()
    plan = edited_plan(c)
    c.set("ksm/tasks/m-201", {"title": "Something else", "imp": 1, "urg": 1, "created_at": "2026-10-20T08:00:00Z"})
    assert "already taken" in "\n".join(lm.dry_run(c, plan, BATCH, NOW, IST)["lines"])
    c = make_cloud()
    plan = edited_plan(c)
    plan["tasks"].append(copy.deepcopy(plan["tasks"][0]))
    assert "appears twice" in "\n".join(lm.dry_run(c, plan, BATCH, NOW, IST)["lines"])
    assert not lm.dry_run(c, edited_plan(c), "bad batch", NOW, IST)["ok"]


def test_dry_run_warns_when_done_is_far_before_the_deadline():
    c = make_cloud()
    c.set("ksm/tasks/201/expected_at", "2026-12-31T18:29:59Z")             # a deadline far after the chosen date
    res = lm.dry_run(c, edited_plan(c, **{"201": {"done_at": "2026-10-21T08:00:00Z"}}), BATCH, NOW, IST)
    assert res["ok"] and "30 days" in "\n".join(res["lines"])


def test_refuses_a_plan_that_is_not_a_plan():
    c = make_cloud()
    assert not lm.dry_run(c, {"tasks": []}, BATCH, NOW, IST)["ok"]
    assert not lm.dry_run(c, [], BATCH, NOW, IST)["ok"]


# ---------------------------------------------------------------- (3) apply, copy mode

def apply_ok(c, plan, tmp_path, n=None, batch=BATCH):
    n = n if n is not None else lm.dry_run(c, plan, batch, NOW, IST)["write_count"]
    return lm.apply(c, plan, batch, f"MIGRATE {n} TASKS", tmp_path, NOW, IST)


def test_apply_copy_creates_the_node_once(tmp_path):
    c = make_cloud()
    plan = edited_plan(c, **{"201": {"rating": 4, "note": "went fine"}})
    old = copy.deepcopy(c.tree["ksm"]["tasks"]["201"])
    res = apply_ok(c, plan, tmp_path)
    assert res["status"] == "applied" and res["verify"]["ok"], res
    node = c.tree["ksm"]["tasks"]["m-201"]
    assert node["title"] == "Alpha report" and node["done"] is True and node["done_at"] > MIG_MS
    assert node["done_at"] == ms(plan["tasks"][0]["done_at"])
    assert (node["imp"], node["urg"]) == (3, 3) and node["created_at"] == "2026-10-20T08:00:00Z" and node["expected_at"] == "2026-10-30T18:29:59Z"
    assert node["updated_at"] == NOW_MS and "deleted" not in node
    assert set(node["history"]) >= {"L000", "L001"} and node["history"]["L000"] == old["history"]["L000"]
    new = [k for k in node["history"] if k.startswith("h")]
    assert len(new) == 1 and len(node["history"]) == 3
    assert node["history"][new[0]]["line"].startswith("Migrated from deleted task 201 on 2026-11-09 (batch lm-20261109-1200)")
    lg = node["ext"]["legacy"]
    assert lg == {"v": 1, "from_id": "201", "batch": BATCH, "mode": "copy", "done_src": "deleted_at", "cell_src": "last_known", "migrated_ms": NOW_MS}
    assert node["ext"]["review"] == {"v": 1, "self": {"rating": 4, "note": "went fine", "at_ms": NOW_MS}}
    assert "math" not in node["ext"]["review"]
    assert json.dumps(c.tree["ksm"]["tasks"]["201"], sort_keys=True) == json.dumps(old, sort_keys=True)     # the old node is untouched


def test_apply_copy_without_rating_writes_no_self_and_keeps_note_in_legacy(tmp_path):
    c = make_cloud()
    plan = edited_plan(c, **{"202": {"note": "from memory"}})
    assert apply_ok(c, plan, tmp_path)["status"] == "applied"
    node = c.tree["ksm"]["tasks"]["m-202"]
    assert "review" not in node["ext"] and node["ext"]["legacy"]["note"] == "from memory" and node["ext"]["legacy"]["done_src"] == "due"
    assert "review" not in c.tree["ksm"]["tasks"]["m-201"]["ext"]


def test_apply_copy_twice_reports_already_and_one_node(tmp_path):
    c = make_cloud()
    plan = edited_plan(c)
    assert apply_ok(c, plan, tmp_path)["status"] == "applied"
    tasks_before = cloud_tree(c)
    again = lm.dry_run(c, plan, BATCH, NOW, IST)
    assert again["ok"] and again["write_count"] == 0 and "[ALREADY] 201" in "\n".join(again["lines"])
    res = lm.apply(c, plan, BATCH, "MIGRATE 0 TASKS", tmp_path, NOW, IST)
    assert res["status"] == "nothing" and cloud_tree(c) == tasks_before
    assert sorted(k for k in c.tree["ksm"]["tasks"] if k.startswith("m-")) == ["m-201", "m-202"]


def test_copy_history_false_writes_only_the_new_line(tmp_path):
    c = make_cloud()
    assert apply_ok(c, edited_plan(c, **{"201": {"copy_history": False}}), tmp_path)["status"] == "applied"
    h = c.tree["ksm"]["tasks"]["m-201"]["history"]
    assert len(h) == 1 and next(iter(h.values()))["line"].startswith("Migrated from deleted task 201")


def test_copy_with_an_owner_cell(tmp_path):
    c = make_cloud()
    res = apply_ok(c, edited_plan(c, **{"201": {"cell": [1, 2]}}), tmp_path)
    assert res["status"] == "applied" and res["verify"]["ok"]
    node = c.tree["ksm"]["tasks"]["m-201"]
    assert (node["imp"], node["urg"]) == (1, 2) and node["ext"]["legacy"]["cell_src"] == "owner"


def test_the_migrated_copy_shows_in_the_done_list(tmp_path):
    c = make_cloud()
    assert apply_ok(c, edited_plan(c), tmp_path)["status"] == "applied"
    store = make_store(tmp_path, cloud=c)
    done = {t["id"]: t for t in store.done_tasks()}
    assert "m-201" in done and "m-202" in done and "201" not in done
    assert done["m-201"]["done"] is True and done["m-201"]["ext"]["legacy"]["from_id"] == "201"


# ---------------------------------------------------------------- (4) apply, inplace mode

def test_apply_inplace_changes_only_the_planned_keys(tmp_path):
    c = make_cloud()
    plan = edited_plan(c, **{"206": {"rating": 3}})
    old = copy.deepcopy(c.tree["ksm"]["tasks"]["206"])
    res = apply_ok(c, plan, tmp_path)
    assert res["status"] == "applied" and res["verify"]["ok"], res
    node = c.tree["ksm"]["tasks"]["206"]
    assert node["done"] is True and node["done_at"] == lm.parse_when("2026-03-30 10:00", IST)
    assert node["done_at"] == ms("2026-03-30T04:30:00Z")            # local text converted with the fixed zone
    assert node["updated_at"] == NOW_MS
    same = [k for k in old if k not in ("history", "updated_at")]
    assert all(node[k] == old[k] for k in same) and "ext" not in old
    assert set(node) == set(old) | {"done", "done_at", "ext"}
    assert {k: v for k, v in node["history"].items() if k in old["history"]} == old["history"] and len(node["history"]) == len(old["history"]) + 1
    assert set(node["ext"]) == {"legacy", "review"} and node["ext"]["legacy"]["mode"] == "inplace"
    assert node["ext"]["review"]["self"]["rating"] == 3 and "math" not in node["ext"]["review"]
    assert "m-206" not in c.tree["ksm"]["tasks"]


def test_inplace_without_rating_has_no_review_module(tmp_path):
    c = make_cloud()
    assert apply_ok(c, edited_plan(c), tmp_path)["status"] == "applied"
    assert "review" not in c.tree["ksm"]["tasks"]["206"]["ext"]


def test_inplace_twice_is_already_and_a_done_task_is_refused(tmp_path):
    c = make_cloud()
    plan = edited_plan(c)
    apply_ok(c, plan, tmp_path)
    assert "[ALREADY] 206" in "\n".join(lm.dry_run(c, plan, BATCH, NOW, IST)["lines"])
    other = lm.dry_run(c, plan, "lm-other-batch", NOW, IST)               # a different batch must not touch an already done task
    assert not other["ok"] and "already done" in "\n".join(other["lines"])


# ---------------------------------------------------------------- (5) backup and undo

class WatchedCloud(MemoryTreeCloud):
    """Fails the test if the first write comes before the backup file exists."""
    def __init__(self, backup_file, **kw):
        super().__init__(**kw)
        self.backup_file, self.seen_backup = backup_file, []

    def _gate(self):
        self.seen_backup.append(self.backup_file.exists())

    def transaction(self, path, fn):
        self._gate()
        return super().transaction(path, fn)

    def update(self, path, mapping):
        self._gate()
        return super().update(path, mapping)


def test_backup_exists_before_the_first_write(tmp_path):
    base = make_cloud()
    c = WatchedCloud(tmp_path / BATCH / "before.json", clock=lambda: NOW_MS)
    c.tree = copy.deepcopy(base.tree)
    plan = edited_plan(c)
    assert apply_ok(c, plan, tmp_path)["status"] == "applied"
    assert c.seen_backup and all(c.seen_backup)
    saved = json.loads((tmp_path / BATCH / "before.json").read_text())
    assert saved["touched"]["ksm/tasks/m-201"] is None and saved["touched"]["ksm/tasks/206"]["title"] == "Delta old"
    assert (tmp_path / BATCH / "log.json").exists()


def test_undo_restores_the_tree_exactly(tmp_path):
    c = make_cloud()
    start = cloud_tree(c)
    plan = edited_plan(c, **{"201": {"rating": 5}, "206": {"rating": 2}})
    apply_ok(c, plan, tmp_path)
    assert cloud_tree(c) != start
    pre = lm.undo(c, BATCH, tmp_path)
    assert pre["status"] == "preview" and "UNDO 3 TASKS" in pre["message"] and cloud_tree(c) != start      # preview changes nothing
    assert lm.undo(c, BATCH, tmp_path, "undo please")["status"] == "refused"
    res = lm.undo(c, BATCH, tmp_path, "UNDO 3 TASKS")
    assert res["status"] == "undone"
    assert cloud_tree(c) == start
    assert lm.undo(c, BATCH, tmp_path)["status"] == "nothing"             # a second undo has nothing left


def test_undo_refuses_nodes_of_another_batch(tmp_path):
    c = make_cloud()
    apply_ok(c, edited_plan(c), tmp_path)
    c.set("ksm/tasks/m-201/ext/legacy/batch", "lm-someone-else")
    tree = cloud_tree(c)
    res = lm.undo(c, BATCH, tmp_path, "UNDO 3 TASKS")
    assert res["status"] == "refused" and "m-201" in res["message"] and cloud_tree(c) == tree
    c2 = make_cloud()
    apply_ok(c2, edited_plan(c2), tmp_path, batch="lm-second")
    c2.set("ksm/tasks/206/ext/legacy/batch", "lm-someone-else")
    assert lm.undo(c2, "lm-second", tmp_path, "UNDO 3 TASKS")["status"] == "refused"


def test_undo_without_a_backup_is_refused(tmp_path):
    assert lm.undo(make_cloud(), "lm-nothing", tmp_path)["status"] == "refused"


def test_a_rerun_after_a_stop_keeps_the_first_backup(tmp_path):
    base = make_cloud()
    start = cloud_tree(base)

    class Flaky(MemoryTreeCloud):
        fail = True
        def transaction(self, path, fn):
            if self.fail and path.endswith("m-202"):
                raise CloudError("network dropped")
            return super().transaction(path, fn)

    c = Flaky(clock=lambda: NOW_MS)
    c.tree = copy.deepcopy(base.tree)
    plan = edited_plan(c)
    res = apply_ok(c, plan, tmp_path)
    assert res["status"] == "failed" and "network dropped" in res["message"]
    assert "m-201" in c.tree["ksm"]["tasks"] and "m-202" not in c.tree["ksm"]["tasks"] and "ext" not in c.tree["ksm"]["tasks"]["206"]   # stopped at the first error
    log = json.loads((tmp_path / BATCH / "log.json").read_text())
    assert log["stopped"] and [e["result"] for e in log["rows"]] == ["written", "error"]
    c.fail = False
    res = apply_ok(c, plan, tmp_path)                                    # the written task is not written twice
    assert res["status"] == "applied" and res["verify"]["ok"]
    assert lm.undo(c, BATCH, tmp_path, "UNDO 3 TASKS")["status"] == "undone" and cloud_tree(c) == start


# ---------------------------------------------------------------- (6) typed confirmation

@pytest.mark.parametrize("phrase", [None, "", "migrate 3 tasks", "MIGRATE 2 TASKS", "MIGRATE 3 TASKS ", "yes"])
def test_wrong_phrase_writes_nothing(tmp_path, phrase):
    c = make_cloud()
    plan = edited_plan(c)
    before = cloud_tree(c)
    res = lm.apply(c, plan, BATCH, phrase, tmp_path, NOW, IST)
    assert res["status"] == "refused" and "MIGRATE 3 TASKS" in res["message"]
    assert cloud_tree(c) == before and not (tmp_path / BATCH).exists()


def test_apply_refuses_when_the_plan_has_errors(tmp_path):
    c = make_cloud()
    before = cloud_tree(c)
    res = lm.apply(c, lm.inventory(c, NOW, IST), BATCH, "MIGRATE 2 TASKS", tmp_path, NOW, IST)        # `decide` rows left
    assert res["status"] == "refused" and cloud_tree(c) == before and not (tmp_path / BATCH).exists()


def test_apply_refuses_wrong_schema(tmp_path):
    c = make_cloud()
    plan = edited_plan(c)
    c.set("ksm/meta/schema", 1)
    res = lm.apply(c, plan, BATCH, "MIGRATE 3 TASKS", tmp_path, NOW, IST)
    assert res["status"] == "refused" and "needs 2" in res["message"]


# ---------------------------------------------------------------- (7) verify

def test_verify_reports_every_difference(tmp_path):
    c = make_cloud()
    plan = edited_plan(c, **{"201": {"rating": 4}})
    apply_ok(c, plan, tmp_path)
    assert lm.verify(c, plan, BATCH, tmp_path, IST) == {"ok": True, "checked": 3, "differences": []}
    c.set("ksm/tasks/m-201/title", "Changed")
    c.set("ksm/tasks/m-201/done_at", 5)
    c.delete("ksm/tasks/m-202")
    c.set("ksm/tasks/206/title", "Edited after")
    rep = lm.verify(c, plan, BATCH, tmp_path, IST)
    text = "\n".join(rep["differences"])
    assert not rep["ok"] and "201: title differs" in text and "201: done_at is 5" in text and "202: the node m-202 is missing" in text and "206:" in text


def test_verify_flags_review_math_and_a_wrong_rating(tmp_path):
    c = make_cloud()
    plan = edited_plan(c, **{"201": {"rating": 4}})
    apply_ok(c, plan, tmp_path)
    c.set("ksm/tasks/m-201/ext/review/math", {"f": "f1"})
    c.set("ksm/tasks/m-201/ext/review/self/rating", 2)
    text = "\n".join(lm.verify(c, plan, BATCH, tmp_path, IST)["differences"])
    assert "review/math" in text and "rating differs" in text


# ---------------------------------------------------------------- (8) dates and the time zone

@pytest.mark.parametrize("text, zone, want", [
    ("2026-11-05 09:00", IST, "2026-11-05T03:30:00Z"),
    ("2026-11-05 09:00:30", IST, "2026-11-05T03:30:30Z"),
    ("2026-11-05T09:00", timezone.utc, "2026-11-05T09:00:00Z"),
    ("2026-11-05 09:00", timezone(timedelta(hours=-8)), "2026-11-05T17:00:00Z"),
    ("2026-11-05T09:00:00Z", IST, "2026-11-05T09:00:00Z"),            # UTC text ignores the zone
])
def test_text_dates_convert_with_the_zone(text, zone, want):
    assert lm.ms_text(lm.parse_when(text, zone)) == want


@pytest.mark.parametrize("bad", ["", "yesterday", "2026-13-01 10:00", "2026-11-05", "2026-11-05T09:00:00+05:30", None, 5, True])
def test_unreadable_dates(bad):
    assert lm.parse_when(bad, IST) is None


def test_local_text_date_is_used_by_apply_and_zone_matters(tmp_path):
    c = make_cloud()
    plan = edited_plan(c, **{"201": {"done_at": "2026-10-25 14:00", "done_src": "owner"}})
    apply_ok(c, plan, tmp_path)
    assert c.tree["ksm"]["tasks"]["m-201"]["done_at"] == ms("2026-10-25T08:30:00Z")
    assert lm.verify(c, plan, BATCH, tmp_path, IST)["ok"]
    assert not lm.verify(c, plan, BATCH, tmp_path, timezone.utc)["ok"]       # a different zone reads the same text as another instant


# ---------------------------------------------------------------- command line

def run_cli(args, cloud, tmp_path, inputs=()):
    lines, answers = [], iter(inputs)
    code = lm.main(["--backup-dir", str(tmp_path / "mig")] + args, cloud=cloud, now=NOW, tz=IST,
                   input_fn=lambda prompt: next(answers), out=lines.append)
    return code, "\n".join(lines)


def test_cli_inventory_writes_a_plan_and_never_overwrites_it(tmp_path):
    c = make_cloud()
    plan_file = tmp_path / "plan.json"
    code, text = run_cli(["inventory", "--out", str(plan_file)], c, tmp_path)
    assert code == 0 and plan_file.exists() and "real-deleted" in text and json.loads(plan_file.read_text())["plan_version"] == 1
    plan_file.write_text("owner edits")
    code, text = run_cli(["inventory", "--out", str(plan_file)], c, tmp_path)
    assert code == 2 and "--overwrite" in text and plan_file.read_text() == "owner edits"
    assert run_cli(["inventory", "--out", str(plan_file), "--overwrite"], c, tmp_path)[0] == 0


def test_cli_inventory_from_an_export_file(tmp_path):
    export = tmp_path / "export.json"
    export.write_text(json.dumps({"ksm": make_cloud().tree["ksm"]}))
    code, text = run_cli(["inventory", "--from-export", str(export), "--out", str(tmp_path / "p.json")], None, tmp_path)
    assert code == 0 and "export file export.json" in json.loads((tmp_path / "p.json").read_text())["source"]
    export.write_text(json.dumps({"201": {"title": "Only tasks", "imp": 1, "urg": 1, "created_at": "2026-10-20T08:00:00Z", "deleted": True, "updated_at": 5}}))
    assert run_cli(["inventory", "--from-export", str(export), "--out", str(tmp_path / "q.json")], None, tmp_path)[0] == 0
    export.write_text("not json")
    code, text = run_cli(["inventory", "--from-export", str(export), "--out", str(tmp_path / "r.json")], None, tmp_path)
    assert code == 1 and "could not be read" in text


def test_cli_dry_run_is_the_default_and_apply_needs_the_phrase(tmp_path):
    c = make_cloud()
    plan_file = tmp_path / "plan.json"
    plan_file.write_text(json.dumps(edited_plan(c)))
    before = cloud_tree(c)
    code, text = run_cli(["dry-run", "--plan", str(plan_file), "--batch", BATCH], c, tmp_path)
    assert code == 0 and "nothing is written" in text and cloud_tree(c) == before
    code, text = run_cli(["apply", "--plan", str(plan_file), "--batch", BATCH], c, tmp_path, inputs=["no thanks"])
    assert code == 1 and "REFUSED" in text.upper() and cloud_tree(c) == before
    code, text = run_cli(["apply", "--plan", str(plan_file), "--batch", BATCH], c, tmp_path, inputs=["MIGRATE 3 TASKS"])
    assert code == 0 and "[APPLIED]" in text and "m-201" in c.tree["ksm"]["tasks"]
    code, text = run_cli(["verify", "--plan", str(plan_file), "--batch", BATCH], c, tmp_path)
    assert code == 0 and "[OK] 3 node(s)" in text
    code, text = run_cli(["undo", "--batch", BATCH, "--confirm", "UNDO 3 TASKS"], c, tmp_path)
    assert code == 0 and cloud_tree(c) == cloud_tree(make_cloud())


def test_cli_has_no_clock_or_zone_flag_and_wrong_schema_fails(tmp_path):
    with pytest.raises(SystemExit):
        lm.main(["--backup-dir", str(tmp_path), "--now", "2020-01-01", "inventory"], cloud=make_cloud())
    c = make_cloud()
    c.set("ksm/meta/schema", 1)
    code, text = run_cli(["inventory", "--out", str(tmp_path / "x.json")], c, tmp_path)
    assert code == 1 and "needs 2" in text and not (tmp_path / "x.json").exists()


def test_the_real_clock_is_used_without_an_injected_now(tmp_path):
    c = make_cloud()
    plan = edited_plan(c)
    before = datetime.now(timezone.utc)
    res = lm.dry_run(c, plan, BATCH, None, IST)
    assert res["ok"] or "future" not in "\n".join(res["lines"])
    line = next(l for l in res["lines"] if "Migrated from deleted task 201" in l)
    stamp = datetime.strptime(line.split(" on ")[1][:10], "%Y-%m-%d")
    assert abs((stamp.date() - before.date()).days) <= 1


def test_no_secret_shaped_text_in_the_output(tmp_path):
    c = make_cloud()
    plan = edited_plan(c)
    res = lm.dry_run(c, plan, BATCH, NOW, IST)
    log = "\n".join(res["lines"]).lower()
    assert "api_key" not in log and "private_key" not in log and "serviceaccount" not in log
