"""Phase 5F3 fixes: D-3 (the process must end when the window closes; a second copy is refused) and D-4 (a listener whose
thread died during an outage is noticed and replaced). Fake clouds and fake SDK objects only. Each test fails on the 5F2 code."""
import socket
import threading
import time
from types import SimpleNamespace

import pytest

from app import cloud_sync, config, config_sync, firebase_bridge, single_instance
from app import shared_settings as sh
from app.cloud_sync import CloudError, FirebaseCloudStore, ListenHandle, MemoryTreeCloud
from test_config_sync import cloud, rig, wait_for   # noqa: F401  (the `cloud` fixture)


# ---------------------------------------------------------------- D-3: closing never hangs
def test_closing_a_listener_on_a_silent_connection_returns_in_time():
    """The SDK's close() joins its thread, which never ends while the link is silent."""
    gate = threading.Event()
    h = ListenHandle(lambda: gate.wait(30), close_timeout=0.3)
    t0 = time.time()
    h.close()
    assert time.time() - t0 < 3 and h.closed
    gate.set()


def test_hub_stop_returns_even_when_the_listener_cannot_be_closed(tmp_path, cloud):
    a = rig(tmp_path, cloud, "a")
    gate = threading.Event()
    real_listen = cloud.listen
    cloud.listen = lambda p, f: ListenHandle(lambda: gate.wait(30), close_timeout=0.3) if real_listen(p, f) else None
    a.hub.start()
    t0 = time.time()
    a.hub.stop()
    assert time.time() - t0 < 3
    gate.set()


class FakeSdk:
    """db.reference(path).listen(cb) -> a registration with a real thread, like firebase_admin's."""
    def __init__(self):
        self.regs = []
        self.fail = False

    def reference(self, path, app=None):
        sdk = self

        class Ref:
            def listen(self, cb):
                if sdk.fail:
                    raise ConnectionError("offline")
                reg = SimpleNamespace(closed=False, release=threading.Event())
                reg._thread = threading.Thread(target=reg.release.wait, daemon=True)
                reg._thread.start()
                reg.close = lambda: (setattr(reg, "closed", True), reg.release.set())
                sdk.regs.append(reg)
                return reg
        return Ref()


@pytest.fixture
def sdk(monkeypatch):
    s = FakeSdk()
    monkeypatch.setattr(firebase_bridge, "db", s)
    monkeypatch.setattr(firebase_bridge, "firebase_admin", object())
    monkeypatch.setattr(firebase_bridge.firebase_app, "get_app", lambda: object())
    monkeypatch.setattr(config, "ENABLE_FIREBASE", True)
    monkeypatch.setattr(config, "FIREBASE_DATABASE_URL", "https://x")
    monkeypatch.setattr(config.FIREBASE_SERVICE_ACCOUNT_PATH.__class__, "exists", lambda self: True, raising=False)
    return s


def test_the_phone_listener_is_kept_and_closed_by_stop(sdk):
    b = firebase_bridge.FirebaseBridge(lambda t: None, watch_s=None)
    b.start()
    assert len(sdk.regs) == 1 and not sdk.regs[0].closed
    b.stop()
    sdk.regs[0]._thread.join(2)
    assert sdk.regs[0].closed and not sdk.regs[0]._thread.is_alive()      # nothing left to keep the process alive


def test_a_dead_phone_listener_is_replaced_and_the_tab_is_told(sdk):
    lines = []
    b = firebase_bridge.FirebaseBridge(lambda t: None, report=lines.append, watch_s=0.05)
    b.start()
    sdk.regs[0].release.set()                      # the SDK thread dies, as after a failed reconnect
    assert wait_for(lambda: len(sdk.regs) == 2)
    assert wait_for(lambda: any("back" in x for x in lines))
    assert any("Reconnecting" in x for x in lines)
    b.stop()


def test_a_phone_listener_that_cannot_reconnect_yet_keeps_trying(sdk):
    b = firebase_bridge.FirebaseBridge(lambda t: None, watch_s=0.05)
    b.start()
    sdk.fail = True
    sdk.regs[0].release.set()
    time.sleep(0.3)
    assert len(sdk.regs) == 1 and b.restarts >= 1          # still offline: no crash, no new listener yet
    sdk.fail = False
    assert wait_for(lambda: len(sdk.regs) == 2)            # network back: replaced
    b.stop()


# ---------------------------------------------------------------- D-4: dead config listener
class Killable:
    """Wraps MemoryTreeCloud.listen so a test can 'kill' the listener thread, like the SDK does silently."""
    def __init__(self, cloud):
        self.cloud, self.alive, self.opened = cloud, True, 0
        real = cloud.listen

        def listen(path, fn):
            flag = {"alive": True}
            inner = real(path, lambda tree: fn(tree) if flag["alive"] else None)    # a dead thread delivers nothing
            self.opened += 1
            self.last = flag
            return ListenHandle(inner.close, alive=lambda: flag["alive"])
        cloud.listen = listen


def test_firebase_listen_handle_reports_a_dead_sdk_thread():
    class Reg:
        def __init__(self):
            self._thread = threading.Thread(target=lambda: None)
            self._thread.start()
            self._thread.join()
        def close(self): pass
    store = FirebaseCloudStore(ref_factory=lambda p: SimpleNamespace(listen=lambda h: Reg()))
    assert store.listen("ksm/config", lambda t: None).alive is False


def test_a_dead_listener_is_replaced_and_what_was_missed_arrives(tmp_path, cloud):
    """T-17: an edit made in the console while the listener is dead must still reach the app."""
    k = Killable(cloud)
    a = rig(tmp_path, cloud, "a", retry_s=None)
    a.hub._watch_s = None
    a.hub.start()
    assert k.opened == 1 and a.hub.status()["listening"]
    k.last["alive"] = False                                       # the SDK thread died; the handle still looks open
    assert a.hub.status()["listening"] is False                   # the screens no longer claim it is live
    cloud.set(f"{sh.COMMON_ROOT}/USER_NAME", {"value": "FromConsole", "updated_at": 9, "updated_by": "x"})
    assert a.shared.store.get("USER_NAME") != "FromConsole"      # nothing arrived: the old code stays blind here
    a.hub._watch_tick()
    assert k.opened == 2
    assert wait_for(lambda: a.shared.store.get("USER_NAME") == "FromConsole")
    st = a.hub.status()
    assert st["listening"] and not st["reconnecting"] and st["attempts"] == 0


def test_while_the_network_is_still_down_the_user_sees_reconnecting_and_it_retries(tmp_path, cloud):
    k = Killable(cloud)
    a = rig(tmp_path, cloud, "a", retry_s=None)
    a.hub._watch_s = None
    a.hub.start()
    k.last["alive"] = False
    cloud.online = False
    a.hub._watch_tick()
    st = a.hub.status()
    assert st["reconnecting"] and st["attempts"] == 1 and not st["listening"] and st["last_error"]
    a.hub._watch_tick()                                            # nothing dead to replace: no second attempt counted
    assert a.hub.status()["attempts"] == 1
    cloud.online = True
    a.hub._kick()                                                  # what the retry timer does
    st = a.hub.status()
    assert st["listening"] and not st["reconnecting"] and st["last_error"] == ""


def test_the_watchdog_runs_by_itself_and_stops_with_the_hub(tmp_path, cloud):
    k = Killable(cloud)
    a = rig(tmp_path, cloud, "a", retry_s=None)
    a.hub._watch_s = 0.05
    a.hub.start()
    k.last["alive"] = False
    assert wait_for(lambda: k.opened == 2)
    a.hub.stop()
    n = k.opened
    time.sleep(0.2)
    assert k.opened == n and a.hub._watch_timer is None


def test_a_healthy_listener_is_left_alone(tmp_path, cloud):
    k = Killable(cloud)
    a = rig(tmp_path, cloud, "a", retry_s=None)
    a.hub._watch_s = None
    a.hub.start()
    for _ in range(3):
        a.hub._watch_tick()
    assert k.opened == 1


# ---------------------------------------------------------------- D-3: second copy refused, forced exit
def test_a_second_copy_is_refused():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.listen(1)                                    # "another copy" holds the port
    try:
        assert single_instance.acquire(port) is False
    finally:
        s.close()
    assert single_instance.acquire(port) is True   # the first copy gone: this one may run
    assert single_instance.acquire(port) is True   # idempotent
    single_instance.release()
    assert single_instance.acquire(port) is True
    single_instance.release()


def test_main_window_refuses_a_second_copy_and_ends_the_process_after_shutdown(monkeypatch):
    import inspect
    from app.gui import main_window
    src = inspect.getsource(main_window.run)
    assert src.index("single_instance.acquire()") < src.index("TaskStore()")
    assert src.index("_arm_force_exit()") < src.index("live_config.stop()") and "b.stop()" in src


def test_force_exit_fires_only_when_shutdown_hangs(monkeypatch):
    from app.gui import main_window
    exits = []
    monkeypatch.setattr(main_window.os, "_exit", lambda c: exits.append(c))
    monkeypatch.setattr(main_window.logging, "shutdown", lambda: None)
    main_window._arm_force_exit(0.1)
    assert wait_for(lambda: exits == [0])


def test_the_reconnect_notice_is_in_the_settings_screen():
    from pathlib import Path
    js = (Path(config.__file__).parent / "gui" / "webui" / "app.js").read_text(encoding="utf-8")
    assert "sh.hub.reconnecting" in js and "Reconnecting (try" in js
