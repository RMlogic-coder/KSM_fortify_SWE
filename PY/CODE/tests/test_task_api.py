"""T007: the Phase 7 WebAPI methods (work timer, Done / Reopen / rating, editing, the DONE list, shutdown) over an in-memory store.
No threads (the ticker is off), no network, a fake clock shared by the engine and the operation layer."""
import json
from datetime import datetime, timedelta

import pytest

from app import config
from app.ai_assistant import AIAssistant
from app.cloud_sync import MemoryTreeCloud
from app.gui.web_api import WebAPI
from app.screen_analyzer import ScreenAnalyzer
from app.settings_store import FileBackend, SettingsStore
from app.strategy_officer import StrategyOfficer
from app.work_sessions import WorkSessions
from tests.taskhelpers import make_store

MIN = 60_000
HOUR = 60 * MIN
DEV = "d-aabbccdd"
TASKS = "ksm/tasks"


class Clock:
    def __init__(self):
        self.t = int(datetime.now().timestamp() * 1000) - 5 * HOUR       # in the past, so manual sessions "before now" are allowed

    def __call__(self):
        return self.t

    def advance(self, ms):
        self.t += ms


def far():
    return (datetime.now() + timedelta(days=60)).strftime("%Y-%m-%d %H:%M:%S")


def local(ms):
    d = datetime.fromtimestamp(ms / 1000)
    return d.strftime("%Y-%m-%d"), d.strftime("%H:%M")


@pytest.fixture
def env(tmp_path):
    st = SettingsStore(directory=tmp_path / "cfg", dotenv_path=tmp_path / "proj.env", environ={},
                       secret_backend=FileBackend(tmp_path / "cfg" / "secrets.json"))
    config.reload(st)
    cloud = MemoryTreeCloud(clock=lambda: 0)
    store = make_store(tmp_path, cloud=cloud)
    clock = Clock()
    store._ops._clock = clock
    work = WorkSessions(store, DEV, clock=clock, beat_path=tmp_path / "beat.json")
    api = WebAPI(store, AIAssistant(), StrategyOfficer(), ScreenAnalyzer(), settings=st, work=work, start_ticker=False)
    a = store.add_task("Task A", 2, 3, far(), estimate_min=60)["id"]
    b = store.add_task("Task B", 1, 1, far())["id"]
    return type("E", (), dict(api=api, store=store, clock=clock, work=work, cloud=cloud, a=a, b=b, st=st))


def snap(env):
    return json.loads(env.api.get_snapshot())


def raw(env, tid):
    return env.cloud.get(f"{TASKS}/{tid}")


def test_start_stop_and_snapshot_work(env):
    assert snap(env)["work"] == {"running": None}
    assert env.api.start_work(env.a)["ok"]
    env.clock.advance(5 * MIN)
    run = snap(env)["work"]["running"]
    assert run["task_id"] == env.a and run["elapsed_ms"] == 5 * MIN and run["checkin_due"] is False and run["title"] == "Task A"
    assert env.api.stop_work()["ok"] and snap(env)["work"]["running"] is None
    assert not env.api.stop_work()["ok"]                       # nothing running: a readable error, no raise
    assert "error" in env.api.start_work("nope") and env.api.start_work("nope")["ok"] is False


def test_get_snapshot_keeps_every_old_key(env):
    s = snap(env)
    for k in ("now", "tasks", "groq_available", "gemini_available", "screen_available", "firebase_enabled", "assistant_name", "user_name",
              "data_warning", "legacy_offer", "restart_pending", "work"):
        assert k in s


def test_checkin_shows_in_snapshot_and_both_answers_work(env):
    env.api.start_work(env.a)
    env.clock.advance(15 * MIN)
    run = snap(env)["work"]["running"]
    assert run["checkin_due"] is True and run["checkin_deadline_ms"] == env.clock.t + 2 * MIN
    assert env.api.answer_checkin(True) == {"ok": True, "stopped": False}
    assert snap(env)["work"]["running"]["checkin_due"] is False
    env.clock.advance(30 * MIN)
    assert snap(env)["work"]["running"]["checkin_due"] is True
    res = env.api.answer_checkin(False)
    assert res["ok"] and res["stopped"] is True and snap(env)["work"]["running"] is None
    assert env.api.answer_checkin(True)["ok"] is False


def test_no_answer_stops_the_session_through_the_snapshot_poll(env):
    env.api.start_work(env.a)
    env.clock.advance(15 * MIN)
    snap(env)
    env.clock.advance(3 * MIN)
    assert snap(env)["work"]["running"] is None


def test_done_task_without_and_with_rating(env):
    env.api.start_work(env.a)
    env.clock.advance(30 * MIN)
    res = env.api.done_task(env.a)
    assert res["ok"] and res["task"]["done"] is True and snap(env)["work"]["running"] is None
    assert "self" not in (raw(env, env.a)["ext"]["review"]) and raw(env, env.a)["ext"]["review"]["math"]["eff_pct"] == 200
    res = env.api.done_task(env.b, 4, "fine")
    assert res["ok"] and raw(env, env.b)["ext"]["review"]["self"]["rating"] == 4
    assert [t["id"] for t in snap(env)["tasks"]] == []        # the matrix hides done tasks
    bad = env.api.done_task(env.b)
    assert bad["ok"] is False and "already done" in bad["error"]


def test_done_task_bad_rating_is_a_readable_error(env):
    res = env.api.done_task(env.a, 9)
    assert res["ok"] is False and "1 to 5" in res["error"] and not raw(env, env.a).get("done")


def test_reopen_and_set_self_rating(env):
    env.api.done_task(env.a)
    assert env.api.set_self_rating(env.a, 5, "best")["ok"]
    assert raw(env, env.a)["ext"]["review"]["self"] == {"rating": 5, "note": "best", "at_ms": env.clock.t}
    assert env.api.set_self_rating(env.a, "")["ok"] and "self" not in raw(env, env.a)["ext"]["review"]
    assert env.api.set_self_rating(env.a, 0)["ok"] is False
    assert env.api.reopen_task(env.a)["ok"] and raw(env, env.a)["done"] is False
    assert env.api.reopen_task(env.a)["ok"] is False
    assert env.api.set_self_rating(env.a, 3)["ok"] is False               # not done any more


def test_edit_task_fields(env):
    res = env.api.edit_task(env.a, {"title": "Renamed", "date": "2031-05-06", "time": "10:30", "estimate_min": "90", "note": "n"})
    assert res["ok"] and res["task"]["title"] == "Renamed" and res["task"]["expected_at"] == "2031-05-06 10:30:00"
    rec = raw(env, env.a)
    assert rec["title"] == "Renamed" and rec["ext"]["plan"]["estimate_min"] == 90 and rec["ext"]["plan"]["note"] == "n"
    assert (rec["imp"], rec["urg"]) == (2, 3)
    res = env.api.edit_task(env.a, {"date": "", "estimate_min": "", "note": ""})
    assert res["ok"] and res["task"]["expected_at"] == "" and "estimate_min" not in (raw(env, env.a).get("ext", {}).get("plan") or {})
    for bad in ({}, None, {"title": "  "}, {"estimate_min": "x"}, {"estimate_min": 1.5}, {"estimate_min": 0}, {"date": "2031-13-45"}):
        r = env.api.edit_task(env.a, bad)
        assert r["ok"] is False and r["error"]
    env.api.done_task(env.a)
    assert env.api.edit_task(env.a, {"title": "x"})["ok"] is False


def test_add_task_keeps_five_arguments_and_takes_estimate_and_note(env):
    assert env.api.add_task("Old style", 1, 1, "2031-01-01", "10:00:00")["ok"]
    assert env.api.add_task("New style", 1, 1, "2031-01-01", "10:00:00", 45, "why")["ok"]
    assert env.api.add_task("Bad", 1, 1, "2031-01-01", "10:00:00", "abc")["ok"] is False
    tasks = {t["title"]: t for t in env.store.all_tasks()}
    assert tasks["New style"]["ext"]["plan"] == {"v": 1, "estimate_min": 45, "note": "why"} and "plan" not in tasks["Old style"]["ext"]


def test_manual_sessions_through_the_api(env):
    t0 = env.clock.t - 3 * HOUR
    d1, h1 = local(t0)
    d2, h2 = local(t0 + 30 * MIN)
    res = env.api.add_work_session(env.a, d1, h1, d2, h2)
    assert res["ok"] and "session_key" in res
    key = res["session_key"]
    d3, h3 = local(t0 + 45 * MIN)
    assert env.api.edit_work_session(env.a, key, d1, h1, d3, h3)["ok"]
    assert raw(env, env.a)["ext"]["work"]["sessions"][key]["src"] == "edited"
    assert env.api.add_work_session(env.a, d1, h1, d3, h3)["ok"] is False                 # overlap
    assert env.api.add_work_session(env.a, "2031-02-30", "10:00", d3, h3)["ok"] is False  # bad date: readable error
    assert env.api.add_work_session(env.a, d1, "25:00", d3, h3)["ok"] is False
    assert env.api.delete_work_session(env.a, key)["ok"] and "sessions" not in (raw(env, env.a)["ext"].get("work") or {})


def test_manual_session_on_a_done_task_refreshes_the_result(env):
    env.api.start_work(env.a)
    env.clock.advance(30 * MIN)
    env.api.done_task(env.a)
    assert raw(env, env.a)["ext"]["review"]["math"]["eff_pct"] == 200
    t0 = env.clock.t - 4 * HOUR
    d1, h1 = local(t0)
    d2, h2 = local(t0 + 30 * MIN)
    res = env.api.add_work_session(env.a, d1, h1, d2, h2)
    assert res["ok"] and "warning" not in res
    assert raw(env, env.a)["ext"]["review"]["math"]["active_ms"] == 60 * MIN and raw(env, env.a)["ext"]["review"]["math"]["eff_pct"] == 100


def test_get_done_tasks_detail(env):
    env.api.start_work(env.a)
    env.clock.advance(30 * MIN)
    env.api.done_task(env.a, 4, "ok")
    env.clock.advance(HOUR)
    env.api.done_task(env.b)
    out = env.api.get_done_tasks()
    assert out["ok"] and [t["title"] for t in out["tasks"]] == ["Task B", "Task A"]       # newest completion first
    t = out["tasks"][1]
    assert t["title"] == "Task A" and t["created_at"] and t["created_how"] == "[MANUAL] Created." or t["created_how"].endswith("Created.")
    assert t["done_at"] and (t["imp"], t["urg"]) == (2, 3) and t["expected_at"]
    assert t["active_ms"] == 30 * MIN and t["active_text"] == "30m" and t["eff_pct"] == 200 and t["estimate_min"] == 60
    assert t["margin_pct"] is not None and t["on_time"] is True and t["calendar_ms"] is not None and t["calendar_text"]
    assert t["rating"] == {"rating": 4, "note": "ok", "at_ms": t["rating"]["at_ms"]} and t["rating_label"] == "Good"
    assert sum(d["total_ms"] for d in t["sessions"]) == 30 * MIN and t["sessions"][0]["sessions"][0]["src"] == "timer"
    assert t["sessions"][0]["total_text"] and all("key" in s for d in t["sessions"] for s in d["sessions"])
    assert any("Marked done" in line for line in t["history"]) and any("Work session stopped" in line for line in t["history"])
    assert t["migrated"] is False and t["review_current"] is True
    json.dumps(out)                                                                        # must be JSON-safe for the page
    nb = out["tasks"][0]
    assert nb["eff_pct"] is None and nb["active_ms"] == 0 and nb["sessions"] == [] and nb["rating"] is None


def test_done_list_groups_sessions_by_local_day(env):
    mid = datetime.fromtimestamp(env.clock.t / 1000).replace(hour=0, minute=0, second=0, microsecond=0)
    start = int((mid - timedelta(days=1, hours=-23)).timestamp() * 1000)          # 23:00 the day before ... 01:00 on `mid`'s day... capped below
    stop = start + 2 * HOUR
    if stop > env.clock.t:
        pytest.skip("clock too early in the day for this case")
    d1, h1 = local(start)
    d2, h2 = local(stop)
    assert env.api.add_work_session(env.b, d1, h1, d2, h2)["ok"]
    env.api.done_task(env.b)
    days = env.api.get_done_tasks()["tasks"][0]["sessions"]
    assert len(days) == 2 and days[0]["total_ms"] + days[1]["total_ms"] == 2 * HOUR and days[0]["day"] < days[1]["day"]


def test_done_task_of_an_old_client_and_a_migrated_one_are_listed(env):
    env.cloud.update(f"{TASKS}/{env.a}", {"done": True, "done_at": env.clock.t})
    env.cloud.update(f"{TASKS}/{env.b}", {"done": True, "done_at": env.clock.t - HOUR, "ext/legacy/v": 1, "ext/legacy/from_id": "old1",
                                          "ext/legacy/mode": "copy", "ext/legacy/done_src": "deleted_at"})
    env.store.start()
    tasks = {t["id"]: t for t in env.api.get_done_tasks()["tasks"]}
    assert tasks[env.a]["review_current"] is False and tasks[env.a]["eff_pct"] is None and tasks[env.a]["migrated"] is False
    assert tasks[env.b]["migrated"] is True and tasks[env.b]["legacy"]["done_src"] == "deleted_at" and tasks[env.b]["active_ms"] == 0


def test_shutdown_work_stops_the_session_and_the_ticker(env):
    env.api.start_work(env.a)
    env.clock.advance(7 * MIN)
    res = env.api.shutdown_work()
    assert res["ok"] and res["stopped"] is True and env.work.running() is None
    sess = raw(env, env.a)["ext"]["work"]["sessions"]
    assert all("stop_ms" in s for s in sess.values()) and env.api._ticker_stop.is_set()
    assert env.api.shutdown_work() == {"ok": True, "stopped": False}


def test_main_window_stops_work_before_the_store():
    """main_window imports pywebview (not installed in every sandbox), so the order is checked in its source text."""
    from pathlib import Path
    src = (Path(__file__).resolve().parents[1] / "app" / "gui" / "main_window.py").read_text(encoding="utf-8")
    fin = src[src.index("    finally:\n        _arm_force_exit()"):]
    assert fin.index("api.shutdown_work()") < fin.index("store.stop()")


def test_orphan_of_this_device_is_closed_when_the_api_starts(tmp_path):
    st = SettingsStore(directory=tmp_path / "cfg", dotenv_path=tmp_path / "p.env", environ={}, secret_backend=FileBackend(tmp_path / "cfg" / "s.json"))
    config.reload(st)
    cloud = MemoryTreeCloud(clock=lambda: 0)
    store = make_store(tmp_path, cloud=cloud)
    clock = Clock()
    store._ops._clock = clock
    w1 = WorkSessions(store, DEV, clock=clock, beat_path=tmp_path / "beat.json")
    tid = store.add_task("T", 1, 1, far())["id"]
    w1.start(tid)
    clock.advance(10 * MIN)
    w1.tick()                                                  # heartbeat at +10 min
    clock.advance(20 * MIN)                                    # then the app "crashes" (nothing stops the session)
    w2 = WorkSessions(store, DEV, clock=clock, beat_path=tmp_path / "beat.json")
    WebAPI(store, AIAssistant(), StrategyOfficer(), ScreenAnalyzer(), settings=st, work=w2, start_ticker=False)
    s = next(iter(cloud.get(f"{TASKS}/{tid}")["ext"]["work"]["sessions"].values()))
    assert s["src"] == "auto" and s["stop_ms"] - s["start_ms"] == 10 * MIN


def test_every_new_method_returns_a_dict_and_never_raises(env):
    calls = [lambda: env.api.start_work(None), lambda: env.api.stop_work(), lambda: env.api.answer_checkin("x"),
             lambda: env.api.add_work_session(None, None, None, None, None), lambda: env.api.edit_work_session("x", "y", "a", "b", "c", "d"),
             lambda: env.api.delete_work_session("x", "y"), lambda: env.api.done_task(None), lambda: env.api.reopen_task(None),
             lambda: env.api.set_self_rating(None, None), lambda: env.api.edit_task(None, {"title": "x"}), lambda: env.api.edit_task("x", "notadict")]
    for c in calls:
        r = c()
        assert isinstance(r, dict) and "ok" in r


def test_no_secret_reaches_the_page_through_the_new_calls(env):
    from app import cloud_sync
    env.api.done_task(env.a, 3, "plain")
    blob = json.dumps(env.api.get_done_tasks()) + env.api.get_snapshot()
    assert "private_key" not in blob and "gsk_" not in blob
