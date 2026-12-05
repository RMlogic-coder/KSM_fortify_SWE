"""T005: the work-session engine (app/work_sessions.py) on a TaskStore over the in-memory Firebase tree, with a fake clock.
No threads, no network, no real time. The ticker and the shutdown hook are wired later (T007)."""
import json
from datetime import datetime, timedelta, timezone

import pytest

from app import task_ext, work_sessions as ws
from app.cloud_sync import MemoryTreeCloud
from app.work_sessions import WorkSessions
from tests.taskhelpers import make_store

T0 = 1793600000000
MIN = 60_000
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
    store = make_store(tmp_path, cloud=cloud)
    clock = Clock()
    eng = WorkSessions(store, DEV, clock=clock, beat_path=tmp_path / "work_beat.json")
    a = store.add_task("Task A", 2, 3, far())["id"]
    b = store.add_task("Task B", 1, 1, far())["id"]
    return type("E", (), dict(cloud=cloud, store=store, clock=clock, eng=eng, a=a, b=b, tmp=tmp_path))


def raw(env, tid):
    return env.cloud.get(f"{TASKS}/{tid}")


def sess(env, tid):
    return (raw(env, tid).get("ext") or {}).get("work", {}).get("sessions", {})


def lines(env, tid):
    return [h["line"] for _, h in sorted(raw(env, tid)["history"].items(), key=lambda kv: kv[1]["at_ms"])]


# ---- pure helpers ----------------------------------------------------------------------------------------

def test_checkin_schedule_is_15_45_90_150_210_and_then_60_apart():
    assert [ws.checkin_offset_ms(n) // MIN for n in range(7)] == [15, 45, 90, 150, 210, 270, 330]


def test_new_session_key_shape_and_order():
    k = ws.new_session_key(T0)
    assert len(k) == 19 and k.startswith("s1793600000000-") and all(c in "abcdefghijklmnopqrstuvwxyz0123456789" for c in k[-4:])
    assert ws.new_session_key(T0, lambda: 0.0).endswith("-aaaa")
    assert ws.new_session_key(T0 + 1, lambda: 0.0) > ws.new_session_key(T0, lambda: 0.99)      # later start sorts later
    assert task_ext.PART_RE.match(k)


IST = timezone(timedelta(hours=5, minutes=30))


def test_split_by_local_day_parts_add_up_and_cut_at_midnight():
    start = int(datetime(2026, 11, 8, 22, 0, tzinfo=IST).timestamp() * 1000)
    stop = int(datetime(2026, 11, 10, 1, 30, tzinfo=IST).timestamp() * 1000)
    parts = ws.split_by_local_day(start, stop, IST)
    assert [p[0] for p in parts] == ["2026-11-08", "2026-11-09", "2026-11-10"]
    assert parts[0][2] == int(datetime(2026, 11, 9, 0, 0, tzinfo=IST).timestamp() * 1000)
    assert sum(p[2] - p[1] for p in parts) == stop - start
    assert all(parts[i][2] == parts[i + 1][1] for i in range(2))
    assert ws.split_by_local_day(start, start + MIN, IST) == [("2026-11-08", start, start + MIN)]
    assert ws.split_by_local_day(stop, start, IST) == [] and ws.split_by_local_day(start, start, IST) == []
    # a session ending exactly at midnight stays on its day
    mid = int(datetime(2026, 11, 9, 0, 0, tzinfo=IST).timestamp() * 1000)
    assert [p[0] for p in ws.split_by_local_day(start, mid, IST)] == ["2026-11-08"]


def test_split_by_local_day_default_zone_adds_up():
    parts = ws.split_by_local_day(T0, T0 + 50 * 60 * MIN)
    assert sum(p[2] - p[1] for p in parts) == 50 * 60 * MIN and len(parts) >= 3


def test_length_text():
    assert ws.length_text(65 * MIN) == "1h 05m" and ws.length_text(45 * MIN) == "45m" and ws.length_text(10) == "0m"


# ---- start / stop ---------------------------------------------------------------------------------------------

def test_start_writes_a_running_session_without_stop_ms(env):
    res = env.eng.start(env.a)
    assert res["ok"] and res["start_ms"] == T0
    (key, s), = sess(env, env.a).items()
    assert key == res["session_key"] and key.startswith("s1793600000000-")
    assert s == {"start_ms": T0, "src": "timer", "imp": 2, "urg": 3, "dev": DEV}
    assert "stop_ms" not in s
    assert raw(env, env.a)["ext"]["work"]["v"] == 1
    assert lines(env, env.a)[-1] == "Work session started"
    run = env.eng.running()
    assert run["task_id"] == env.a and run["title"] == "Task A" and run["elapsed_ms"] == 0 and run["checkin_due"] is False
    assert json.loads((env.tmp / "work_beat.json").read_text())["key"] == key        # heartbeat written at start


def test_start_again_on_the_same_task_is_a_noop(env):
    first = env.eng.start(env.a)
    again = env.eng.start(env.a)
    assert again["ok"] and again.get("already") and len(sess(env, env.a)) == 1 and again["session_key"] == first["session_key"]


def test_starting_b_stops_a_at_the_same_millisecond(env):
    env.eng.start(env.a)
    env.clock.advance(7 * MIN)
    res = env.eng.start(env.b)
    assert res["ok"] and res["stopped_task_id"] == env.a
    (sa,), (sb,) = sess(env, env.a).values(), sess(env, env.b).values()
    assert sa["stop_ms"] == T0 + 7 * MIN == sb["start_ms"] and sa["src"] == "timer"
    assert lines(env, env.a)[-1] == "Work session stopped (7m)"
    assert env.eng.running()["task_id"] == env.b


def test_start_refused_for_done_deleted_missing_and_while_warped(env):
    env.store.set_done(env.b)
    d = env.store.add_task("Del", 1, 1, far())["id"]
    env.store.delete_task(d)
    for tid in (env.b, d, "nope"):
        res = env.eng.start(tid)
        assert res["ok"] is False and res["error"]
    assert env.eng.running() is None
    env.store.set_time_warp(days=1)
    assert env.store.warped
    res = env.eng.start(env.a)
    assert not res["ok"] and "time warp" in res["error"]
    assert sess(env, env.a) == {}


def test_start_refused_when_a_newer_app_wrote_the_work_module(env):
    env.cloud.update(f"{TASKS}/{env.a}", {"ext/work/v": 2, "ext/work/sessions/sx/start_ms": 1})
    env.store.sync_now()
    res = env.eng.start(env.a)
    assert not res["ok"] and "update the app" in res["error"].lower()
    assert not env.eng.add_session(env.a, T0 - 20 * MIN, T0 - 10 * MIN)["ok"]
    assert raw(env, env.a)["ext"]["work"] == {"v": 2, "sessions": {"sx": {"start_ms": 1}}}


def test_stop_writes_stop_ms_and_the_history_line_with_the_length(env):
    env.eng.start(env.a)
    env.clock.advance(65 * MIN)
    res = env.eng.stop(env.a)
    assert res["ok"] and res["length_ms"] == 65 * MIN
    (s,) = sess(env, env.a).values()
    assert s["stop_ms"] == T0 + 65 * MIN and s["src"] == "timer"
    assert lines(env, env.a)[-1] == "Work session stopped (1h 05m)"
    assert env.eng.running() is None and not (env.tmp / "work_beat.json").exists()
    assert not env.eng.stop()["ok"]                                  # nothing running: a clean refusal


def test_stop_of_a_different_task_is_refused(env):
    env.eng.start(env.a)
    assert not env.eng.stop(env.b)["ok"] and env.eng.running() is not None


def test_stop_all_stops_the_running_session_and_is_quiet_when_idle(env):
    assert env.eng.stop_all() == {"ok": True, "stopped": False}
    env.eng.start(env.a)
    env.clock.advance(3 * MIN)
    res = env.eng.stop_all()
    assert res["ok"] and res["stopped"]
    assert list(sess(env, env.a).values())[0]["stop_ms"] == T0 + 3 * MIN


def test_offline_stop_is_queued_and_replays(env):
    env.eng.start(env.a)
    env.cloud.online = False
    env.clock.advance(5 * MIN)
    assert env.eng.stop_all()["stopped"]
    assert env.store.pending_count() >= 1
    env.cloud.online = True
    env.store._ops.flush()
    assert list(sess(env, env.a).values())[0]["stop_ms"] == T0 + 5 * MIN


def test_total_ms_sums_closed_and_the_running_session(env):
    env.eng.start(env.a)
    env.clock.advance(10 * MIN)
    env.eng.stop()
    env.clock.advance(5 * MIN)
    env.eng.start(env.a)
    env.clock.advance(4 * MIN)
    assert env.eng.total_ms(env.a) == 14 * MIN
    assert env.eng.total_ms(env.a, until_ms=env.clock() + MIN) == 15 * MIN
    assert env.eng.total_ms(env.b) == 0 and env.eng.total_ms("nope") == 0
    assert [s["running"] for s in env.eng.sessions_of(env.a)] == [False, True]


# ---- check-ins and tick ----------------------------------------------------------------------------------------------

def test_checkin_is_raised_at_15_minutes_and_keep_going_schedules_the_next(env):
    env.eng.start(env.a)
    env.clock.advance(14 * MIN)
    assert env.eng.tick()["checkin_due"] is False
    env.clock.advance(MIN)
    assert env.eng.tick()["checkin_due"] is True
    run = env.eng.running()
    assert run["checkin_due"] and run["checkin_deadline_ms"] == env.clock() + 2 * MIN
    assert env.eng.answer_checkin(True) == {"ok": True, "stopped": False}
    assert env.eng.running()["checkin_due"] is False
    env.clock.advance(29 * MIN)                                   # 44 minutes in: not yet (next is at 45)
    assert env.eng.tick()["checkin_due"] is False
    env.clock.advance(MIN)
    assert env.eng.tick()["checkin_due"] is True
    env.eng.answer_checkin(True)
    env.clock.advance(44 * MIN)                                   # 89
    assert env.eng.tick()["checkin_due"] is False
    env.clock.advance(MIN)
    assert env.eng.tick()["checkin_due"] is True                  # 90


def test_no_answer_within_two_minutes_stops_at_the_moment_the_prompt_appeared(env):
    env.eng.start(env.a)
    env.clock.advance(15 * MIN)
    env.eng.tick()                                                # prompt appears here
    prompt_at = env.clock()
    env.clock.advance(119_000)
    assert env.eng.tick()["running"] is True                      # still waiting
    env.clock.advance(1_000)
    res = env.eng.tick()
    assert res["ok"] and res["running"] is False and res["auto_stopped"]
    (s,) = sess(env, env.a).values()
    assert s["stop_ms"] == prompt_at == T0 + 15 * MIN and s["src"] == "auto"
    assert "automatically" in lines(env, env.a)[-1] and "no answer" in lines(env, env.a)[-1]
    assert env.eng.running() is None


def test_stop_now_in_the_checkin_stops_with_src_timer(env):
    env.eng.start(env.a)
    env.clock.advance(15 * MIN)
    env.eng.tick()
    env.clock.advance(30_000)
    res = env.eng.answer_checkin(False)
    assert res["ok"] and res["stopped"]
    (s,) = sess(env, env.a).values()
    assert s["stop_ms"] == env.clock() and s["src"] == "timer"
    assert not env.eng.answer_checkin(True)["ok"]                 # no prompt any more


def test_tick_writes_the_heartbeat_at_most_every_30_seconds(env):
    env.eng.start(env.a)
    beat = env.tmp / "work_beat.json"
    env.clock.advance(10_000)
    env.eng.tick()
    assert json.loads(beat.read_text())["beat_ms"] == T0
    env.clock.advance(20_000)
    env.eng.tick()
    assert json.loads(beat.read_text())["beat_ms"] == T0 + 30_000
    assert env.eng.tick()["ok"] and WorkSessions(env.store, DEV, clock=env.clock, beat_path=env.tmp / "x.json").tick() == {"ok": True, "running": False}


def test_tick_stops_when_the_task_is_done_or_deleted_elsewhere(env):
    env.eng.start(env.a)
    env.clock.advance(5 * MIN)
    env.cloud.update(f"{TASKS}/{env.a}", {"done": True, "done_at": env.clock(), "updated_at": 1})      # another device
    env.store.sync_now()
    res = env.eng.tick()
    assert res["auto_stopped"] and env.eng.running() is None
    (s,) = sess(env, env.a).values()
    assert s["stop_ms"] == env.clock() and s["src"] == "auto" and "done" in lines(env, env.a)[-1]
    env.eng.start(env.b)
    env.clock.advance(MIN)
    env.cloud.update(f"{TASKS}/{env.b}", {"deleted": True, "updated_at": 1})
    env.store.sync_now()
    res = env.eng.tick()
    assert res["auto_stopped"] and env.eng.running() is None
    (sb,) = sess(env, env.b).values()
    assert sb["stop_ms"] == env.clock() and sb["src"] == "auto"           # an ext write on a deleted task is accepted (D021)
    assert raw(env, env.b)["deleted"] is True


# ---- crash recovery ----------------------------------------------------------------------------------------------------------

def test_orphan_on_this_device_is_closed_at_the_last_heartbeat_with_src_auto(env):
    env.eng.start(env.a)
    env.clock.advance(31_000)
    env.eng.tick()                                                # heartbeat at T0 + 31 s
    env.clock.advance(20 * MIN)                                   # the app dies; much later it starts again
    fresh = WorkSessions(env.store, DEV, clock=env.clock, beat_path=env.tmp / "work_beat.json")
    res = fresh.recover_orphans()
    assert res["ok"] and len(res["closed"]) == 1
    (s,) = sess(env, env.a).values()
    assert s["stop_ms"] == T0 + 31_000 and s["src"] == "auto"
    assert "unexpectedly" in lines(env, env.a)[-1]
    assert fresh.running() is None and fresh.recover_orphans()["closed"] == []


def test_orphan_without_a_heartbeat_is_closed_at_its_own_start(env):
    env.eng.start(env.a)
    (env.tmp / "work_beat.json").unlink()
    env.clock.advance(10 * MIN)
    WorkSessions(env.store, DEV, clock=env.clock, beat_path=env.tmp / "work_beat.json").recover_orphans()
    (s,) = sess(env, env.a).values()
    assert s["stop_ms"] == s["start_ms"] == T0


def test_orphan_of_another_device_is_left_alone(env):
    env.cloud.update(f"{TASKS}/{env.a}", {"ext/work/v": 1, f"ext/work/sessions/s{T0:013d}-zzzz": {"start_ms": T0, "src": "timer", "dev": "d-11223344"}})
    env.store.sync_now()
    env.clock.advance(5 * MIN)
    res = WorkSessions(env.store, DEV, clock=env.clock, beat_path=env.tmp / "work_beat.json").recover_orphans()
    assert res["closed"] == []
    assert "stop_ms" not in sess(env, env.a)[f"s{T0:013d}-zzzz"]


def test_recovery_does_not_touch_the_session_running_now(env):
    env.eng.start(env.a)
    assert env.eng.recover_orphans()["closed"] == []
    assert "stop_ms" not in list(sess(env, env.a).values())[0]


# ---- manual sessions -----------------------------------------------------------------------------------------------------------

def test_add_session_writes_one_history_line_and_src_manual(env):
    env.clock.advance(5 * 60 * MIN)
    start, stop = env.clock() - 3 * 60 * MIN, env.clock() - 2 * 60 * MIN
    res = env.eng.add_session(env.a, start, stop)
    assert res["ok"]
    (s,) = sess(env, env.a).values()
    assert s == {"start_ms": start, "stop_ms": stop, "src": "manual", "imp": 2, "urg": 3, "dev": DEV}
    assert lines(env, env.a)[-1].startswith("Work session added by hand (") and len(lines(env, env.a)) == 2
    assert env.eng.total_ms(env.a) == 60 * MIN


def test_add_session_validation(env):
    env.clock.advance(100 * 60 * MIN)
    now = env.clock()
    cases = [(now - 10 * MIN, now - 20 * MIN), (now - 10 * MIN, now - 10 * MIN),            # start not before stop
             (now - 5 * MIN, now + MIN),                                                     # future stop
             (now - 26 * 60 * MIN, now - 60 * MIN),                                          # 25 h: over the limit
             ("x", now), (None, now), (True, now), (-5, 10)]
    before = json.dumps(raw(env, env.a), sort_keys=True)
    for start, stop in cases:
        res = env.eng.add_session(env.a, start, stop)
        assert res["ok"] is False and res["error"], (start, stop)
    assert json.dumps(raw(env, env.a), sort_keys=True) == before
    assert env.eng.add_session(env.a, now - 24 * 60 * MIN, now)["ok"]                      # exactly 24 h is fine


def test_overlap_with_any_task_including_a_running_session_is_refused(env):
    env.clock.advance(100 * 60 * MIN)
    now = env.clock()
    assert env.eng.add_session(env.a, now - 60 * MIN, now - 30 * MIN)["ok"]
    assert not env.eng.add_session(env.b, now - 45 * MIN, now - 20 * MIN)["ok"]              # other task, overlaps
    assert not env.eng.add_session(env.a, now - 50 * MIN, now - 40 * MIN)["ok"]              # same task, inside
    assert env.eng.add_session(env.b, now - 30 * MIN, now - 20 * MIN)["ok"]                  # touching edges is fine
    env.eng.start(env.a)                                                                      # running from `now`
    env.clock.advance(10 * MIN)
    assert not env.eng.add_session(env.b, now + 2 * MIN, now + 5 * MIN)["ok"]                # inside the running session
    assert not env.eng.add_session(env.b, now - 5 * MIN, now + 2 * MIN)["ok"]
    assert "overlap" in env.eng.add_session(env.b, now + 2 * MIN, now + 5 * MIN)["error"].lower()


def test_edit_session_changes_times_marks_edited_and_checks_overlap(env):
    env.clock.advance(100 * 60 * MIN)
    now = env.clock()
    key = env.eng.add_session(env.a, now - 120 * MIN, now - 100 * MIN)["session_key"]
    other = env.eng.add_session(env.b, now - 90 * MIN, now - 80 * MIN)["session_key"]
    assert not env.eng.edit_session(env.a, key, now - 120 * MIN, now - 85 * MIN)["ok"]       # runs into B's session
    assert env.eng.edit_session(env.a, key, now - 130 * MIN, now - 95 * MIN)["ok"]           # may overlap its own old time
    s = sess(env, env.a)[key]
    assert (s["start_ms"], s["stop_ms"], s["src"]) == (now - 130 * MIN, now - 95 * MIN, "edited")
    assert lines(env, env.a)[-1].startswith("Work session edited (")
    assert not env.eng.edit_session(env.a, key, now - 5 * MIN, now + MIN)["ok"]              # future stop
    assert not env.eng.edit_session(env.a, "s0000000000000-nope", now - 5 * MIN, now - MIN)["ok"]
    assert not env.eng.edit_session(env.b, key, now - 5 * MIN, now - MIN)["ok"]              # key belongs to A
    assert other in sess(env, env.b)


def test_delete_session_and_running_sessions_cannot_be_edited_or_deleted(env):
    env.clock.advance(100 * 60 * MIN)
    now = env.clock()
    key = env.eng.add_session(env.a, now - 60 * MIN, now - 50 * MIN)["session_key"]
    assert env.eng.delete_session(env.a, key)["ok"] and sess(env, env.a) == {}
    assert lines(env, env.a)[-1].startswith("Work session deleted (")
    assert not env.eng.delete_session(env.a, key)["ok"]
    run_key = env.eng.start(env.a)["session_key"]
    assert not env.eng.delete_session(env.a, run_key)["ok"] and not env.eng.edit_session(env.a, run_key, now - 5, now)["ok"]
    assert run_key in sess(env, env.a)


def test_manual_sessions_on_a_done_task_are_allowed_but_not_on_deleted_or_missing(env):
    env.clock.advance(100 * 60 * MIN)
    now = env.clock()
    env.store.set_done(env.a)
    assert env.eng.add_session(env.a, now - 60 * MIN, now - 50 * MIN)["ok"]
    d = env.store.add_task("Del", 1, 1, far())["id"]
    env.store.delete_task(d)
    assert not env.eng.add_session(d, now - 20 * MIN, now - 10 * MIN)["ok"]
    assert not env.eng.add_session("nope", now - 20 * MIN, now - 10 * MIN)["ok"]


def test_malformed_sessions_are_skipped_and_unknown_modules_survive(env):
    env.cloud.update(f"{TASKS}/{env.a}", {"ext/work/v": 1, "ext/work/sessions/sbad/start_ms": "x", "ext/work/sessions/sbad2/stop_ms": 5,
                                          "ext/future_model/v": 4, "ext/future_model/x": 1})
    env.store.sync_now()
    assert env.eng.sessions_of(env.a) == []
    env.eng.start(env.a)
    env.clock.advance(MIN)
    env.eng.stop()
    assert raw(env, env.a)["ext"]["future_model"] == {"v": 4, "x": 1}


def test_public_methods_never_raise(env):
    class Broken:
        warped = False

        def get_task(self, *_):
            raise RuntimeError("boom")

        def every_task(self):
            raise RuntimeError("boom")

        def set_ext(self, *a, **k):
            raise RuntimeError("boom")
    e = WorkSessions(Broken(), DEV, clock=env.clock, beat_path=env.tmp / "b.json")
    for call in (lambda: e.start("x"), lambda: e.stop(), lambda: e.stop_all(), lambda: e.tick(), lambda: e.answer_checkin(True),
                 lambda: e.recover_orphans(), lambda: e.add_session("x", 1, 2), lambda: e.edit_session("x", "k", 1, 2),
                 lambda: e.delete_session("x", "k")):
        res = call()
        assert isinstance(res, dict) and "ok" in res
