# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A09.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/ai_assistant.py lines 1-212
```python
"""
ai_assistant.py
----------------
The "General_Helper" ministry: a conversational assistant (Groq / Llama)
that chats naturally, notices when the user describes a new goal, and
then runs a stricter second pass to translate that goal into a
structured task (title / importance / urgency / deadline).

This module has no GUI or socket code in it — it is a plain Python
class you can call from the chat tab, from the Firebase bridge, or
from tests.
"""

from __future__ import annotations

import re
from dataclasses import dataclass
from datetime import datetime
from typing import Optional

from app import config, prompt_templates, prompt_use
from app.logger import get_logger
from app.prompt_templates import TASK_TRIGGER_PHRASE  # noqa: F401  (re-exported: other modules and tests import it from here)

log = get_logger(__name__)

TIME_FMT = "%Y-%m-%d %H:%M:%S"

try:
    from groq import Groq
except ImportError:  # pragma: no cover - optional dependency
    Groq = None

# TASK_TRIGGER_PHRASE ("task addtion initiated", misspelled on purpose) is defined once in
# app/prompt_templates.py and re-exported here; the prompts write {TRIGGER_PHRASE}.


@dataclass
class ParsedTask:
    title: str
    importance: int
    urgency: int
    expected_at: str  # 'YYYY-MM-DD HH:MM:SS'
    reasoning: str = ""


class AIAssistantError(RuntimeError):
    pass


class AIAssistant:
    def __init__(self):
        self._client = None
        self.refresh()

    def refresh(self) -> None:
        """Rebuilds the Groq client from the current settings (called when the key changes)."""
        self._client = None
        if config.is_groq_configured() and Groq is not None:
            self._client = Groq(api_key=config.GROQ_API_KEY)

    @property
    def available(self) -> bool:
        return self._client is not None

    def _require_client(self):
        if not self._client:
            raise AIAssistantError(
                "GROQ_API_KEY is not set (or the 'groq' package isn't installed). "
                "Add it in the SETTINGS tab to enable the AI assistant."
            )
        return self._client

    @staticmethod
    def _shipped_prompt(role: str) -> str:
        """The default prompt for a role (blocks joined, placeholders not yet filled).
        A missing or damaged prompt file gives an empty prompt and a log line, as before."""
        try:
            return prompt_templates.shipped_text(role)
        except prompt_templates.PromptTemplateError as e:
            log.error("Prompt for %s unavailable: %s", role, e)
            return ""

    @staticmethod
    def _prompt(role: str) -> str:
        """The finished prompt of a role (placeholders filled) from the prompt library: the online prompt when Firebase
        prompts are on and loaded, else the last saved copy, else the shipped text. Memory only, never waits for the network.
        A damaged shipped file gives an empty prompt and a log line, as before."""
        try:
            return prompt_use.text(role)
        except prompt_templates.PromptTemplateError as e:
            log.error("Prompt for %s unavailable: %s", role, e)
            return ""

    @staticmethod
    def render_prompt(text: str) -> str:
        """Fills {USER_NAME}, {ASSISTANT_NAME}, {USER_PROFILE} and {TRIGGER_PHRASE}.
        Only these exact tokens are replaced, so other braces in a prompt are safe."""
        return prompt_templates.fill(text)

    # -- Phase 1: general conversation ---------------------------------------
    def chat(self, session_history: list[str], matrix_json: str) -> str:
        """Takes the running conversation (list of 'User: ...' / 'AI: ...'
        strings) plus the current matrix JSON, returns the assistant's reply."""
        client = self._require_client()
        persona = self._prompt("chat")
        messages = [
            {
                "role": "system",
                "content": f"{persona}\n\n[CURRENT_MATRIX_DATA]\n{matrix_json or '[]'}",
            },
            {
                "role": "user",
                "content": "Full Conversation History:\n" + "\n".join(session_history),
            },
        ]
        completion = client.chat.completions.create(model=config.GROQ_MODEL_ID, messages=messages)
        return completion.choices[0].message.content

    @staticmethod
    def reply_contains_trigger(reply: str) -> bool:
        return TASK_TRIGGER_PHRASE in reply.lower()

    # -- Phase 2: strict task extraction --------------------------------------
    def validate_and_extract(self, full_session_context: str, matrix_json: str) -> str:
        """Runs the low-temperature validation pass and returns the model's
        raw structured-text output (still needs parse_tasks() to turn it
        into task dicts)."""
        client = self._require_client()
        instructions = self._prompt("task_extraction")
        now = datetime.now()
        payload = f"""{instructions}

[LIVE SYSTEM INFO]
current date :- {now.strftime('%Y-%m-%d')}
current time :- {now.strftime('%H:%M:%S')}

[EXISTING MATRIX TASKS]
{matrix_json or "No tasks in matrix."}

{{FULL_SESSION_CONTEXT: "{full_session_context}"}}
"""
        response = client.chat.completions.create(
            model=config.GROQ_MODEL_ID,
            messages=[{"role": "user", "content": payload}],
            temperature=0.1,
        )
        return response.choices[0].message.content

    @staticmethod
    def _clean(value: str) -> str:
        """Strips whitespace and the [ ] / quotes a model sometimes echoes from the format template."""
        return value.strip().strip("[]\"'").strip()

    @staticmethod
    def _normalize_expected(date_str: str, time_str: str) -> Optional[str]:
        """Returns 'YYYY-MM-DD HH:MM:SS' or None if the date/time is not valid.
        Accepts HH:MM as well as HH:MM:SS."""
        date_str = AIAssistant._clean(date_str)
        time_str = AIAssistant._clean(time_str)
        if re.fullmatch(r"\d{1,2}:\d{2}", time_str):
            time_str += ":00"
        candidate = f"{date_str} {time_str}"
        try:
            datetime.strptime(candidate, TIME_FMT)
        except ValueError:
            return None
        return candidate

    @staticmethod
    def parse_tasks(structured_text: str) -> list[ParsedTask]:
        """Parses one or more 'task :- ...' blocks out of the model's
        structured output. Skips/ignores malformed blocks instead of
        raising, so one bad block doesn't lose the others."""
        if "duplicate_detected" in structured_text.lower():
            return []

        blocks = re.split(r"(?=task\s?:-)", structured_text, flags=re.IGNORECASE)
        parsed: list[ParsedTask] = []

        for block in blocks:
            if not re.match(r"\s*task\s?:-", block, re.IGNORECASE):
                continue
            try:
                title = AIAssistant._clean(re.search(r"task\s?:-[ \t]*(.*)", block, re.IGNORECASE).group(1))
                imp = int(re.search(r"importance\s*:-\s*\[?\s*(\d+)", block, re.IGNORECASE).group(1))
                urg = int(re.search(r"urgency\s*:-\s*\[?\s*(\d+)", block, re.IGNORECASE).group(1))
                e_date = re.search(r"expected completion date\s*:-[ \t]*(.*)", block, re.IGNORECASE).group(1)
                e_time = re.search(r"expected completion time\s*:-[ \t]*(.*)", block, re.IGNORECASE).group(1)
                reasoning_match = re.search(r"reasoning\s*:-[ \t]*(.*)", block, re.IGNORECASE)
                reasoning = reasoning_match.group(1).strip() if reasoning_match else ""
            except (AttributeError, ValueError):
                log.warning("Skipping malformed task block: %r", block[:120])
                continue

            expected_at = AIAssistant._normalize_expected(e_date, e_time)
            if not title or expected_at is None:
                log.warning("Skipping task block with empty title or invalid date/time: %r", block[:120])
                continue

            # Clamp to the valid 1-3 scale defensively.
            parsed.append(
                ParsedTask(
                    title=title,
                    importance=min(3, max(1, imp)),
                    urgency=min(3, max(1, urg)),
                    expected_at=expected_at,
                    reasoning=reasoning,
                )
            )

        return parsed
```

## app/gui/web_api.py lines 293-366
```python
    def send_chat(self, text: str) -> dict:
        text = (text or "").strip()
        if not text or not self._assistant.available or self._chat_busy:
            return {"ok": False}
        log.info("Chat message received (%d chars)", len(text))
        with self._chat_lock:
            self._chat_messages.append({"role": "user", "text": f"You: {text}"})
            self._chat_busy = True
        threading.Thread(target=self._run_chat_workflow, args=(text,), daemon=True).start()
        return {"ok": True}

    def set_reply_sink(self, sink) -> None:
        """Called from Python: sink(text) delivers an AI reply back to the phone."""
        self._reply_sink = sink

    def receive_external_message(self, text: str) -> None:
        """Entry point for messages coming from the Firebase bridge (mobile app).
        Never blocks the caller's thread. If the chat is busy the message is
        queued and runs, in order, when the current one finishes."""
        if not self._assistant.available:
            self.bridge_log("[ERROR] AI is not configured (GROQ_API_KEY); mobile message was not processed.")
            return
        with self._chat_lock:
            if self._chat_busy:
                self._pending_external.append(text)
                queued = len(self._pending_external)
            else:
                queued = 0
                self._chat_busy = True
                self._chat_messages.append({"role": "system", "text": "Incoming message from mobile app..."})
        if queued:
            self.bridge_log(f"Chat is busy; mobile message queued ({queued} waiting).")
            return
        threading.Thread(target=self._run_chat_workflow, args=(text, True), daemon=True).start()

    def _run_chat_workflow(self, user_text: str, external: bool = False) -> None:
        try:
            self._session_history.append(f"User: {user_text}")
            self._chat_record("user", user_text)
            self._trim_history()
            reply = self._assistant.chat(self._session_history, self._store.as_json())
            self._session_history.append(f"AI: {reply}")
            self._chat_record("assistant", reply)
            self._trim_history()
            with self._chat_lock:
                self._chat_messages.append({"role": "assistant", "text": f"{config.ASSISTANT_NAME}: {reply}"})

            if self._assistant.reply_contains_trigger(reply):
                with self._chat_lock:
                    self._chat_messages.append({"role": "system", "text": "Running strategic validation..."})
                self._run_task_validation()

            if external and self._reply_sink is not None:
                try:
                    self._reply_sink(reply)
                except Exception:  # noqa: BLE001
                    log.exception("Could not send reply to the phone")
        except Exception as e:  # noqa: BLE001 - surface any backend error to the chat panel
            log.exception("Chat workflow failed")
            with self._chat_lock:
                self._chat_messages.append({"role": "system", "text": f"AI error: {self._redact(e)}"})
        finally:
            next_text = None
            with self._chat_lock:
                if self._pending_external:
                    next_text = self._pending_external.pop(0)   # stay busy: hand over to the next one
                    self._chat_messages.append({"role": "system", "text": "Incoming message from mobile app..."})
                else:
                    self._chat_busy = False
            if next_text is not None:
                threading.Thread(target=self._run_chat_workflow, args=(next_text, True), daemon=True).start()

    def _trim_history(self) -> None:
        """Keeps the conversation sent to the AI to the newest CHAT_HISTORY_LIMIT lines, so a long chat does not grow forever."""
```

## app/gui/web_api.py lines 424-440
```python
                self._chat_messages.append({"role": "system", "text": f"Validation error: {e}"})

    def get_chat_updates(self, since=0) -> str:
        with self._chat_lock:
            since = max(0, int(since))
            messages = self._chat_messages[since:]
            total = len(self._chat_messages)
            busy = self._chat_busy
        return json.dumps({"messages": messages, "count": total, "busy": busy})

    def clear_chat(self) -> dict:
        with self._chat_lock:
            self._session_history = []
            self._history_epoch += 1
            self._chat_messages.append({"role": "system", "text": "Context cleared: starting a fresh session."})
        if self._chat_sync is not None:
            try:
```

## app/gui/webui/app.js lines 364-405
```python
  // ---- chat tab ------------------------------------------------------------------
  var chatDisplay = document.getElementById("ksm-chat-display");
  var chatCount = 0;
  var chatSending = false;

  function scrollChatToEnd() { chatDisplay.scrollTop = chatDisplay.scrollHeight; }

  function appendChatMessage(msg) {
    var p = el("p", "ksm-msg " + msg.role, msg.text);
    chatDisplay.appendChild(p);
    scrollChatToEnd();
  }

  function pollChat() {
    if (!api) return;
    api.get_chat_updates(chatCount).then(function (raw) {
      var data = JSON.parse(raw);
      data.messages.forEach(appendChatMessage);
      chatCount = data.count;
      chatSending = data.busy;
      document.getElementById("ksm-chat-send").disabled = chatSending;
      document.getElementById("ksm-chat-entry").disabled = chatSending;
    });
  }

  function sendChat() {
    var input = document.getElementById("ksm-chat-entry");
    var text = input.value.trim();
    if (!text || chatSending) return;
    input.value = "";
    api.send_chat(text);
  }
  document.getElementById("ksm-chat-send").addEventListener("click", sendChat);
  document.getElementById("ksm-chat-entry").addEventListener("keydown", function (ev) {
    if (ev.key === "Enter") sendChat();
  });
  document.getElementById("ksm-clear-chat").addEventListener("click", function () {
    api.clear_chat();
  });

  // ---- strategy tab ----------------------------------------------------------------
  var auditDisplay = document.getElementById("ksm-audit-display");
```

## tests/test_prompts_and_parser.py lines 1-207
```python
"""Phase 2C: prompt files are clean and configurable; parse_tasks survives realistic model output."""
import re
import time
from types import SimpleNamespace

import pytest

from app import config, prompt_templates
from app.ai_assistant import TASK_TRIGGER_PHRASE, AIAssistant
from tests.taskhelpers import make_store
from app.gui.web_api import WebAPI

PROMPTS = sorted(config.PROMPTS_DIR.glob("*.txt"))


# ---------------------------------------------------------------- prompt files
def test_prompt_files_exist():
    assert len(PROMPTS) == 4   # chat, task extraction, strategy audit, screen scan (audit moved out of the code in Phase 5A)


@pytest.mark.parametrize("path", PROMPTS, ids=lambda p: p.name)
def test_no_citation_artifacts(path):
    assert "[cite" not in path.read_text(encoding="utf-8")


@pytest.mark.parametrize("path", PROMPTS, ids=lambda p: p.name)
def test_no_hardcoded_person_or_semester(path):
    text = path.read_text(encoding="utf-8")
    assert "Hrishikesh" not in text
    assert "1st Year" not in text and "1st-year" not in text
    assert "Sem 2" not in text


def test_text_prompts_use_placeholders():
    helper = config.GENERAL_HELPER_PROMPT_FILE.read_text(encoding="utf-8")
    task = config.TASK_TRANSLATION_PROMPT_FILE.read_text(encoding="utf-8")
    assert "{USER_NAME}" in helper and "{ASSISTANT_NAME}" in helper
    assert "{USER_NAME}" in task


def test_trigger_phrase_matches_prompt_exactly():
    # The phrase is misspelled on purpose; code and prompt must agree character for character.
    # Checked on the FINISHED prompt (blocks joined, {TRIGGER_PHRASE} filled in), which is what the model sees.
    helper = prompt_templates.fill(prompt_templates.shipped_text("chat"))
    assert TASK_TRIGGER_PHRASE in helper
    assert helper.count(TASK_TRIGGER_PHRASE) >= 2


def test_render_prompt_fills_only_known_tokens(monkeypatch):
    monkeypatch.setattr(config, "USER_NAME", "Asha")
    monkeypatch.setattr(config, "ASSISTANT_NAME", "Bot")
    monkeypatch.setattr(config, "USER_PROFILE", "a nurse")
    out = AIAssistant.render_prompt("{ASSISTANT_NAME} helps {USER_NAME}, {USER_PROFILE}. {FULL_SESSION_CONTEXT} [x]")
    assert out == "Bot helps Asha, a nurse. {FULL_SESSION_CONTEXT} [x]"


class FakeGroq:
    def __init__(self, replies):
        self.replies = list(replies)
        self.calls = []
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))

    def _create(self, **kw):
        self.calls.append(kw)
        text = self.replies.pop(0)
        return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=text))])


def _assistant(replies, monkeypatch=None):
    a = AIAssistant()
    a._client = FakeGroq(replies)
    return a


def test_chat_system_prompt_is_rendered_with_configured_names(monkeypatch):
    monkeypatch.setattr(config, "USER_NAME", "Asha")
    monkeypatch.setattr(config, "ASSISTANT_NAME", "Bot")
    a = _assistant(["hi"])
    a.chat(["User: hello"], "[]")
    system = a._client.calls[0]["messages"][0]["content"]
    assert "Asha" in system and "Bot" in system
    assert "{USER_NAME}" not in system and "{ASSISTANT_NAME}" not in system
    assert "Hrishikesh" not in system and "[cite" not in system


def test_extraction_prompt_is_rendered_with_configured_names(monkeypatch):
    monkeypatch.setattr(config, "USER_NAME", "Asha")
    a = _assistant(["whatever"])
    a.validate_and_extract("User: x", "[]")
    payload = a._client.calls[0]["messages"][0]["content"]
    assert "Asha" in payload and "{USER_NAME}" not in payload
    assert "[cite" not in payload and "current date :-" in payload


# ---------------------------------------------------------------- parse_tasks
GOOD = """task :- Finish maths assignment
importance :- 3
urgency :- 2
current data :- 2026-10-26
current time :- 09:00:00
expected completion date :- 2026-10-30
expected completion time :- 18:00:00
reasoning :- Academic and due this week."""


def test_parse_single_valid_block():
    [t] = AIAssistant.parse_tasks(GOOD)
    assert (t.title, t.importance, t.urgency) == ("Finish maths assignment", 3, 2)
    assert t.expected_at == "2026-10-30 18:00:00"
    assert t.reasoning.startswith("Academic")


def test_parse_two_blocks():
    out = AIAssistant.parse_tasks(GOOD + "\n\n" + GOOD.replace("maths assignment", "physics lab"))
    assert [t.title for t in out] == ["Finish maths assignment", "Finish physics lab"]


def test_parse_duplicate_detected_returns_nothing():
    assert AIAssistant.parse_tasks("DUPLICATE_DETECTED: This goal is already in your matrix.") == []


def test_parse_empty_and_chatter_return_nothing():
    assert AIAssistant.parse_tasks("") == []
    assert AIAssistant.parse_tasks("Sure, happy to help with that!") == []


def test_parse_skips_malformed_block_but_keeps_good_one():
    bad = "task :- Broken\nimportance :- high\nurgency :- 2\nexpected completion date :- 2026-10-30\nexpected completion time :- 10:00:00"
    out = AIAssistant.parse_tasks(bad + "\n\n" + GOOD)
    assert [t.title for t in out] == ["Finish maths assignment"]


def test_parse_clamps_scores_to_1_to_3():
    out = AIAssistant.parse_tasks(GOOD.replace("importance :- 3", "importance :- 7").replace("urgency :- 2", "urgency :- 0"))
    assert (out[0].importance, out[0].urgency) == (3, 1)


def test_parse_accepts_time_without_seconds():
    out = AIAssistant.parse_tasks(GOOD.replace("18:00:00", "18:00"))
    assert out[0].expected_at == "2026-10-30 18:00:00"


def test_parse_accepts_echoed_brackets_from_the_format_template():
    text = GOOD.replace("importance :- 3", "importance :- [3]").replace("2026-10-30", "[2026-10-30]").replace(
        "task :- Finish maths assignment", "task :- [Finish maths assignment]"
    )
    [t] = AIAssistant.parse_tasks(text)
    assert (t.title, t.importance, t.expected_at) == ("Finish maths assignment", 3, "2026-10-30 18:00:00")


def test_parse_skips_block_with_impossible_date():
    assert AIAssistant.parse_tasks(GOOD.replace("2026-10-30", "2026-13-45")) == []


def test_parse_result_is_always_accepted_by_task_store(tmp_path):
    store = make_store(tmp_path)
    for t in AIAssistant.parse_tasks(GOOD.replace("18:00:00", "18:00")):
        store.add_task(t.title, t.importance, t.urgency, t.expected_at, origin="AUTO")
    assert len(store.all_tasks()) == 1


# ---------------------------------------------------------------- full chat -> task pipeline
class FakeScreen:
    available = False
    def problem(self): return ""


class FakeOfficer:
    available = False


def _wait(cond, timeout=3.0):
    end = time.time() + timeout
    while time.time() < end:
        if cond():
            return True
        time.sleep(0.01)
    return False


def test_pipeline_chat_trigger_extract_add(tmp_path):
    a = _assistant(["Sounds good! " + TASK_TRIGGER_PHRASE, GOOD + "\n\n" + GOOD.replace("maths assignment", "lab record")])
    api = WebAPI(make_store(tmp_path), a, FakeOfficer(), FakeScreen())
    assert api.send_chat("I need to finish my maths assignment and lab record") == {"ok": True}
    assert _wait(lambda: len(api._store.all_tasks()) == 2 and not api._chat_busy)
    assert [t["title"] for t in api._store.all_tasks()] == ["Finish maths assignment", "Finish lab record"]
    assert all("[AUTO]" in t["history"][0] for t in api._store.all_tasks())


def test_pipeline_one_bad_task_does_not_block_the_rest(tmp_path, monkeypatch):
    a = _assistant(["ok " + TASK_TRIGGER_PHRASE, GOOD + "\n\n" + GOOD.replace("maths assignment", "lab record")])
    api = WebAPI(make_store(tmp_path), a, FakeOfficer(), FakeScreen())
    real_add = api._store.add_task
    state = {"n": 0}

    def flaky_add(**kw):
        state["n"] += 1
        if state["n"] == 1:
            raise OSError("disk hiccup")
        return real_add(**kw)

    monkeypatch.setattr(api._store, "add_task", flaky_add)
    api.send_chat("two tasks please")
    assert _wait(lambda: not api._chat_busy and state["n"] == 2)
    assert [t["title"] for t in api._store.all_tasks()] == ["Finish lab record"]
    texts = [m["text"] for m in api._chat_messages]
    assert any("Could not add" in t and "maths" in t for t in texts)
```

## tests/test_bridge_and_busy_guard.py lines 1-214
```python
"""Phase 2B: Firebase bridge must report failures and mobile messages must not collide with a busy chat."""
import threading
import time
from types import SimpleNamespace

import pytest

from app import config, firebase_bridge
from tests.taskhelpers import make_store
from app.firebase_bridge import FirebaseBridge, FirebaseBridgeError, run_bridge_safely
from app.gui.web_api import WebAPI


# ---------------------------------------------------------------- helpers
class FakeDB:
    """Stands in for firebase_admin.db: records deletes."""

    def __init__(self):
        self.deleted = []

    def reference(self, path):
        outer = self
        return SimpleNamespace(
            delete=lambda: outer.deleted.append(path),
            set=lambda v: None,
            listen=lambda cb: None,
        )


def _event(data, path="/"):
    return SimpleNamespace(data=data, path=path, event_type="put")


class FakeAssistant:
    available = True

    def __init__(self, gate=None):
        self.gate = gate
        self.seen = []

    def chat(self, history, matrix_json):
        self.seen.append(history[-1])
        if self.gate is not None and len(self.seen) == 1:
            self.gate.wait(5)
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


def _api(tmp_path, assistant):
    return WebAPI(make_store(tmp_path), assistant, FakeOfficer(), FakeScreen())


def _wait(cond, timeout=3.0):
    end = time.time() + timeout
    while time.time() < end:
        if cond():
            return True
        time.sleep(0.01)
    return False


# ------------------------------------------------- bridge start errors reach the log
def test_start_without_key_file_raises_clear_error(monkeypatch, tmp_path):
    monkeypatch.setattr(config, "ENABLE_FIREBASE", True)
    monkeypatch.setattr(config, "FIREBASE_SERVICE_ACCOUNT_PATH", tmp_path / "missing.json")
    monkeypatch.setattr(firebase_bridge, "firebase_admin", object())
    with pytest.raises(FirebaseBridgeError, match="not found"):
        FirebaseBridge(on_message=lambda t: None).start()


def test_run_bridge_safely_reports_error_instead_of_losing_it(monkeypatch, tmp_path):
    monkeypatch.setattr(config, "ENABLE_FIREBASE", True)
    monkeypatch.setattr(config, "FIREBASE_SERVICE_ACCOUNT_PATH", tmp_path / "missing.json")
    monkeypatch.setattr(firebase_bridge, "firebase_admin", object())
    lines = []
    ok = run_bridge_safely(FirebaseBridge(on_message=lambda t: None), lines.append)
    assert ok is False
    assert any(l.startswith("[ERROR]") and "not found" in l for l in lines)


def test_run_bridge_safely_reports_unexpected_exception():
    class Boom:
        def start(self):
            raise RuntimeError("network down")

    lines = []
    assert run_bridge_safely(Boom(), lines.append) is False
    assert any("network down" in l for l in lines)


def test_run_bridge_safely_reports_success():
    class Ok:
        def start(self):
            pass

    lines = []
    assert run_bridge_safely(Ok(), lines.append) is True
    assert any("listener started" in l.lower() for l in lines)


# ------------------------------------------------- event handling
def test_initial_snapshot_processes_every_entry_and_deletes_each(monkeypatch):
    fake = FakeDB()
    monkeypatch.setattr(firebase_bridge, "db", fake)
    got = []
    b = FirebaseBridge(on_message=lambda t: got.append(t))
    b._handle_event(_event({"-a": "buy milk", "-b": "study"}))
    assert got == ["buy milk", "study"]
    assert fake.deleted == ["incoming_tasks/-a", "incoming_tasks/-b"]


def test_child_event_deletes_only_that_child(monkeypatch):
    fake = FakeDB()
    monkeypatch.setattr(firebase_bridge, "db", fake)
    got = []
    FirebaseBridge(on_message=lambda t: got.append(t))._handle_event(_event("new text", path="/-xyz"))
    assert got == ["new text"]
    assert fake.deleted == ["incoming_tasks/-xyz"]


def test_failing_handler_keeps_message_and_does_not_stop_others(monkeypatch):
    fake = FakeDB()
    monkeypatch.setattr(firebase_bridge, "db", fake)
    got = []

    def handler(text):
        if text == "bad":
            raise RuntimeError("handler exploded")
        got.append(text)

    FirebaseBridge(on_message=handler)._handle_event(_event({"-a": "bad", "-b": "good"}))
    assert got == ["good"]
    assert fake.deleted == ["incoming_tasks/-b"]  # "bad" stays for a retry on next start


def test_non_text_payload_is_dropped_without_calling_handler(monkeypatch):
    fake = FakeDB()
    monkeypatch.setattr(firebase_bridge, "db", fake)
    got = []
    FirebaseBridge(on_message=lambda t: got.append(t))._handle_event(_event({"-a": {"x": 1}, "-b": "   "}))
    assert got == []
    assert sorted(fake.deleted) == ["incoming_tasks/-a", "incoming_tasks/-b"]


def test_handler_reply_is_pushed(monkeypatch):
    fake = FakeDB()
    monkeypatch.setattr(firebase_bridge, "db", fake)
    pushed = []
    b = FirebaseBridge(on_message=lambda t: "hello back")
    b._app = object()
    b.push_reply = pushed.append
    b._handle_event(_event({"-a": "hi"}))
    assert pushed == ["hello back"]


# ------------------------------------------------- busy guard in WebAPI
def test_external_message_gets_processed_and_reply_sent_to_phone(tmp_path):
    api = _api(tmp_path, FakeAssistant())
    sent = []
    api.set_reply_sink(sent.append)
    api.receive_external_message("hello")
    assert _wait(lambda: sent == ["reply to hello"])
    assert _wait(lambda: api._chat_busy is False)


def test_external_message_while_busy_is_queued_then_run_in_order(tmp_path):
    gate = threading.Event()
    assistant = FakeAssistant(gate=gate)
    api = _api(tmp_path, assistant)
    sent = []
    api.set_reply_sink(sent.append)
    api.receive_external_message("first")
    assert _wait(lambda: len(assistant.seen) == 1)        # first is now blocked inside chat()
    api.receive_external_message("second")
    api.receive_external_message("third")
    time.sleep(0.1)
    assert assistant.seen == ["User: first"]              # nothing ran concurrently
    gate.set()
    assert _wait(lambda: sent == ["reply to first", "reply to second", "reply to third"])
    assert _wait(lambda: api._chat_busy is False)


def test_ui_message_is_refused_while_external_message_runs(tmp_path):
    gate = threading.Event()
    api = _api(tmp_path, FakeAssistant(gate=gate))
    api.receive_external_message("first")
    assert _wait(lambda: api._chat_busy)
    assert api.send_chat("from the desktop") == {"ok": False}
    gate.set()
    assert _wait(lambda: api._chat_busy is False)


def test_external_message_with_ai_unavailable_is_reported_not_crashed(tmp_path):
    a = FakeAssistant()
    a.available = False
    api = _api(tmp_path, a)
    api.receive_external_message("hello")
    log = api.get_bridge_log(0)
    assert "AI is not configured" in log
    assert api._chat_busy is False
```
