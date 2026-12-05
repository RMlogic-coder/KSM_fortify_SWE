# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A10.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/chat_sync.py lines 1-193
```python
"""
chat_sync.py
-------------
Phase 4D: keeps the owner's chat history in their own Firebase database, so the AI remembers earlier sessions.

* Controlled live by the "Keep chat history online" switch (`SYNC_CHAT`, on when never set since 6C-3; a value already saved
  on this PC or in Firebase keeps winning). Off means nothing is queued, sent or loaded: chat stays in memory only.
* Each user message and AI reply is queued (saved keys removed from the text first, by the engine) and sent by a
  background thread to `ksm/chats/<session>/<message>`. A Firebase problem never reaches the chat panel.
* A session is one run of the app, or the stretch after "Clear context", on one device. Its key is
  `<UTC yyyymmddThhmmssZ>-<deviceId>` and every message carries `role`, `text`, `time` (UTC, ending in `Z`) and `device`
  (6C-1, the Phase 6 layout in firebase/DATA_LAYOUT.md). Clearing writes a small marker so a cleared
  chat is not loaded back on the next start. The running session is never loaded back (it is already in memory).
* `load_recent()` reads the last few messages (across sessions and devices, newest session first, stopping at a marker) and
  returns them as the "User: ..." / "AI: ..." lines the assistant already uses.
* Only chat paths are flushed here, and only chat paths are flushed by the task sync, so each switch controls its own data.
"""

from __future__ import annotations

import threading
from datetime import datetime
from typing import Callable, Optional

from app import cloud_sync, config, settings_store
from app.logger import get_logger

log = get_logger(__name__)

LOAD_LAST = 20          # messages brought back when the app starts
MAX_TEXT = 20000        # one message is cut to this many characters before it goes online
_ROLES = ("user", "assistant")


class ChatSync:
    def __init__(
        self,
        engine: "cloud_sync.SyncEngine",
        switch: Optional[Callable[[], bool]] = None,
        background: bool = True,
        load_last: int = LOAD_LAST,
        device_id: Optional[str] = None,
        now: Optional[Callable[[], datetime]] = None,
    ):
        self.engine = engine
        self._switch = switch or (lambda: bool(config.SYNC_CHAT))
        self._background = background
        self.load_last = load_last
        self._device = _resolve_device(device_id)    # this installation's id, looked up once ("" = unusable: nothing is queued)
        self._now = now                              # injectable clock (tests); None = the real UTC time
        self._lock = threading.Lock()
        self._last_when: Optional[datetime] = None
        self._session = self._new_session_id()      # fixed up front so a history load can skip the running session
        self._n = 0
        self._run_lock = threading.Lock()
        self._running = False
        self._again = False
        self._error = ""

    # -- public ----------------------------------------------------------------------------
    def start(self) -> None:
        """Sends anything left in the outbox from last time (if the switch is on)."""
        if self._switch():
            self._kick()

    def record(self, role: str, text: str) -> bool:
        """Queues one chat message for upload. Returns True if it was queued. Never raises."""
        try:
            if role not in _ROLES or not self._device or not self._switch() or not str(text or "").strip():
                return False
            return self._queue(role, str(text)[:MAX_TEXT])
        except Exception:  # noqa: BLE001
            log.exception("Could not record a chat message for the online copy")
            return False

    def record_clear(self) -> bool:
        """Starts a new session that begins with a 'context cleared' marker. Never raises."""
        try:
            with self._lock:
                self._session, self._n = self._new_session_id(), 0
            if not self._device or not self._switch():
                return False
            return self._queue("marker", "context cleared")
        except Exception:  # noqa: BLE001
            log.exception("Could not record a cleared chat for the online copy")
            return False

    def load_recent(self) -> tuple:
        """([ 'User: ...', 'AI: ...' ], error). Empty when the switch is off. Never raises."""
        try:
            if not self._switch():
                return [], ""
            self.engine.enabled = True
            msgs, err = self.engine.fetch_recent_chat(self.load_last, exclude=self._session)
            lines = [("User: " if m["role"] == "user" else "AI: ") + m["text"] for m in msgs]
            if err:
                self._error = err
            return lines, err
        except Exception:  # noqa: BLE001
            log.exception("Could not load the chat history from the online copy")
            return [], "Could not load the chat history."

    def sync_now(self) -> None:
        """Sends what is waiting right away (if the switch is on). Returns immediately; never raises."""
        try:
            if self._switch():
                self._kick()
        except Exception:  # noqa: BLE001
            log.exception("Could not start a send")

    def status(self) -> dict:
        on = bool(self._switch())
        pending = self.engine.pending_count(cloud_sync.CHAT_ROOT + "/")
        state = "off" if not on else ("pending" if pending else "synced")
        if on and pending and self._error:
            state = "offline"
        return {"state": state, "switch": on, "pending": pending, "last_error": self._error}

    # -- internals ---------------------------------------------------------------------------
    def _new_session_id(self) -> str:
        """`<UTC stamp>-<deviceId>`. Two sessions in the same second stay in order: the later stamp moves forward one second
        (the rules allow no other suffix)."""
        when = cloud_sync.unique_utc(self._last_when, self._now() if self._now else None)
        self._last_when = when
        return cloud_sync.record_key(when, self._device or "d-00000000")

    def _queue(self, role: str, text: str) -> bool:
        with self._lock:
            path = f"{cloud_sync.CHAT_ROOT}/{self._session}/m{self._n:06d}"
            self._n += 1
        self.engine.enabled = True
        ok = self.engine.queue_record(path, {"role": role, "text": text,
                                             "time": cloud_sync.utc_iso(self._now() if self._now else None),
                                             "device": self._device})
        if ok:
            self._kick()
        return ok

    def _kick(self) -> None:
        with self._run_lock:
            if self._running:
                self._again = True
                return
            self._running = True
        if self._background:
            threading.Thread(target=self._loop, name="ksm-chat-sync", daemon=True).start()
        else:
            self._loop()

    def _loop(self) -> None:
        try:
            while True:
                try:
                    if self._switch():
                        st = self.engine.flush(cloud_sync.CHAT_ROOT + "/")
                        pending = self.engine.pending_count(cloud_sync.CHAT_ROOT + "/")
                        self._error = st.get("last_error", "") if pending else ""
                except Exception:  # noqa: BLE001
                    log.exception("Chat sync step failed")
                with self._run_lock:
                    if not self._again:
                        self._running = False
                        return
                    self._again = False
        finally:
            with self._run_lock:
                self._running = False


def _resolve_device(device_id: Optional[str]) -> str:
    """The device id to put on every record: the one given (tests) or this installation's. "" if neither is valid."""
    if isinstance(device_id, str) and cloud_sync.DEVICE_ID_RE.match(device_id):
        return device_id
    if device_id is not None:
        log.warning("Ignoring an invalid device id for the online copy of chat")
        return ""
    try:
        found = settings_store.device_identity().get("device_id", "")
    except Exception:  # noqa: BLE001
        log.exception("Could not read this device's id")
        return ""
    return found if cloud_sync.DEVICE_ID_RE.match(str(found)) else ""


def start_chat_sync(engine: "cloud_sync.SyncEngine") -> Optional[ChatSync]:
    """Used by the app at start-up. Never raises."""
    try:
        sync = ChatSync(engine)
        sync.start()
        return sync
    except Exception:  # noqa: BLE001
        log.exception("Could not start the online copy of chat")
        return None
```

## app/cloud_sync.py lines 497-578
```python
def valid_path(path: str) -> bool:
    """Only paths under ksm/ with plain key characters (Firebase forbids . # $ [ ] in keys)."""
    parts = str(path).split("/")
    return len(parts) >= 2 and parts[0] == ROOT and all(_SEGMENT.match(p) for p in parts)


def safe_key(text: str) -> str:
    """Turns '2026-10-27 06:13:00' (or any text) into a legal Firebase key."""
    key = re.sub(r"[^A-Za-z0-9_\-:@+~]", "_", str(text).strip())
    return key or "_"


def time_key(when: Optional[datetime] = None) -> str:
    """The Phase 4 key (LOCAL time, no device). Kept only so old records can still be read and old tests keep their meaning;
    new chat, audit and scan records use `record_key` (UTC + device id, Phase 6 layout)."""
    return safe_key((when or datetime.now()).strftime("%Y-%m-%d_%H:%M:%S"))


# ---- Phase 6 record keys (6C-1): UTC time + device id, exactly what firebase/database.rules.json accepts ---------------------
DEVICE_ID_RE = re.compile(r"^d-[0-9a-f]{8}$")
_NEW_KEY_RE = re.compile(r"^([0-9]{8}T[0-9]{6}Z)-(d-[0-9a-f]{8})$")


def utc_now() -> datetime:
    """The real time in UTC, cut to whole seconds (the record formats have no fractions)."""
    return datetime.now(timezone.utc).replace(microsecond=0)


def _as_utc(when: Optional[datetime]) -> datetime:
    if when is None:
        return utc_now()
    if when.tzinfo is None:                       # a naive time given here is taken as UTC (callers pass UTC)
        when = when.replace(tzinfo=timezone.utc)
    return when.astimezone(timezone.utc).replace(microsecond=0)


def utc_stamp(when: Optional[datetime] = None) -> str:
    """'20261102T093000Z' (UTC)."""
    return _as_utc(when).strftime("%Y%m%dT%H%M%SZ")


def utc_iso(when: Optional[datetime] = None) -> str:
    """'2026-11-02T09:30:00Z' (UTC): the `time` field of chat, audit and scan records."""
    return _as_utc(when).strftime("%Y-%m-%dT%H:%M:%SZ")


def record_key(when: Optional[datetime], device_id: str) -> str:
    """'<UTC yyyymmddThhmmssZ>-<deviceId>': the chat session key and the audit and scan key."""
    return f"{utc_stamp(when)}-{device_id}"


def unique_utc(last: Optional[datetime], now: Optional[datetime] = None) -> datetime:
    """The time to use for the next key of one kind on one device. The rules allow only stamp + device in a key (no '-01'
    suffix), so two keys in the same second are told apart by moving the later one forward by whole seconds."""
    when = _as_utc(now)
    if last is not None and when <= last:
        when = last + timedelta(seconds=1)
    return when


def session_sort_key(session_id: str) -> tuple:
    """Oldest first. Old Phase 4 keys (local time, no device) come before every new key; new keys sort by UTC stamp, then device."""
    m = _NEW_KEY_RE.match(str(session_id))
    return (1, m.group(1), m.group(2)) if m else (0, str(session_id), "")


def redact_values(value: Any) -> Any:
    """Removes every saved key from all text inside a value that is about to leave the machine."""
    if isinstance(value, str):
        return settings_store.redact_text(value)
    if isinstance(value, dict):
        return {k: redact_values(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [redact_values(v) for v in value]
    return value


# ----------------------------------------------------------------------------
# The engine
# ----------------------------------------------------------------------------


```

## tests/test_chat_sync.py lines 1-424
```python
"""Phase 4D: chat history online copy, tested against an in-memory cloud. No network, no real Firebase."""
import json
import threading
import time
from datetime import datetime, timezone

import pytest

from app import chat_sync as chs
from app import cloud_sync as cs
from app import config
from app.chat_sync import ChatSync
from tests.taskhelpers import make_store
from app.gui.web_api import WebAPI


def wait(cond, timeout=3.0):
    end = time.time() + timeout
    while time.time() < end:
        if cond():
            return True
        time.sleep(0.01)
    return False


class Clock:
    def __init__(self):
        self.t = 1_000_000

    def __call__(self):
        self.t += 10
        return self.t


LATER = lambda: datetime(2099, 1, 1, tzinfo=timezone.utc)      # a real restart is later than the first run  # noqa: E731


class Env:
    def __init__(self, tmp_path, cloud=None, on=True, name="m", background=False, load_last=20, now=None, device_id=None):
        self.root = tmp_path / name
        self.root.mkdir(exist_ok=True)
        self.cloud = cloud or cs.MemoryCloud()
        self.on = on
        self.engine = cs.SyncEngine(self.cloud, state_path=self.root / "sync_state.json", clock=Clock())
        self.chat = ChatSync(self.engine, switch=lambda: self.on, background=background, load_last=load_last,
                             now=now, device_id=device_id)

    def chat_paths(self):
        return sorted(p for p in self.cloud.data if p.startswith("ksm/chats/"))


@pytest.fixture
def env(tmp_path):
    return Env(tmp_path)


def seed(cloud, session, msgs, start=0):
    """Puts messages straight into a fake cloud: msgs = [(role, text)]."""
    for i, (role, text) in enumerate(msgs, start):
        cloud.data[f"ksm/chats/{session}/m{i:06d}"] = {"role": role, "text": text, "time": "2026-10-20 10:00:00"}


# ---- switch off -------------------------------------------------------------------------------------------

def test_switch_off_queues_sends_and_loads_nothing(tmp_path):
    e = Env(tmp_path, on=False)
    assert e.chat.record("user", "hello") is False
    assert e.chat.record_clear() is False
    assert e.chat.load_recent() == ([], "")
    e.chat.start()
    assert e.cloud.calls == [] and e.engine.pending_count() == 0
    assert not (e.root / "sync_state.json").exists()
    assert e.chat.status()["state"] == "off"


# ---- saving ---------------------------------------------------------------------------------------------------

def test_messages_go_to_one_session_in_order(env):
    assert env.chat.record("user", "first") and env.chat.record("assistant", "second") and env.chat.record("user", "third")
    paths = env.chat_paths()
    assert len(paths) == 3 and len({p.rsplit("/", 1)[0] for p in paths}) == 1
    assert [env.cloud.data[p]["text"] for p in paths] == ["first", "second", "third"]
    assert [env.cloud.data[p]["role"] for p in paths] == ["user", "assistant", "user"]
    assert all(set(env.cloud.data[p]) == {"role", "text", "time", "device"} for p in paths)      # 6C-1: UTC time + device
    assert all(cs.valid_path(p) for p in paths)
    assert env.chat.status()["state"] == "synced"


def test_saved_keys_never_leave_the_machine_not_even_in_the_outbox_file(env):
    secret = "gsk_" + "Qw1Er2Ty3Ui4Op5As6Df7"
    config.SETTINGS.set("GROQ_API_KEY", secret)
    try:
        env.cloud.online = False
        assert env.chat.record("user", f"my key is {secret}")
        assert secret not in (env.root / "sync_state.json").read_text(encoding="utf-8")
        env.cloud.online = True
        env.chat.start()
    finally:
        config.SETTINGS.delete("GROQ_API_KEY")
    assert secret not in json.dumps(env.cloud.data) and "***" in env.cloud.data[env.chat_paths()[0]]["text"]


def test_bad_roles_and_empty_text_are_ignored_and_long_text_is_cut(env):
    assert env.chat.record("system", "x") is False
    assert env.chat.record("user", "   ") is False
    assert env.chat.record("user", "a" * (chs.MAX_TEXT + 500))
    assert len(env.cloud.data[env.chat_paths()[0]]["text"]) == chs.MAX_TEXT


def test_offline_messages_wait_and_are_sent_later_in_order(env):
    env.cloud.online = False
    env.chat.record("user", "one")
    env.chat.record("assistant", "two")
    assert env.chat.status()["state"] == "offline" and env.chat.status()["pending"] == 2
    assert env.chat_paths() == []
    env.cloud.online = True
    env.chat.start()
    assert [env.cloud.data[p]["text"] for p in env.chat_paths()] == ["one", "two"]
    assert env.chat.status()["state"] == "synced"


def test_outbox_survives_a_restart(tmp_path):
    e = Env(tmp_path)
    e.cloud.online = False
    e.chat.record("user", "kept across restart")
    e2 = Env(tmp_path, cloud=e.cloud)           # same state file, new objects
    e.cloud.online = True
    e2.chat.start()
    assert [e.cloud.data[p]["text"] for p in e.chat_paths()] == ["kept across restart"]


def test_two_sessions_in_the_same_second_stay_distinct_and_ordered(env):
    env.chat.record("user", "a")
    env.chat.record_clear()
    env.chat.record("user", "b")
    env.chat.record_clear()
    env.chat.record("user", "c")
    sessions = sorted({p.split("/")[2] for p in env.chat_paths()})
    assert len(sessions) == 3 and sessions == sorted(sessions)


# ---- each switch controls only its own data --------------------------------------------------------------------

def test_chat_flush_does_not_send_audits_and_audit_flush_does_not_send_chat(tmp_path):
    e = Env(tmp_path)
    e.engine.enabled = True
    e.engine.queue_record("ksm/audits/a1", {"question": "q", "answer": "r"})
    e.cloud.online = False
    e.chat.record("user", "waiting chat")
    e.cloud.online = True
    e.engine.flush("ksm/audits/")
    assert "ksm/audits/a1" in e.cloud.data and e.chat_paths() == []
    e.engine.queue_record("ksm/audits/a2", {"question": "q2", "answer": "r2"})
    e.chat.start()
    assert len(e.chat_paths()) == 1 and "ksm/audits/a2" not in e.cloud.data       # the audit still waits
    assert e.engine.pending_count("ksm/audits/") == 1 and e.engine.pending_count("ksm/chats/") == 0


# ---- loading ------------------------------------------------------------------------------------------------------------

def test_load_returns_the_last_n_messages_across_sessions_oldest_first(tmp_path):
    e = Env(tmp_path, load_last=5)
    seed(e.cloud, "2026-10-20_10:00:00", [("user", "q1"), ("assistant", "a1"), ("user", "q2"), ("assistant", "a2")])
    seed(e.cloud, "2026-10-21_10:00:00", [("user", "q3"), ("assistant", "a3"), ("user", "q4")])
    lines, err = e.chat.load_recent()
    assert err == ""
    assert lines == ["User: q2", "AI: a2", "User: q3", "AI: a3", "User: q4"]


def test_load_reads_only_the_newest_sessions(tmp_path):
    e = Env(tmp_path, load_last=2)
    for d in range(1, 6):
        seed(e.cloud, f"2026-10-0{d}_10:00:00", [("user", f"q{d}"), ("assistant", f"a{d}")])
    e.cloud.calls.clear()
    lines, _ = e.chat.load_recent()
    assert lines == ["User: q5", "AI: a5"]
    gets = [c for c in e.cloud.calls if c[0] == "get"]
    assert len(gets) == 1                                   # older sessions were never downloaded


def test_a_cleared_chat_is_not_loaded_back(tmp_path):
    e = Env(tmp_path)
    seed(e.cloud, "2026-10-20_10:00:00", [("user", "old secret plan"), ("assistant", "old answer")])
    seed(e.cloud, "2026-10-21_10:00:00", [("marker", "context cleared"), ("user", "after clear"), ("assistant", "ok")])
    lines, _ = e.chat.load_recent()
    assert lines == ["User: after clear", "AI: ok"]
    seed(e.cloud, "2026-10-22_10:00:00", [("marker", "context cleared")])
    assert e.chat.load_recent() == ([], "")


def test_the_running_session_is_not_loaded_back(env):
    env.chat.record("user", "this run")
    seed(env.cloud, "2026-10-01_10:00:00", [("user", "earlier")])
    assert env.chat.load_recent()[0] == ["User: earlier"]


def test_load_ignores_malformed_records_and_removes_keys(tmp_path):
    e = Env(tmp_path)
    secret = "gsk_" + "Lm1Kn2Jo3Ip4Hq5Gr6"
    config.SETTINGS.set("GROQ_API_KEY", secret)
    try:
        e.cloud.data["ksm/chats/2026-10-01_10:00:00/m000000"] = {"role": "user", "text": f"has {secret}", "time": "t"}
        e.cloud.data["ksm/chats/2026-10-01_10:00:00/m000001"] = {"role": "alien", "text": "x"}
        e.cloud.data["ksm/chats/2026-10-01_10:00:00/m000002"] = {"role": "assistant", "text": 42}
        e.cloud.data["ksm/chats/2026-10-01_10:00:00/m000003"] = "junk"
        lines, err = e.chat.load_recent()
    finally:
        config.SETTINGS.delete("GROQ_API_KEY")
    assert err == "" and lines == ["User: has ***"]


def test_load_when_the_cloud_is_down_returns_nothing_and_does_not_raise(tmp_path):
    e = Env(tmp_path)
    e.cloud.online = False
    lines, err = e.chat.load_recent()
    assert lines == [] and "internet" in err.lower()


# ---- the chat window (WebAPI) -------------------------------------------------------------------------------------------------

class FakeAssistant:
    available = True

    def __init__(self):
        self.seen = []

    def chat(self, history, matrix_json):
        self.seen.append(list(history))
        return "reply to " + history[-1].split(": ", 1)[1]

    @staticmethod
    def reply_contains_trigger(reply):
        return False


class FakeScreen:
    available = False

    def problem(self):
        return "n/a"


class FakeOfficer:
    available = False


def make_api(tmp_path, chat=None, assistant=None):
    a = assistant or FakeAssistant()
    return WebAPI(make_store(tmp_path), a, FakeOfficer(), FakeScreen(), chat_sync=chat), a


def idle(api):
    return wait(lambda: not api._chat_busy)


def test_chat_messages_and_replies_are_saved_when_on(tmp_path):
    e = Env(tmp_path)
    api, _ = make_api(tmp_path, e.chat)
    api.send_chat("hello there")
    assert idle(api) and wait(lambda: len(e.chat_paths()) == 2)
    got = [(e.cloud.data[p]["role"], e.cloud.data[p]["text"]) for p in e.chat_paths()]
    assert got == [("user", "hello there"), ("assistant", "reply to hello there")]


def test_mobile_messages_are_saved_too(tmp_path):
    e = Env(tmp_path)
    api, _ = make_api(tmp_path, e.chat)
    api.receive_external_message("from the phone")
    assert idle(api) and wait(lambda: len(e.chat_paths()) == 2)
    assert e.cloud.data[e.chat_paths()[0]]["text"] == "from the phone"


def test_switch_off_chat_works_as_before_and_sends_nothing(tmp_path):
    e = Env(tmp_path, on=False)
    api, a = make_api(tmp_path, e.chat)
    api.send_chat("private")
    assert idle(api)
    assert e.cloud.calls == [] and a.seen[-1] == ["User: private"]
    assert any(m["text"].startswith("Hi") for m in api._chat_messages)


def test_no_chat_sync_object_is_fine(tmp_path):
    api, a = make_api(tmp_path, None)
    api.send_chat("hi")
    assert idle(api) and a.seen[-1] == ["User: hi"]
    api.clear_chat()


def test_history_from_earlier_sessions_reaches_the_ai(tmp_path):
    e = Env(tmp_path)
    seed(e.cloud, "2026-10-01_10:00:00", [("user", "my exam is on Friday"), ("assistant", "noted")])
    api, a = make_api(tmp_path, e.chat)
    assert wait(lambda: any("Loaded 2 earlier" in m["text"] for m in api._chat_messages))
    api.send_chat("when is it?")
    assert idle(api)
    assert a.seen[-1] == ["User: my exam is on Friday", "AI: noted", "User: when is it?"]


def test_an_earlier_session_is_not_duplicated_after_a_restart(tmp_path):
    e = Env(tmp_path)
    api, _ = make_api(tmp_path, e.chat)
    api.send_chat("one")
    assert idle(api) and wait(lambda: len(e.chat_paths()) == 2)
    e2 = Env(tmp_path, cloud=e.cloud, name="again", now=LATER)            # app restarted: new ChatSync, new session
    api2, a2 = make_api(tmp_path, e2.chat)
    assert wait(lambda: any("Loaded 2 earlier" in m["text"] for m in api2._chat_messages))
    api2.send_chat("two")
    assert idle(api2)
    assert a2.seen[-1] == ["User: one", "AI: reply to one", "User: two"]


def test_clear_context_starts_a_new_session_and_the_next_start_forgets_the_old_one(tmp_path):
    e = Env(tmp_path)
    api, _ = make_api(tmp_path, e.chat)
    api.send_chat("before clear")
    assert idle(api)
    api.clear_chat()
    api.send_chat("after clear")
    assert idle(api) and wait(lambda: len(e.chat_paths()) == 5)           # 2 + marker + 2
    sessions = sorted({p.split("/")[2] for p in e.chat_paths()})
    assert len(sessions) == 2
    marker = e.cloud.data[f"ksm/chats/{sessions[1]}/m000000"]
    assert marker["role"] == "marker"
    e2 = Env(tmp_path, cloud=e.cloud, name="again", now=LATER)
    api2, a2 = make_api(tmp_path, e2.chat)
    assert wait(lambda: any("Loaded 2 earlier" in m["text"] for m in api2._chat_messages))
    api2.send_chat("next")
    assert idle(api2)
    assert a2.seen[-1] == ["User: after clear", "AI: reply to after clear", "User: next"]


def test_clearing_while_the_history_is_loading_discards_the_load(tmp_path):
    e = Env(tmp_path)
    seed(e.cloud, "2026-10-01_10:00:00", [("user", "old"), ("assistant", "older")])
    gate = threading.Event()
    real = e.chat.load_recent

    def slow():
        gate.wait(5)
        return real()
    e.chat.load_recent = slow
    api, a = make_api(tmp_path, e.chat)
    api.clear_chat()                                  # before the load finishes
    gate.set()
    time.sleep(0.2)
    api.send_chat("fresh")
    assert idle(api)
    assert a.seen[-1] == ["User: fresh"]


def test_history_load_failure_never_breaks_the_chat(tmp_path):
    e = Env(tmp_path)
    e.cloud.online = False
    api, a = make_api(tmp_path, e.chat)
    api.send_chat("works offline")
    assert idle(api) and a.seen[-1] == ["User: works offline"]


def test_a_crash_inside_the_chat_sync_never_reaches_the_chat(tmp_path):
    class Broken:
        def record(self, *a):
            raise RuntimeError("boom")

        def record_clear(self):
            raise RuntimeError("boom")

        def load_recent(self):
            raise RuntimeError("boom")
    api, a = make_api(tmp_path, Broken())
    api.send_chat("still fine")
    assert idle(api) and a.seen[-1] == ["User: still fine"]
    assert api.clear_chat() == {"ok": True}


# ---- the cap -------------------------------------------------------------------------------------------------------------------

def test_session_history_is_capped_and_the_newest_lines_stay(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "CHAT_HISTORY_LIMIT", 6)
    api, a = make_api(tmp_path, None)
    for i in range(10):
        api.send_chat(f"msg {i}")
        assert idle(api)
    assert len(api._session_history) == 6
    assert api._session_history[-2:] == ["User: msg 9", "AI: reply to msg 9"]
    assert max(len(h) for h in a.seen) <= 6


def test_loaded_history_is_capped_too(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "CHAT_HISTORY_LIMIT", 4)
    e = Env(tmp_path)
    seed(e.cloud, "2026-10-01_10:00:00", [("user", f"q{i}") for i in range(10)])
    api, _ = make_api(tmp_path, e.chat)
    assert wait(lambda: any("Loaded" in m["text"] for m in api._chat_messages))
    assert api._session_history == ["User: q6", "User: q7", "User: q8", "User: q9"]


def test_webapi_still_exposes_only_methods(tmp_path):
    e = Env(tmp_path)
    api, _ = make_api(tmp_path, e.chat)
    public = [n for n in dir(api) if not n.startswith("_") and not callable(getattr(api, n))]
    assert public == []


# ---- start-up helpers -------------------------------------------------------------------------------------------------------------

def test_start_chat_sync_never_raises(monkeypatch):
    monkeypatch.setattr(chs, "ChatSync", lambda *a, **k: (_ for _ in ()).throw(RuntimeError("x")))
    assert chs.start_chat_sync(None) is None


def test_start_online_copy_shares_one_engine_and_never_raises(tmp_path, monkeypatch):
    from app.gui import main_window
    chat, rec = main_window.start_online_copy()
    assert chat is not None and rec is not None and chat.engine is rec.engine
    monkeypatch.setattr(cs, "engine_from_config", lambda *a, **k: (_ for _ in ()).throw(RuntimeError("x")))
    assert main_window.start_online_copy() == (None, None)


def test_rules_file_covers_chats_and_stays_valid_json():
    from pathlib import Path
    rules = json.loads((Path(config.BASE_DIR) / "firebase" / "database.rules.json").read_text(encoding="utf-8"))
    msg = rules["rules"]["ksm"]["chats"]["$session"]["$msg"]
    assert set(msg) >= {".validate", "role", "text", "time"}
    assert "marker" in msg["role"][".validate"]
```

## tests/test_record_shape.py lines 1-256
```python
"""6C-1: chat, audit and scan records use the Phase 6 shape (firebase/DATA_LAYOUT.md, "Phase 6 layout").

* key = `<UTC yyyymmddThhmmssZ>-<deviceId>`; every record carries `device` and a UTC `time` ending in `Z`
* two keys of one kind on one device in the same second are told apart by moving the later stamp forward (no `-01` suffix)
* history loads across devices and across old (Phase 4) and new keys
* every record the code writes passes the local copy of the Phase 6 rules (needs Node, like test_rules_v2.py).
  The real Firebase emulator has NOT been used for these writes.
"""
import re
import shutil
from datetime import datetime, timedelta, timezone

import pytest

from app import cloud_sync as cs
from app.chat_sync import ChatSync
from app.record_sync import RecordSync

DEV_A = "d-1a2b3c4d"
DEV_B = "d-9f8e7d6c"
KEY_RE = re.compile(r"^[0-9]{8}T[0-9]{6}Z-d-[0-9a-f]{8}$")
TIME_RE = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$")
T0 = datetime(2026, 11, 2, 9, 30, 0, tzinfo=timezone.utc)


def frozen(when=T0):
    return lambda: when


class Tick:
    def __init__(self):
        self.t = 1_000_000

    def __call__(self):
        self.t += 10
        return self.t


def engine(tmp_path, cloud, name="e"):
    root = tmp_path / name
    root.mkdir(exist_ok=True)
    return cs.SyncEngine(cloud, state_path=root / "sync_state.json", clock=Tick())


def chat(tmp_path, cloud, device=DEV_A, now=None, name="e", **kw):
    return ChatSync(engine(tmp_path, cloud, name), switch=lambda: True, background=False, device_id=device, now=now, **kw)


def rec(tmp_path, cloud, device=DEV_A, now=None, name="e"):
    return RecordSync(engine(tmp_path, cloud, name), switch=lambda: True, background=False, device_id=device, now=now)


# ---- the helpers --------------------------------------------------------------------------------------------

def test_utc_text_and_stamp_have_the_shape_the_rules_demand():
    assert cs.utc_iso(T0) == "2026-11-02T09:30:00Z" and cs.utc_stamp(T0) == "20261102T093000Z"
    assert cs.record_key(T0, DEV_A) == "20261102T093000Z-d-1a2b3c4d"
    assert TIME_RE.match(cs.utc_iso()) and KEY_RE.match(cs.record_key(None, DEV_A))


def test_a_time_with_another_zone_is_converted_and_a_naive_time_is_taken_as_utc():
    india = timezone(timedelta(hours=5, minutes=30))
    assert cs.utc_iso(datetime(2026, 11, 2, 15, 0, 0, tzinfo=india)) == "2026-11-02T09:30:00Z"
    assert cs.utc_iso(datetime(2026, 11, 2, 9, 30, 0)) == "2026-11-02T09:30:00Z"
    assert cs.utc_iso(T0.replace(microsecond=999999)) == "2026-11-02T09:30:00Z"      # no fractions


def test_unique_utc_moves_a_repeat_forward_one_second_and_leaves_a_later_time_alone():
    assert cs.unique_utc(None, T0) == T0
    assert cs.unique_utc(T0, T0) == T0 + timedelta(seconds=1)
    assert cs.unique_utc(T0 + timedelta(seconds=2), T0) == T0 + timedelta(seconds=3)       # the clock went back: still moves on
    assert cs.unique_utc(T0, T0 + timedelta(seconds=5)) == T0 + timedelta(seconds=5)


def test_old_keys_sort_before_new_keys_and_new_keys_sort_by_utc_stamp_then_device():
    keys = ["20261102T093000Z-d-9f8e7d6c", "2026-10-01_10:00:00", "20261102T093000Z-d-1a2b3c4d", "20261101T235959Z-d-9f8e7d6c",
            "2026-10-01_10:00:00-01"]
    assert sorted(keys, key=cs.session_sort_key) == ["2026-10-01_10:00:00", "2026-10-01_10:00:00-01", "20261101T235959Z-d-9f8e7d6c",
                                                     "20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c"]


# ---- chat ---------------------------------------------------------------------------------------------------------

def test_every_chat_message_has_a_utc_time_and_the_device_and_the_session_key_ends_with_it(tmp_path):
    cloud = cs.MemoryTreeCloud()
    c = chat(tmp_path, cloud, now=frozen())
    assert c.record("user", "hello") and c.record("assistant", "hi") and c.record_clear()
    sessions = cloud.get(cs.CHAT_ROOT)
    assert sorted(sessions) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093001Z-d-1a2b3c4d"]        # the clear is one second later
    first = sessions["20261102T093000Z-d-1a2b3c4d"]
    assert sorted(first) == ["m000000", "m000001"]
    for msg in list(first.values()) + list(sessions["20261102T093001Z-d-1a2b3c4d"].values()):
        assert set(msg) == {"role", "text", "time", "device"} and msg["device"] == DEV_A and TIME_RE.match(msg["time"])
    assert sessions["20261102T093001Z-d-1a2b3c4d"]["m000000"]["role"] == "marker"
    assert all(KEY_RE.match(k) and k.endswith(m["device"]) for k, s in sessions.items() for m in s.values())


def test_two_devices_at_the_same_second_get_different_sessions(tmp_path):
    cloud = cs.MemoryTreeCloud()
    a = chat(tmp_path, cloud, DEV_A, now=frozen(), name="a")
    b = chat(tmp_path, cloud, DEV_B, now=frozen(), name="b")
    a.record("user", "from A")
    b.record("user", "from B")
    assert sorted(cloud.get(cs.CHAT_ROOT)) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c"]


def test_clearing_three_times_in_one_second_gives_three_distinct_ordered_sessions(tmp_path):
    cloud = cs.MemoryTreeCloud()
    c = chat(tmp_path, cloud, now=frozen())
    for _ in range(3):
        assert c.record_clear()
    names = sorted(cloud.get(cs.CHAT_ROOT))
    assert names == ["20261102T093001Z-d-1a2b3c4d", "20261102T093002Z-d-1a2b3c4d", "20261102T093003Z-d-1a2b3c4d"]
    assert all(KEY_RE.match(n) for n in names)                       # no "-01" suffix: the rules would refuse it


def test_an_unusable_device_id_queues_and_sends_nothing(tmp_path):
    cloud = cs.MemoryTreeCloud()
    for bad in ("", "d-xyz", "D-1A2B3C4D", "d-1a2b3c4", "d-1a2b3c4d5"):
        c = chat(tmp_path, cloud, bad, now=frozen())
        assert c.record("user", "x") is False and c.record_clear() is False
        r = rec(tmp_path, cloud, bad, now=frozen())
        assert r.record_audit("answer") is False and r.record_scan("q", "answer") is False
    assert cloud.tree == {} and cloud.calls == []


def test_the_real_device_id_is_used_when_none_is_given(tmp_path):
    from app import settings_store
    cloud = cs.MemoryTreeCloud()
    c = ChatSync(engine(tmp_path, cloud), switch=lambda: True, background=False, now=frozen())     # the test config folder is a temp one
    c.record("user", "hi")
    (session,) = cloud.get(cs.CHAT_ROOT)
    assert session.endswith(settings_store.device_identity()["device_id"]) and KEY_RE.match(session)


def test_history_is_read_across_devices_and_across_old_and_new_keys_in_time_order(tmp_path):
    cloud = cs.MemoryTreeCloud()
    cloud.set(f"{cs.CHAT_ROOT}/2026-10-01_10:00:00/m000000", {"role": "user", "text": "old question", "time": "2026-10-01 10:00:00"})
    cloud.set(f"{cs.CHAT_ROOT}/2026-10-01_10:00:00/m000001", {"role": "assistant", "text": "old answer", "time": "2026-10-01 10:00:01"})
    a = chat(tmp_path, cloud, DEV_A, now=frozen(T0), name="a")
    b = chat(tmp_path, cloud, DEV_B, now=frozen(T0 + timedelta(minutes=5)), name="b")
    a.record("user", "A says hi")
    a.record("assistant", "A reply")
    b.record("user", "B says hi")
    c = chat(tmp_path, cloud, DEV_A, now=frozen(T0 + timedelta(hours=1)), name="c")                # this PC after a restart
    lines, err = c.load_recent()
    assert err == "" and lines == ["User: old question", "AI: old answer", "User: A says hi", "AI: A reply", "User: B says hi"]


def test_the_context_cleared_marker_still_stops_the_load_with_the_new_keys(tmp_path):
    cloud = cs.MemoryTreeCloud()
    a = chat(tmp_path, cloud, DEV_A, now=frozen(T0), name="a")
    a.record("user", "before the clear")
    a.record_clear()
    a.record("user", "after the clear")
    c = chat(tmp_path, cloud, DEV_A, now=frozen(T0 + timedelta(hours=1)), name="c")
    lines, _ = c.load_recent()
    assert lines == ["User: after the clear"]


def test_the_running_session_is_not_loaded_back(tmp_path):
    cloud = cs.MemoryTreeCloud()
    c = chat(tmp_path, cloud, now=frozen())
    c.record("user", "now")
    assert c.load_recent() == ([], "")


# ---- audits and scans ---------------------------------------------------------------------------------------------

def test_an_audit_and_a_scan_have_the_new_key_a_utc_time_and_the_device(tmp_path):
    cloud = cs.MemoryTreeCloud()
    r = rec(tmp_path, cloud, now=frozen())
    assert r.record_audit("Do these three things today.") and r.record_scan("What error?", "A 404.", monitor=2, model="gemini-x")
    (audit_key, audit), = cloud.get(cs.AUDIT_ROOT).items()
    (scan_key, scan), = cloud.get(cs.SCAN_ROOT).items()
    assert KEY_RE.match(audit_key) and KEY_RE.match(scan_key) and audit_key.endswith(DEV_A) and scan_key.endswith(DEV_A)
    assert set(audit) == {"question", "answer", "time", "device"} and set(scan) == {"question", "answer", "monitor", "model", "time", "device"}
    assert audit["device"] == scan["device"] == DEV_A and TIME_RE.match(audit["time"]) and TIME_RE.match(scan["time"])
    assert "image" not in scan and "screenshot" not in scan


def test_records_from_two_devices_do_not_overwrite_each_other(tmp_path):
    cloud = cs.MemoryTreeCloud()
    rec(tmp_path, cloud, DEV_A, now=frozen(), name="a").record_audit("from A")
    rec(tmp_path, cloud, DEV_B, now=frozen(), name="b").record_audit("from B")
    got = cloud.get(cs.AUDIT_ROOT)
    assert sorted(got) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c"]
    assert {v["answer"] for v in got.values()} == {"from A", "from B"}


def test_an_audit_and_a_scan_in_the_same_second_both_get_distinct_ordered_keys(tmp_path):
    cloud = cs.MemoryTreeCloud()
    r = rec(tmp_path, cloud, now=frozen())
    for i in range(3):
        r.record_audit(f"a{i}")
    assert sorted(cloud.get(cs.AUDIT_ROOT)) == ["20261102T093000Z-d-1a2b3c4d", "20261102T093001Z-d-1a2b3c4d", "20261102T093002Z-d-1a2b3c4d"]


# ---- every record passes the Phase 6 rules (local copy of the rules, Node) ---------------------------------------------------

needs_node = pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is needed for the local rules simulator")


def rules_cloud():
    from test_cloud_tasks import RulesCloud       # same fake as the 6B tests: checks each write against database.rules.json

    class RulesRecordCloud(RulesCloud):
        def set(self, path, value):
            if not self._rules_allow({path: value}):
                raise cs.CloudError("permission_denied")
            super().set(path, value)

    return RulesRecordCloud()


@needs_node
def test_every_chat_audit_and_scan_write_is_accepted_by_the_phase_6_rules(tmp_path):
    cloud = rules_cloud()
    c = chat(tmp_path, cloud, now=frozen())
    r = rec(tmp_path, cloud, now=frozen())
    assert c.record("user", "hello") and c.record("assistant", "hi there") and c.record_clear() and c.record("user", "after the clear")
    assert r.record_audit("Do these three things today.") and r.record_audit("A second audit in the same second.")
    assert r.record_scan("What error is this?", "It is a 404.", monitor=2, model="gemini-2.5-flash-lite")
    for part in (c, r):
        assert part.engine.pending_count() == 0, part.status()
    chat_denied = [d for d in cloud.denied if any(k.startswith(("ksm/chats", "ksm/audits", "ksm/scans")) for k in d[0])]
    assert chat_denied == [], chat_denied
    assert cloud.checked >= 8
    assert len(cloud.get(cs.CHAT_ROOT)) == 2 and len(cloud.get(cs.AUDIT_ROOT)) == 2 and len(cloud.get(cs.SCAN_ROOT)) == 1


@needs_node
def test_two_devices_writing_through_the_rules_both_pass(tmp_path):
    cloud = rules_cloud()
    chat(tmp_path, cloud, DEV_A, now=frozen(), name="a").record("user", "A")
    chat(tmp_path, cloud, DEV_B, now=frozen(), name="b").record("user", "B")
    rec(tmp_path, cloud, DEV_B, now=frozen(), name="b2").record_scan("q", "a", monitor=1, model="m")
    assert [d for d in cloud.denied if any(k.startswith(("ksm/chats", "ksm/audits", "ksm/scans")) for k in d[0])] == []
    assert len(cloud.get(cs.CHAT_ROOT)) == 2


@needs_node
def test_the_rules_check_here_is_not_vacuous_the_old_phase_4_shape_is_refused():
    cloud = rules_cloud()
    old_msg = {"role": "user", "text": "hi", "time": "2026-10-27 06:13:00"}                 # local time, no device
    with pytest.raises(cs.CloudError):
        cloud.set("ksm/chats/2026-10-27_06:13:00/m000000", old_msg)
    with pytest.raises(cs.CloudError):
        cloud.set("ksm/chats/20261102T093000Z-d-1a2b3c4d/m000000", old_msg)               # new key but old body
    with pytest.raises(cs.CloudError):                                                      # the device does not match the key
        cloud.set("ksm/audits/20261102T093000Z-d-1a2b3c4d",
                  {"question": "q", "answer": "a", "time": "2026-11-02T09:30:00Z", "device": DEV_B})
    with pytest.raises(cs.CloudError):                                                      # the old "-01" suffix
        cloud.set("ksm/audits/20261102T093000Z-d-1a2b3c4d-01",
                  {"question": "q", "answer": "a", "time": "2026-11-02T09:30:00Z", "device": DEV_A})
    assert len(cloud.denied) == 4 and cloud.get(cs.CHAT_ROOT) is None and cloud.get(cs.AUDIT_ROOT) is None
```
