# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A11.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/strategy_officer.py lines 1-56
```python
"""
strategy_officer.py
--------------------
The "Chief Strategy Officer" ministry: sends the full matrix to Gemini
and asks for a blunt audit — Danger Zones, Growth Tasks, a daily battle
plan, and a call-out on procrastination patterns found in task history.
"""

from __future__ import annotations

from app import config, prompt_templates, prompt_use

try:
    from google import genai
    from google.genai import types
except ImportError:  # pragma: no cover - optional dependency
    genai = None
    types = None


class StrategyOfficerError(RuntimeError):
    pass


class StrategyOfficer:
    def __init__(self):
        self._client = None
        self.refresh()

    def refresh(self) -> None:
        """Rebuilds the Gemini client from the current settings (called when the key changes)."""
        self._client = None
        if config.is_gemini_configured() and genai is not None:
            self._client = genai.Client(api_key=config.GEMINI_API_KEY)

    @property
    def available(self) -> bool:
        return self._client is not None

    def run_audit(self, matrix_json: str) -> str:
        if not self._client:
            raise StrategyOfficerError(
                "GEMINI_API_KEY is not set (or the 'google-genai' package isn't "
                "installed). Add it in the SETTINGS tab to enable strategy audits."
            )
        try:
            prompt = prompt_use.text("audit")
        except prompt_templates.PromptTemplateError as e:
            raise StrategyOfficerError(f"The audit prompt file is unusable: {e}") from e
        full_query = f"{prompt}\n\nHERE IS MY CURRENT MATRIX DATA:\n{matrix_json}"
        response = self._client.models.generate_content(
            model=config.GEMINI_MODEL_ID,
            contents=full_query,
            config=types.GenerateContentConfig(temperature=0.7),
        )
        return response.text
```

## app/record_sync.py lines 1-166
```python
"""
record_sync.py
---------------
Phase 4E: keeps the owner's strategy audits and screen-scan answers in their own Firebase database.

* Controlled live by the "Keep audits and screen scans online" switch (`SYNC_AUDITS_SCANS`, on when never set since
  6C-3; a value already saved on this PC or in Firebase keeps winning). Off means nothing is queued or sent: audits and
  scans stay in memory only.
* Each finished audit goes to `ksm/audits/<UTC yyyymmddThhmmssZ>-<deviceId>` and each finished scan to `ksm/scans/<same shape>`,
  as text only: the question, the answer, the `time` (UTC, ending in `Z`), the `device` (and, for a scan, the monitor and model
  name). This is the Phase 6 layout (6C-1, firebase/DATA_LAYOUT.md). NEVER the screenshot or its preview,
  and never the task matrix that was sent to the audit (tasks have their own switch). Failed runs are not saved.
* Saved keys are removed from the text by the engine (`queue_record`) before anything is queued or written to the outbox.
* Only the audit and scan paths are flushed here, and the task and chat syncs flush only their own paths, so each
  switch controls its own data. A Firebase problem never reaches the audit or scan panel.
"""

from __future__ import annotations

import threading
from datetime import datetime
from typing import Callable, Optional

from app import chat_sync as chs
from app import cloud_sync, config
from app.logger import get_logger

log = get_logger(__name__)

MAX_TEXT = 40000        # one answer is cut to this many characters before it goes online
MAX_QUESTION = 2000
AUDIT_QUESTION = "Strategy audit of the task matrix"


class RecordSync:
    def __init__(
        self,
        engine: "cloud_sync.SyncEngine",
        switch: Optional[Callable[[], bool]] = None,
        background: bool = True,
        device_id: Optional[str] = None,
        now: Optional[Callable[[], datetime]] = None,
    ):
        self.engine = engine
        self._switch = switch or (lambda: bool(config.SYNC_AUDITS_SCANS))
        self._background = background
        self._device = chs._resolve_device(device_id)   # this installation's id, looked up once ("" = unusable: nothing is queued)
        self._now = now                                 # injectable clock (tests); None = the real UTC time
        self._lock = threading.Lock()
        self._last_when: Optional[datetime] = None
        self._run_lock = threading.Lock()
        self._running = False
        self._again = False
        self._error = ""

    # -- public ----------------------------------------------------------------------------
    def start(self) -> None:
        """Sends anything left in the outbox from last time (if the switch is on)."""
        if self._switch():
            self._kick()

    def record_audit(self, answer: str, question: str = AUDIT_QUESTION) -> bool:
        """Queues one finished audit. Returns True if it was queued. Never raises."""
        try:
            if not self._device or not self._switch() or not str(answer or "").strip():
                return False
            return self._queue(cloud_sync.AUDIT_ROOT,
                               {"question": str(question or "")[:MAX_QUESTION], "answer": str(answer)[:MAX_TEXT]})
        except Exception:  # noqa: BLE001
            log.exception("Could not record an audit for the online copy")
            return False

    def record_scan(self, question: str, answer: str, monitor=1, model: str = "") -> bool:
        """Queues one finished screen scan (text only, never the image). Never raises."""
        try:
            if not self._device or not self._switch() or not str(answer or "").strip():
                return False
            try:
                mon = int(monitor)
            except (TypeError, ValueError):
                mon = 1
            return self._queue(cloud_sync.SCAN_ROOT,
                               {"question": str(question or "")[:MAX_QUESTION], "answer": str(answer)[:MAX_TEXT],
                                "monitor": mon, "model": str(model or "")[:100]})
        except Exception:  # noqa: BLE001
            log.exception("Could not record a screen scan for the online copy")
            return False

    def sync_now(self) -> None:
        """Sends what is waiting right away (if the switch is on). Returns immediately; never raises."""
        try:
            if self._switch():
                self._kick()
        except Exception:  # noqa: BLE001
            log.exception("Could not start a send")

    def status(self) -> dict:
        on = bool(self._switch())
        pending = self.engine.pending_count(cloud_sync.AUDIT_ROOT + "/") + self.engine.pending_count(cloud_sync.SCAN_ROOT + "/")
        state = "off" if not on else ("pending" if pending else "synced")
        if on and pending and self._error:
            state = "offline"
        return {"state": state, "switch": on, "pending": pending, "last_error": self._error}

    # -- internals ---------------------------------------------------------------------------
    def _key(self) -> str:
        """`<UTC stamp>-<deviceId>`. Two records in the same second must not overwrite each other: the later stamp moves
        forward one second (the rules allow no other suffix)."""
        with self._lock:
            when = cloud_sync.unique_utc(self._last_when, self._now() if self._now else None)
            self._last_when = when
            return cloud_sync.record_key(when, self._device)

    def _queue(self, root: str, fields: dict) -> bool:
        record = dict(fields)
        record["time"] = cloud_sync.utc_iso(self._now() if self._now else None)
        record["device"] = self._device
        self.engine.enabled = True
        ok = self.engine.queue_record(f"{root}/{self._key()}", record)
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
            threading.Thread(target=self._loop, name="ksm-record-sync", daemon=True).start()
        else:
            self._loop()

    def _loop(self) -> None:
        try:
            while True:
                try:
                    if self._switch():
                        for root in (cloud_sync.AUDIT_ROOT, cloud_sync.SCAN_ROOT):
                            self.engine.flush(root + "/")
                        st = self.engine.status()
                        pending = (self.engine.pending_count(cloud_sync.AUDIT_ROOT + "/")
                                   + self.engine.pending_count(cloud_sync.SCAN_ROOT + "/"))
                        self._error = st.get("last_error", "") if pending else ""
                except Exception:  # noqa: BLE001
                    log.exception("Audit/scan sync step failed")
                with self._run_lock:
                    if not self._again:
                        self._running = False
                        return
                    self._again = False
        finally:
            with self._run_lock:
                self._running = False


def start_record_sync(engine: "cloud_sync.SyncEngine") -> Optional[RecordSync]:
    """Used by the app at start-up. Never raises."""
    try:
        sync = RecordSync(engine)
        sync.start()
        return sync
    except Exception:  # noqa: BLE001
        log.exception("Could not start the online copy of audits and scans")
        return None
```

## tests/test_record_sync.py lines 1-305
```python
"""Phase 4E: audit and screen-scan online copy, tested against an in-memory cloud. No network, no real Firebase."""
import json
from datetime import datetime, timezone
import time
from pathlib import Path

import pytest

from app import cloud_sync as cs
from app import config
from app import record_sync as rs
from app.chat_sync import ChatSync
from tests.taskhelpers import make_store
from app.gui.web_api import WebAPI
from app.record_sync import RecordSync
from app.screen_analyzer import ScanResult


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


class Env:
    def __init__(self, tmp_path, cloud=None, on=True, name="m", background=False, now=None, device_id=None):
        self.root = tmp_path / name
        self.root.mkdir(exist_ok=True)
        self.cloud = cloud or cs.MemoryCloud()
        self.on = on
        self.engine = cs.SyncEngine(self.cloud, state_path=self.root / "sync_state.json", clock=Clock())
        self.rec = RecordSync(self.engine, switch=lambda: self.on, background=background, now=now, device_id=device_id)

    def paths(self, root):
        return sorted(p for p in self.cloud.data if p.startswith(root + "/"))


@pytest.fixture
def env(tmp_path):
    return Env(tmp_path)


# ---- switch off ----------------------------------------------------------------------------------------
def test_switch_off_queues_and_sends_nothing(tmp_path):
    e = Env(tmp_path, on=False)
    assert e.rec.record_audit("answer") is False
    assert e.rec.record_scan("q", "answer") is False
    e.rec.start()
    assert e.cloud.calls == [] and e.engine.pending_count() == 0
    assert not (e.root / "sync_state.json").exists()
    assert e.rec.status()["state"] == "off"


# ---- saving ------------------------------------------------------------------------------------------------
def test_an_audit_is_saved_with_question_answer_and_time(env):
    assert env.rec.record_audit("Do these three things today.")
    (path,) = env.paths("ksm/audits")
    rec = env.cloud.data[path]
    assert set(rec) == {"question", "answer", "time", "device"}      # 6C-1: UTC time + device
    assert rec["answer"] == "Do these three things today." and rec["question"] == rec["question"].strip() != ""
    assert env.paths("ksm/scans") == []


def test_a_scan_is_saved_with_question_answer_monitor_model_and_time(env):
    assert env.rec.record_scan("What error is this?", "It is a 404.", monitor=2, model="gemini-x")
    (path,) = env.paths("ksm/scans")
    assert env.cloud.data[path] == {**env.cloud.data[path], "question": "What error is this?", "answer": "It is a 404.",
                                    "monitor": 2, "model": "gemini-x"}
    assert set(env.cloud.data[path]) == {"question", "answer", "monitor", "model", "time", "device"}
    assert env.paths("ksm/audits") == []


def test_empty_answers_are_ignored_and_long_text_is_cut(env):
    assert env.rec.record_audit("   ") is False and env.rec.record_scan("q", "") is False
    assert env.rec.record_scan("q" * 5000, "a" * 100000, monitor="bad")
    rec = env.cloud.data[env.paths("ksm/scans")[0]]
    assert len(rec["answer"]) == rs.MAX_TEXT and len(rec["question"]) == rs.MAX_QUESTION and rec["monitor"] == 1


def test_two_records_in_the_same_second_do_not_overwrite_each_other(tmp_path):
    e = Env(tmp_path, now=lambda: datetime(2099, 1, 1, tzinfo=timezone.utc))      # the clock stands still
    for i in range(3):
        e.rec.record_scan("q", f"a{i}")
    paths = e.paths("ksm/scans")
    assert len(paths) == 3
    assert [e.cloud.data[p]["answer"] for p in paths] == ["a0", "a1", "a2"]
    assert [p.split("/")[2][:16] for p in paths] == ["20990101T000000Z", "20990101T000001Z", "20990101T000002Z"]   # one second apart


def test_saved_keys_never_leave_the_machine_not_even_in_the_outbox_file(tmp_path):
    secret = "gsk_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789secret"
    config.SETTINGS.set("GROQ_API_KEY", secret)
    try:
        e = Env(tmp_path)
        e.cloud.online = False                            # keep it in the outbox so the file is written
        e.rec.record_scan("my key is " + secret, "the key " + secret + " is on screen")
        e.rec.record_audit("audit mentions " + secret)
        assert e.engine.pending_count() == 2
        assert secret not in (e.root / "sync_state.json").read_text(encoding="utf-8")
        e.cloud.online = True
        e.rec.start()
        assert secret not in json.dumps(e.cloud.data)
    finally:
        config.SETTINGS.delete("GROQ_API_KEY")


# ---- offline / separation --------------------------------------------------------------------------------------------
def test_offline_records_wait_and_are_sent_later(env):
    env.cloud.online = False
    env.rec.record_audit("one")
    env.rec.record_scan("q", "two")
    assert env.rec.status()["state"] in ("pending", "offline") and env.rec.status()["pending"] == 2
    assert env.paths("ksm/audits") == [] and env.paths("ksm/scans") == []
    env.cloud.online = True
    env.rec.start()
    assert len(env.paths("ksm/audits")) == 1 and len(env.paths("ksm/scans")) == 1
    assert env.rec.status()["state"] == "synced"


def test_outbox_survives_a_restart(tmp_path):
    e = Env(tmp_path)
    e.cloud.online = False
    e.rec.record_scan("q", "kept")
    e2 = Env(tmp_path, cloud=e.cloud, name="m")           # same folder = same outbox file
    e.cloud.online = True
    e2.rec.start()
    assert [e.cloud.data[p]["answer"] for p in e.paths("ksm/scans")] == ["kept"]


def test_this_sync_flushes_only_audits_and_scans(tmp_path):
    e = Env(tmp_path)
    e.engine.queue_record("ksm/chats/s1/m000000", {"role": "user", "text": "private", "time": "t"})
    e.engine.queue_record("ksm/tasks/t1", {"title": "x", "imp": 1, "urg": 1, "updated_at_ms": 1})
    e.rec.record_audit("a")
    assert e.paths("ksm/chats") == [] and e.paths("ksm/tasks") == []
    assert len(e.paths("ksm/audits")) == 1
    assert e.engine.pending_count("ksm/chats/") == 1 and e.engine.pending_count("ksm/tasks/") == 1


def test_chat_and_task_flush_leave_queued_audits_and_scans_alone(tmp_path):
    e = Env(tmp_path, on=True)
    e.cloud.online = False
    e.rec.record_audit("waiting")
    e.rec.record_scan("q", "waiting too")
    e.cloud.online = True
    chat = ChatSync(e.engine, switch=lambda: True, background=False)
    chat.record("user", "hello")
    assert len(e.paths("ksm/chats")) == 1
    assert e.paths("ksm/audits") == [] and e.paths("ksm/scans") == []
    assert e.engine.pending_count("ksm/audits/") == 1 and e.engine.pending_count("ksm/scans/") == 1


def test_a_cloud_failure_never_raises(tmp_path):
    e = Env(tmp_path)
    e.cloud.online = False
    assert e.rec.record_audit("a") is True                # queued locally, not an error
    assert "internet" in e.rec.status()["last_error"].lower() or e.rec.status()["pending"] == 1


# ---- the WebAPI hooks --------------------------------------------------------------------------------------------------
class FakeAssistant:
    available = False


class FakeOfficer:
    available = True

    def __init__(self, text="Battle plan", fail=False):
        self.text, self.fail, self.matrix = text, fail, None

    def run_audit(self, matrix_json):
        self.matrix = matrix_json
        if self.fail:
            raise RuntimeError("Gemini is down")
        return self.text


class FakeScreen:
    available = True

    def __init__(self, fail=False):
        self.fail = fail

    def problem(self):
        return ""

    def capture_screen(self, monitor):
        return object()

    def analyze(self, img, question, capture_s=0.0):
        if self.fail:
            raise RuntimeError("vision failed")
        return ScanResult(text="I see a login page", preview_b64="PREVIEWBYTES", orig_size=(1920, 1080),
                          sent_size=(960, 540), sent_bytes=2048, model="gemini-vision")


def make_api(tmp_path, rec, officer=None, screen=None):
    return WebAPI(make_store(tmp_path), FakeAssistant(), officer or FakeOfficer(),
                  screen or FakeScreen(), record_sync=rec)


def test_a_finished_audit_is_saved_but_the_task_matrix_is_not(tmp_path):
    e = Env(tmp_path)
    api = make_api(tmp_path, e.rec)
    api.add_task("Secret task title", 3, 3, "2026-10-28", "10:00:00")
    assert "Secret task title" in api._store.as_json()      # the matrix the audit reads really holds it
    api.start_audit()
    assert wait(lambda: len(e.paths("ksm/audits")) == 1)
    blob = json.dumps(e.cloud.data)
    assert "Battle plan" in blob and "Secret task title" not in blob


def test_a_failed_audit_is_not_saved(tmp_path):
    e = Env(tmp_path)
    api = make_api(tmp_path, e.rec, officer=FakeOfficer(fail=True))
    api.start_audit()
    assert wait(lambda: not api._audit_running)
    assert e.cloud.calls == [] and "[ERROR]" in json.loads(api.get_audit_status())["text"]


def test_a_finished_scan_is_saved_without_any_image(tmp_path):
    e = Env(tmp_path)
    api = make_api(tmp_path, e.rec)
    assert api.start_screen_scan(False, "What is on screen?", 1)["ok"]
    assert wait(lambda: len(e.paths("ksm/scans")) == 1)
    rec = e.cloud.data[e.paths("ksm/scans")[0]]
    assert rec["question"] == "What is on screen?" and rec["answer"] == "I see a login page"
    assert rec["model"] == "gemini-vision" and rec["monitor"] == 1
    blob = json.dumps(e.cloud.data) + (e.root / "sync_state.json").read_text(encoding="utf-8")
    assert "PREVIEWBYTES" not in blob and "preview" not in blob.lower() and "image" not in blob.lower()
    assert "2048" not in blob and "1920" not in blob            # no size/byte details of the picture either
    # the screen status page still shows the preview locally, as before
    assert json.loads(api.get_screen_status(0))["preview"] == "PREVIEWBYTES"


def test_a_failed_scan_is_not_saved(tmp_path):
    e = Env(tmp_path)
    api = make_api(tmp_path, e.rec, screen=FakeScreen(fail=True))
    api.start_screen_scan(False, "q", 1)
    assert wait(lambda: not api._scan["running"] and api._scan["scan_id"] == 1)
    assert e.cloud.calls == []


def test_switch_off_audit_and_scan_work_as_before_and_send_nothing(tmp_path):
    e = Env(tmp_path, on=False)
    api = make_api(tmp_path, e.rec)
    api.start_audit()
    api.start_screen_scan(False, "q", 1)
    assert wait(lambda: not api._audit_running and api._scan["scan_id"] == 1 and not api._scan["running"])
    assert json.loads(api.get_audit_status())["text"] == "Battle plan"
    assert json.loads(api.get_screen_status(0))["text"] == "I see a login page"
    assert e.cloud.calls == []


def test_no_record_sync_object_is_fine(tmp_path):
    api = make_api(tmp_path, None)
    api.start_audit()
    assert wait(lambda: not api._audit_running)
    assert json.loads(api.get_audit_status())["text"] == "Battle plan"


def test_a_crash_inside_the_record_sync_never_reaches_audit_or_scan(tmp_path):
    class Boom:
        def record_audit(self, *a, **k):
            raise RuntimeError("boom")

        record_scan = record_audit

    api = make_api(tmp_path, Boom())
    api.start_audit()
    api.start_screen_scan(False, "q", 1)
    assert wait(lambda: not api._audit_running and api._scan["scan_id"] == 1 and not api._scan["running"])
    assert json.loads(api.get_audit_status())["text"] == "Battle plan"
    assert json.loads(api.get_screen_status(0))["error"] == ""


def test_webapi_still_exposes_only_methods(tmp_path):
    api = make_api(tmp_path, Env(tmp_path).rec)
    public = [n for n in dir(api) if not n.startswith("_")]
    assert all(callable(getattr(api, n)) for n in public)


def test_start_record_sync_never_raises(monkeypatch):
    monkeypatch.setattr(rs, "RecordSync", lambda *a, **k: (_ for _ in ()).throw(RuntimeError("x")))
    assert rs.start_record_sync(None) is None


def test_rules_file_covers_audits_and_scans_and_stays_valid_json():
    rules = json.loads((Path(config.BASE_DIR) / "firebase" / "database.rules.json").read_text(encoding="utf-8"))
    for name in ("audits", "scans"):
        node = rules["rules"]["ksm"][name]["$id"]
        assert set(node) >= {".validate", "question", "answer", "time"}
    assert "image" not in json.dumps(rules["rules"]["ksm"]["scans"]).lower()
```

## app/gui/web_api.py lines 446-480
```python
    # -- strategy audit -------------------------------------------------------
    def start_audit(self) -> dict:
        if not self._officer.available or self._audit_running:
            return {"ok": False}
        self._audit_running = True
        log.info("Strategy audit started")
        threading.Thread(target=self._perform_audit, daemon=True).start()
        return {"ok": True}

    def _perform_audit(self) -> None:
        try:
            result = self._officer.run_audit(self._store.as_json())
            with self._audit_lock:
                self._audit_text = result
            self._record_audit(result)
        except Exception as e:  # noqa: BLE001
            log.exception("Strategy audit failed")
            with self._audit_lock:
                self._audit_text = f"[ERROR]: {self._redact(e)}"
        finally:
            self._audit_running = False

    def _record_audit(self, text: str) -> None:
        if self._record_sync is None:
            return
        try:
            self._record_sync.record_audit(text)
        except Exception:  # noqa: BLE001
            log.exception("Audit online copy failed")

    def _record_scan(self, question: str, text: str, monitor, model: str) -> None:
        if self._record_sync is None:
            return
        try:
            self._record_sync.record_scan(question, text, monitor, model)   # text only: the image is never passed on
```

## app/gui/webui/app.js lines 404-445
```python
  // ---- strategy tab ----------------------------------------------------------------
  var auditDisplay = document.getElementById("ksm-audit-display");
  var runAuditBtn = document.getElementById("ksm-run-audit");
  var lastAuditText = "";
  runAuditBtn.addEventListener("click", function () {
    if (!api) return;
    api.start_audit().then(function (res) {
      if (!res.ok) {
        api.get_audit_status().then(function (raw) {
          var data = JSON.parse(raw);
          if (!data.available) {
            auditDisplay.textContent = "GEMINI_API_KEY is not configured — set it in your .env file to enable audits.";
          } else if (data.running) {
            auditDisplay.textContent = "An audit is already running, please wait...";
          }
        });
        return;
      }
      runAuditBtn.disabled = true;
      runAuditBtn.textContent = "ANALYZING...";
      auditDisplay.textContent = "[SYSTEM]: Reading current matrix data...";
    });
  });
  function pollAudit() {
    if (!api) return;
    api.get_audit_status().then(function (raw) {
      var data = JSON.parse(raw);
      if (!data.available && !auditDisplay.textContent) {
        auditDisplay.textContent = "GEMINI_API_KEY is not configured — set it in your .env file to enable audits.";
      }
      if (data.text && data.text !== lastAuditText) {
        lastAuditText = data.text;
        auditDisplay.textContent = "--- AUDIT RESULT ---\n\n" + data.text;
      }
      runAuditBtn.disabled = data.running || !data.available;
      runAuditBtn.textContent = data.running ? "ANALYZING..." : "RUN FULL MATRIX AUDIT";
    });
  }

  // ---- mobile sync tab ---------------------------------------------------------------
  var bridgeLogEl = document.getElementById("ksm-bridge-log");
  var bridgeCount = 0;
```
