"""Comprehensive unit tests for KSM_Fortify core business logic:
- Task CRUD (add, edit, delete, migrate)
- Importance & urgency classification + auto-escalation
- Matrix 3x3 quadrant assignment
- Deadline validation & invalid input handling
- Warp Days / Hours virtual clock calculations
- Task persistence across store restarts
"""

import json
import os
from datetime import datetime, timedelta

from app import config
from app.ai_assistant import AIAssistant
from app.cloud_sync import MemoryTreeCloud
from app.gui.web_api import WebAPI
from app.screen_analyzer import ScreenAnalyzer
from app.settings_store import FileBackend, SettingsStore
from app.strategy_officer import StrategyOfficer
from app.work_sessions import WorkSessions
from tests.taskhelpers import make_store


def _make_env(tmp_path):
    st = SettingsStore(
        directory=tmp_path / "cfg",
        dotenv_path=tmp_path / "proj.env",
        environ={},
        secret_backend=FileBackend(tmp_path / "cfg" / "secrets.json"),
    )
    config.reload(st)
    cloud = MemoryTreeCloud(clock=lambda: 0)
    store = make_store(tmp_path, cloud=cloud)
    work = WorkSessions(store, "d-fortify-test", beat_path=tmp_path / "beat.json")
    api = WebAPI(
        store,
        AIAssistant(),
        StrategyOfficer(),
        ScreenAnalyzer(),
        settings=st,
        work=work,
        start_ticker=False,
    )
    return api, store, cloud, st


def _future_dt(days=30, hours=0):
    dt = datetime.now() + timedelta(days=days, hours=hours)
    return dt.strftime("%Y-%m-%d"), dt.strftime("%H:%M:%S")


def _snap_tasks(api):
    return json.loads(api.get_snapshot())["tasks"]


def test_add_edit_delete_task_lifecycle(tmp_path):
    api, store, _, _ = _make_env(tmp_path)
    d, t = _future_dt(days=15)

    added = api.add_task("Architecture review", 3, 2, d, t, estimate_min=45)
    assert added["ok"] is True
    tasks = _snap_tasks(api)
    assert len(tasks) == 1
    tid = tasks[0]["id"]
    assert tasks[0]["imp"] == 3
    assert tasks[0]["urg"] == 2

    edited = api.edit_task(tid, {"title": "Architecture & security review", "estimate_min": 60, "note": "Check auth"})
    assert edited["ok"] is True
    assert edited["task"]["title"] == "Architecture & security review"
    assert edited["task"]["ext"]["plan"]["estimate_min"] == 60
    assert edited["task"]["ext"]["plan"]["note"] == "Check auth"

    deleted = api.delete_task(tid)
    assert deleted["ok"] is True
    assert store.all_tasks() == []


def test_matrix_quadrant_assignment_and_migration(tmp_path):
    api, _, _, _ = _make_env(tmp_path)
    d, t = _future_dt(days=20)
    res = api.add_task("Quadrant test", 1, 1, d, t)
    assert res["ok"] is True
    tid = _snap_tasks(api)[0]["id"]

    # Upward migrations across the 3x3 matrix succeed
    for imp, urg in ((1, 2), (2, 2), (2, 3), (3, 3)):
        mig = api.migrate_task(tid, imp, urg)
        assert mig["ok"] is True
        task = next(x for x in _snap_tasks(api) if x["id"] == tid)
        assert (task["imp"], task["urg"]) == (imp, urg)

    # Downward migration is rejected by the monotonicity rule
    down = api.migrate_task(tid, 1, 1)
    assert down["ok"] is False


def test_urgency_auto_escalation_thresholds(tmp_path):
    api, _, _, _ = _make_env(tmp_path)
    d_soon, t_soon = _future_dt(days=3)
    d_urgent, t_urgent = _future_dt(days=0, hours=6)

    assert api.add_task("Within 7 days", 2, 1, d_soon, t_soon)["ok"] is True
    assert api.add_task("Within 24 hours", 2, 1, d_urgent, t_urgent)["ok"] is True

    by_title = {x["title"]: x for x in _snap_tasks(api)}
    assert by_title["Within 7 days"]["urg"] >= 2
    assert by_title["Within 24 hours"]["urg"] == 3


def test_warp_days_hours_shifts_clock_and_urgency_without_persisting(tmp_path):
    api, _, cloud, _ = _make_env(tmp_path)
    d, t = _future_dt(days=10)
    assert api.add_task("Future deliverable", 3, 1, d, t)["ok"] is True
    tid = _snap_tasks(api)[0]["id"]

    # Warp forward 9 days -> < 24h left -> UI snapshot shows urgency 3
    warp_res = api.apply_warp(9, 12)
    assert warp_res["ok"] is True
    warped_task = next(x for x in _snap_tasks(api) if x["id"] == tid)
    assert warped_task["urg"] == 3

    # Cloud record must NOT have auto-escalation persisted while warp is active
    raw_rec = cloud.get(f"ksm/tasks/{tid}")
    assert raw_rec["urg"] == 1

    # Reset warp back to 0 -> urgency returns to 1
    assert api.apply_warp(0, 0)["ok"] is True
    reset_task = next(x for x in _snap_tasks(api) if x["id"] == tid)
    assert reset_task["urg"] == 1


def test_invalid_inputs_are_rejected_cleanly(tmp_path):
    api, _, _, _ = _make_env(tmp_path)
    d, t = _future_dt(days=10)

    assert api.add_task("", 2, 2, d, t)["ok"] is False
    assert api.add_task("   ", 2, 2, d, t)["ok"] is False
    assert api.add_task("Bad imp", 9, 2, d, t)["ok"] is False
    assert api.add_task("Bad urg", 2, 0, d, t)["ok"] is False
    assert api.add_task("Bad date", 2, 2, "2026-99-99", t)["ok"] is False
    assert api.add_task("Bad time", 2, 2, d, "99:99:99")["ok"] is False
    assert api.add_task("Bad est", 2, 2, d, t, estimate_min=-5)["ok"] is False
    assert api.migrate_task("nonexistent-id", 3, 3)["ok"] is False
    assert api.apply_warp("not-a-number", 0)["ok"] is False


def test_task_persistence_across_store_restart(tmp_path):
    api, store1, cloud, _ = _make_env(tmp_path)
    d, t = _future_dt(days=12)
    added = api.add_task("Persistent task", 3, 2, d, t, estimate_min=30)
    assert added["ok"] is True
    tid = _snap_tasks(api)[0]["id"]
    store1.sync_now()
    store1.stop()

    # Re-open a fresh TaskStore against the same cloud tree and cache directory
    store2 = make_store(tmp_path, cloud=cloud)
    tasks = store2.all_tasks()
    assert len(tasks) == 1
    assert tasks[0]["id"] == tid
    assert tasks[0]["title"] == "Persistent task"
    assert tasks[0]["ext"]["plan"]["estimate_min"] == 30
    store2.stop()


def test_web_server_auth_and_firebase_json_env(tmp_path, monkeypatch):
    import threading
    import urllib.error
    import urllib.request
    from http.server import ThreadingHTTPServer
    from app.gui.web_server import _prepare_firebase_env, make_handler

    # 1. FIREBASE_SERVICE_ACCOUNT_JSON materializes a 0600 file and sets path
    monkeypatch.delenv("FIREBASE_SERVICE_ACCOUNT_PATH", raising=False)
    monkeypatch.setenv("FIREBASE_SERVICE_ACCOUNT_JSON", '{"type":"service_account","project_id":"demo"}')
    _prepare_firebase_env()
    sa_path = os.environ.get("FIREBASE_SERVICE_ACCOUNT_PATH", "")
    assert sa_path and os.path.isfile(sa_path)

    # 2. HTTP server with KSM_ACCESS_PASSWORD enforces auth
    api, store, _, _ = _make_env(tmp_path)
    srv = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(api, access_password="secret-pass"))
    port = srv.server_address[1]
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    try:
        # /healthz is always open
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/healthz") as r:
            assert r.status == 200

        # Unauthenticated POST /api/get_snapshot -> 401
        req = urllib.request.Request(
            f"http://127.0.0.1:{port}/api/get_snapshot",
            data=b'{"args":[]}',
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            urllib.request.urlopen(req)
            assert False, "Expected 401"
        except urllib.error.HTTPError as e:
            assert e.code == 401

        # Authenticated via Bearer token -> 200
        req_auth = urllib.request.Request(
            f"http://127.0.0.1:{port}/api/get_snapshot",
            data=b'{"args":[]}',
            headers={"Content-Type": "application/json", "Authorization": "Bearer secret-pass"},
            method="POST",
        )
        with urllib.request.urlopen(req_auth) as r:
            assert r.status == 200
            body = json.loads(r.read().decode("utf-8"))
            assert body["ok"] is True

        # POST /api/login sets cookie
        login_req = urllib.request.Request(
            f"http://127.0.0.1:{port}/api/login",
            data=b'{"password":"secret-pass"}',
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(login_req) as r:
            assert r.status == 200
            assert "ksm_session=" in (r.headers.get("Set-Cookie") or "")
    finally:
        srv.shutdown()
        srv.server_close()
        store.stop()
