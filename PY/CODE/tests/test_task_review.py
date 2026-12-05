"""T006: efficiency math f1 and the completion glue (app/task_review.py) on a TaskStore over the in-memory Firebase tree, fake clock.
No threads, no network, no real time."""
from datetime import datetime, timedelta

import pytest

from app import task_review as tr
from app.cloud_sync import MemoryTreeCloud
from app.data_store import TaskStoreError
from app.work_sessions import WorkSessions
from tests.taskhelpers import make_store

T0 = 1793600000000
MIN = 60_000
HOUR = 60 * MIN
TASKS = "ksm/tasks"
DEV = "d-aabbccdd"


class Clock:
    def __init__(self, t=T0):
        self.t = t

    def __call__(self):
        return self.t

    def advance(self, ms):
        self.t += ms
        return self.t


def far():
    return (datetime.now() + timedelta(days=60)).strftime("%Y-%m-%d %H:%M:%S")


@pytest.fixture
def env(tmp_path):
    cloud = MemoryTreeCloud(clock=lambda: T0)
    clock = Clock()
    store = make_store(tmp_path, cloud=cloud)
    store._ops._clock = clock               # one fake clock for the ops layer and the engine
    eng = WorkSessions(store, DEV, clock=clock, beat_path=tmp_path / "work_beat.json")
    a = store.add_task("Task A", 2, 3, far(), estimate_min=60)["id"]
    b = store.add_task("Task B", 1, 1, far())["id"]
    return type("E", (), dict(cloud=cloud, store=store, clock=clock, eng=eng, a=a, b=b))


def raw(env, tid):
    return env.cloud.get(f"{TASKS}/{tid}")


def review(env, tid):
    return (raw(env, tid).get("ext") or {}).get("review") or {}


def lines(env, tid):
    return [h["line"] for _, h in sorted(raw(env, tid)["history"].items(), key=lambda kv: kv[1]["at_ms"])]


def base(**k):
    d = dict(created_ms=T0, due_ms=None, done_ms=T0 + 2 * HOUR, active_ms=HOUR, estimate_min=None, imp=2, urg=3, at_ms=T0 + 2 * HOUR)
    d.update(k)
    return d


# ---- pure math ---------------------------------------------------------------------------------------------

def test_formula_basics():
    assert tr.compute_math(**base(estimate_min=60))["eff_pct"] == 100
    assert tr.compute_math(**base(estimate_min=60, active_ms=30 * MIN))["eff_pct"] == 200
    assert tr.compute_math(**base(estimate_min=30))["eff_pct"] == 50
    m = tr.compute_math(**base())
    assert "eff_pct" not in m and "margin_pct" not in m and "on_time" not in m and "estimate_min" not in m and "due_ms" not in m
    assert m["f"] == "f1" and m["calendar_ms"] == 2 * HOUR and m["active_ms"] == HOUR and (m["imp"], m["urg"]) == (2, 3)


def test_active_under_a_minute_has_no_efficiency_but_exactly_a_minute_has():
    assert "eff_pct" not in tr.compute_math(**base(estimate_min=60, active_ms=59_999))
    assert tr.compute_math(**base(estimate_min=1, active_ms=60_000))["eff_pct"] == 100
    assert "eff_pct" not in tr.compute_math(**base(estimate_min=60, active_ms=0))


def test_half_up_rounding_not_pythons_round():
    assert round(62.5) == 62                                         # why the card forbids round()
    assert tr.compute_math(**base(estimate_min=5, active_ms=480_000))["eff_pct"] == 63
    assert tr.half_up_ratio(5, 8) == 63 and tr.half_up_ratio(-1, 8) == -12 and tr.half_up_ratio(1, 8) == 13
    assert tr.half_up_ratio(0, 7) == 0


def test_margin_early_late_and_missing_deadline():
    early = tr.compute_math(**base(due_ms=T0 + 10 * HOUR, done_ms=T0 + 4 * HOUR))
    assert early["margin_pct"] == 60 and early["on_time"] is True
    late = tr.compute_math(**base(due_ms=T0 + 10 * HOUR, done_ms=T0 + 12 * HOUR))
    assert late["margin_pct"] == -20 and late["on_time"] is False
    assert "margin_pct" not in tr.compute_math(**base(due_ms=None))
    assert "margin_pct" not in tr.compute_math(**base(due_ms=T0))           # not after created
    assert "margin_pct" not in tr.compute_math(**base(due_ms=T0 - HOUR))
    exact = tr.compute_math(**base(due_ms=T0 + 2 * HOUR))
    assert exact["margin_pct"] == 0 and exact["on_time"] is True


def test_efficiency_is_stored_uncapped_and_texts_cap_it():
    m = tr.compute_math(**base(estimate_min=600, active_ms=MIN))
    assert m["eff_pct"] == 60000 and "999%" in tr.efficiency_text(m)


def test_compute_math_rejects_bad_input():
    for bad in (dict(active_ms=-1), dict(estimate_min=0), dict(estimate_min=1.5), dict(estimate_min=True), dict(imp=4), dict(urg=0),
                dict(done_ms="x"), dict(done_ms=None)):
        with pytest.raises(tr.ReviewError):
            tr.compute_math(**base(**bad))


def test_missing_created_leaves_dependent_keys_out():
    m = tr.compute_math(**base(created_ms=None, due_ms=T0 + HOUR))
    assert "created_ms" not in m and "calendar_ms" not in m and "margin_pct" not in m and m["on_time"] is False


def test_format_duration():
    assert tr.format_duration_ms(0) == "0m" and tr.format_duration_ms(59_999) == "0m" and tr.format_duration_ms(45 * MIN) == "45m"
    assert tr.format_duration_ms(3 * HOUR) == "3h 0m"
    assert tr.format_duration_ms(2 * 86_400_000 + 4 * HOUR + 10 * MIN) == "2d 4h 10m"
    assert tr.format_duration_ms(-5) == "0m" and tr.format_duration_ms(None) == "0m"
    assert tr.RATING_LABELS == {1: "Lowest", 2: "Below average", 3: "Average", 4: "Good", 5: "My best"}


def test_review_paths_shape_and_validation():
    m = tr.compute_math(**base(estimate_min=60))
    p = tr.review_paths(m)
    assert p["ext/review/v"] == 1 and p["ext/review/math"] == m and not any(k.startswith("ext/review/self") for k in p)
    p = tr.review_paths(m, 4, "  good  ")
    assert p["ext/review/self"] == {"rating": 4, "note": "good", "at_ms": m["at_ms"]}
    assert "note" not in tr.review_paths(m, 5)["ext/review/self"]
    for bad in (0, 6, 3.5, "4", True):
        with pytest.raises(tr.ReviewError):
            tr.review_paths(m, bad)
    with pytest.raises(tr.ReviewError):
        tr.review_paths(m, 3, "x" * 501)
    with pytest.raises(tr.ReviewError):
        tr.review_paths(None)


# ---- the glue ------------------------------------------------------------------------------------------------

def test_complete_stops_the_session_and_writes_everything_in_one_update(env):
    env.eng.start(env.a)
    env.clock.advance(30 * MIN)
    done_at = env.clock.t
    n_before = len(raw(env, env.a)["history"])
    view = tr.complete(env.store, env.eng, env.a)
    rec = raw(env, env.a)
    assert env.eng.running() is None and view["done"] is True
    sess = rec["ext"]["work"]["sessions"]
    assert all("stop_ms" in s for s in sess.values())
    math = review(env, env.a)["math"]
    assert rec["done"] is True and rec["done_at"] == done_at == math["done_ms"] == view["done_ms"]
    assert math["f"] == "f1" and math["active_ms"] == 30 * MIN and math["estimate_min"] == 60 and math["eff_pct"] == 200
    assert math["created_ms"] == view["created_ms"] and math["due_ms"] == view["expected_ms"] and math["calendar_ms"] == done_at - view["created_ms"]
    assert (math["imp"], math["urg"]) == (2, 3) and math["on_time"] is True and math["at_ms"] == done_at
    assert review(env, env.a)["v"] == 1 and "self" not in review(env, env.a)
    from app import task_ext
    assert task_ext.review_is_current(rec)
    assert lines(env, env.a)[-1] == "Marked done." and len(rec["history"]) == n_before + 2        # session stop line + ONE done line


def test_complete_with_rating_writes_self_in_the_same_update(env):
    env.eng.start(env.a)
    env.clock.advance(10 * MIN)
    tr.complete(env.store, env.eng, env.a, rating=4, note="ok")
    assert review(env, env.a)["self"] == {"rating": 4, "note": "ok", "at_ms": env.clock.t}
    assert review(env, env.a)["math"]["done_ms"] == raw(env, env.a)["done_at"]


def test_complete_without_work_or_estimate(env):
    view = tr.complete(env.store, env.eng, env.b)
    math = review(env, env.b)["math"]
    assert view["done"] and math["active_ms"] == 0 and "eff_pct" not in math and "estimate_min" not in math


def test_complete_leaves_a_session_of_another_task_running(env):
    env.eng.start(env.b)
    env.clock.advance(5 * MIN)
    tr.complete(env.store, env.eng, env.a)
    assert env.eng.running()["task_id"] == env.b


def test_complete_bad_rating_stops_and_writes_nothing(env):
    env.eng.start(env.a)
    env.clock.advance(5 * MIN)
    before = raw(env, env.a)
    with pytest.raises(tr.ReviewError):
        tr.complete(env.store, env.eng, env.a, rating=9)
    with pytest.raises(tr.ReviewError):
        tr.complete(env.store, env.eng, env.a, note="x" * 501)
    assert env.eng.running() is not None and raw(env, env.a) == before


def test_complete_refuses_done_deleted_missing(env):
    tr.complete(env.store, env.eng, env.b)
    with pytest.raises(TaskStoreError):
        tr.complete(env.store, env.eng, env.b)
    env.store.delete_task(env.a)
    with pytest.raises(TaskStoreError):
        tr.complete(env.store, env.eng, env.a)
    with pytest.raises(TaskStoreError):
        tr.complete(env.store, env.eng, "nope")


def test_complete_refuses_a_newer_review_module_before_stopping_anything(env):
    env.cloud.update(f"{TASKS}/{env.a}", {"ext/review/v": 2, "ext/review/future": "x"})
    env.store.start()                       # reload the cache
    env.eng.start(env.a)
    env.clock.advance(MIN)
    with pytest.raises(TaskStoreError, match="update the app"):
        tr.complete(env.store, env.eng, env.a)
    assert env.eng.running() is not None and not raw(env, env.a).get("done")


def test_rate_writes_only_self_and_history(env):
    tr.complete(env.store, env.eng, env.b)
    before = raw(env, env.b)
    math_before = review(env, env.b)["math"]
    env.clock.advance(MIN)
    tr.rate(env.store, env.b, 4, "nice")
    rec = raw(env, env.b)
    assert review(env, env.b)["self"] == {"rating": 4, "note": "nice", "at_ms": env.clock.t}
    assert review(env, env.b)["math"] == math_before and rec["done"] is True and rec["done_at"] == before["done_at"]
    assert lines(env, env.b)[-1] == "Rated 4 of 5 by owner" and len(rec["history"]) == len(before["history"]) + 1
    tr.rate(env.store, env.b, 2)
    assert review(env, env.b)["self"]["rating"] == 2 and "note" not in review(env, env.b)["self"]
    tr.rate(env.store, env.b, None)
    assert "self" not in review(env, env.b) and lines(env, env.b)[-1] == "Rating removed by owner."


def test_rate_refuses_active_task_and_bad_values(env):
    with pytest.raises(TaskStoreError):
        tr.rate(env.store, env.a, 3)
    tr.complete(env.store, env.eng, env.a)
    for bad in (0, 6, "3", True):
        with pytest.raises(tr.ReviewError):
            tr.rate(env.store, env.a, bad)
    assert "self" not in review(env, env.a)


def test_rating_note_masks_saved_keys(env, monkeypatch):
    from app import cloud_sync
    monkeypatch.setattr(cloud_sync.settings_store, "redact_text", lambda t: t.replace("SECRET-123", "[hidden]"))
    tr.complete(env.store, env.eng, env.a, rating=3, note="done, key SECRET-123 x")
    tr.rate(env.store, env.a, 4, "my key SECRET-123 here")
    assert "SECRET" not in str(raw(env, env.a))


def test_refresh_math_after_a_manual_session_on_a_done_task(env):
    env.eng.start(env.a)
    env.clock.advance(30 * MIN)
    view = tr.complete(env.store, env.eng, env.a, rating=5)
    done_ms = view["done_ms"]
    old = review(env, env.a)["math"]
    assert old["eff_pct"] == 200
    env.clock.advance(HOUR)
    res = env.eng.add_session(env.a, T0 - 40 * MIN, T0 - 10 * MIN)           # 30 min more, before the task was finished
    assert res.get("ok"), res
    out = tr.refresh_math(env.store, env.eng, env.a)
    new = review(env, env.a)["math"]
    assert new["active_ms"] == 60 * MIN and new["eff_pct"] == 100 and new["done_ms"] == done_ms == raw(env, env.a)["done_at"]
    assert new["at_ms"] == env.clock.t and out["done"] is True
    assert review(env, env.a)["self"]["rating"] == 5                         # rating untouched
    assert lines(env, env.a)[-1].startswith("Result recalculated") and "200%" in lines(env, env.a)[-1] and "100%" in lines(env, env.a)[-1]


def test_refresh_math_without_change_writes_nothing(env):
    tr.complete(env.store, env.eng, env.a)
    before = raw(env, env.a)
    env.clock.advance(MIN)
    tr.refresh_math(env.store, env.eng, env.a)
    assert raw(env, env.a) == before


def test_refresh_math_for_a_task_finished_by_an_old_client(env):
    env.eng.add_session(env.a, T0 - HOUR, T0 - 30 * MIN)
    env.cloud.update(f"{TASKS}/{env.a}", {"done": True, "done_at": T0 + 10 * MIN})
    env.store.start()
    tr.refresh_math(env.store, env.eng, env.a)
    m = review(env, env.a)["math"]
    assert m["done_ms"] == T0 + 10 * MIN and m["active_ms"] == 30 * MIN and m["eff_pct"] == 200
    assert lines(env, env.a)[-1].startswith("Result calculated")


def test_refresh_math_refuses_active_tasks(env):
    with pytest.raises(TaskStoreError):
        tr.refresh_math(env.store, env.eng, env.a)


def test_reopen_and_complete_again_replaces_math_and_names_the_old_result(env):
    env.eng.start(env.a)
    env.clock.advance(30 * MIN)
    tr.complete(env.store, env.eng, env.a, rating=3)
    first = review(env, env.a)["math"]
    env.store.reopen_task(env.a)
    from app import task_ext
    assert not task_ext.review_is_current(raw(env, env.a)) or raw(env, env.a)["done"] is False
    env.eng.start(env.a)
    env.clock.advance(120 * MIN)
    tr.complete(env.store, env.eng, env.a)
    second = review(env, env.a)["math"]
    assert second["done_ms"] == raw(env, env.a)["done_at"] != first["done_ms"]
    assert second["active_ms"] == 150 * MIN and second["eff_pct"] == 40
    last = lines(env, env.a)[-1]
    assert last.startswith("Marked done. Earlier result replaced:") and "200%" in last
    assert review(env, env.a)["self"]["rating"] == 3                          # old rating stays until the owner changes it


def test_complete_is_one_update_with_a_clean_old_client_view(env):
    """An old client reads only the legacy fields: done, done_at and history stay as before (ext is ignored by it)."""
    tr.complete(env.store, env.eng, env.b)
    rec = raw(env, env.b)
    assert rec["done"] is True and isinstance(rec["done_at"], int) and rec["title"] == "Task B"


# ---- the small additions to the done operation (scope escape of T006: optional at_ms and line) ----------------------

def test_done_op_accepts_a_fixed_completion_time_and_a_history_line(env):
    res = env.store._ops.set_done(env.b, True, at_ms=T0 + 5, line="Custom line")
    assert res.ok
    assert raw(env, env.b)["done_at"] == T0 + 5 and lines(env, env.b)[-1] == "Custom line"


def test_done_op_refuses_a_bad_completion_time_without_writing(env):
    before = raw(env, env.b)
    for bad in (0, -5, 1.5, "7", True):
        assert not env.store._ops.set_done(env.b, True, at_ms=bad).ok
    assert raw(env, env.b) == before


def test_done_op_defaults_are_unchanged(env):
    env.clock.advance(7)
    env.store._ops.set_done(env.b, True)
    assert raw(env, env.b)["done_at"] == env.clock.t and lines(env, env.b)[-1] == "Marked done."
    env.store._ops.set_done(env.b, False)
    assert lines(env, env.b)[-1] == "Reopened."


def test_apply_op_mirrors_at_ms_and_line():
    from app.data_store import apply_op
    snap = {"t1": {"title": "x", "imp": 1, "urg": 1, "created_at": "2026-01-01 00:00:00"}}
    apply_op(snap, {"op": "done", "id": "t1", "done": True, "at_ms": T0 + 9, "key": "h1", "line": "Marked done. Earlier result replaced: x.",
                    "fields": {"ext/review/v": 1}})
    assert snap["t1"]["done_at"] == T0 + 9 and snap["t1"]["history"]["h1"]["line"].startswith("Marked done. Earlier") and snap["t1"]["ext"]["review"]["v"] == 1
