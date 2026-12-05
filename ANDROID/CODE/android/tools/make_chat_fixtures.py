"""Makes the A9 golden file from the REAL desktop code (never retyped):
  <android>/app/src/test/resources/chat_cases.json   parse_tasks answers, the chat() messages, the reply-trigger answers
Run:  python make_chat_fixtures.py <path to KSM_PROJECT/CODE> <path to the android folder>
"""
import json
import os
import sys
import tempfile
from pathlib import Path
from types import SimpleNamespace

CODE = Path(sys.argv[1]).resolve()
ANDROID = Path(sys.argv[2]).resolve()
os.environ["KSM_CONFIG_DIR"] = tempfile.mkdtemp(prefix="ksm-fixture-config-")
os.environ["KSM_DISABLE_KEYRING"] = "1"
sys.path.insert(0, str(CODE))
from app import config  # noqa: E402
from app.ai_assistant import AIAssistant, TASK_TRIGGER_PHRASE  # noqa: E402

GOOD = """task :- Finish maths assignment
importance :- 3
urgency :- 2
current data :- 2026-10-26
current time :- 09:00:00
expected completion date :- 2026-10-30
expected completion time :- 18:00:00
reasoning :- Academic and due this week."""
BAD = "task :- Broken\nimportance :- high\nurgency :- 2\nexpected completion date :- 2026-10-30\nexpected completion time :- 10:00:00"
PARSE_INPUTS = [
    GOOD, GOOD + "\n\n" + GOOD.replace("maths assignment", "physics lab"),
    "DUPLICATE_DETECTED: This goal is already in your matrix.", "duplicate_detected", "", "Sure, happy to help with that!",
    BAD + "\n\n" + GOOD,
    GOOD.replace("importance :- 3", "importance :- 7").replace("urgency :- 2", "urgency :- 0"),
    GOOD.replace("18:00:00", "18:00"),
    GOOD.replace("importance :- 3", "importance :- [3]").replace("2026-10-30", "[2026-10-30]").replace(
        "task :- Finish maths assignment", "task :- [Finish maths assignment]"),
    GOOD.replace("2026-10-30", "2026-13-45"), GOOD.replace("2026-10-30", "2026-02-30"),
    GOOD.replace("2026-10-30", "2026-1-5").replace("18:00:00", "9:5:7"),
    GOOD.replace("18:00:00", "25:00:00"), GOOD.replace("18:00:00", "18:60:00"),
    GOOD.upper(), GOOD.replace("task :- ", "task:- "), GOOD.replace("\n", "\r\n"),
    GOOD.replace("task :- Finish maths assignment", "task :-    "),
    GOOD.replace("importance :- 3", "importance :- 99999999999999999999"),
    GOOD.replace("importance :- 3", "importance :- ٣"),
    GOOD.replace("Finish maths assignment", "Café – नमस्ते 'quoted'"),
    GOOD.replace("\nreasoning :- Academic and due this week.", ""),
    "intro text\n" + GOOD + "\nouter chatter task :- not a block",
    GOOD.replace("expected completion time :- 18:00:00", "expected completion time :- \"18:00\""),
    "task :- A\nimportance :- 1\nurgency :- 1\nexpected completion date :- 2026-10-30\nexpected completion time :- 10:00\n"
    "task :- B\nimportance :- 2\nurgency :- 3\nexpected completion date :- 2026-10-31\nexpected completion time :- 11:00:00",
]
parse = [{"input": t, "tasks": [{"title": p.title, "importance": p.importance, "urgency": p.urgency,
                                  "expected_at": p.expected_at, "reasoning": p.reasoning}
                                 for p in AIAssistant.parse_tasks(t)]} for t in PARSE_INPUTS]

config.USER_NAME, config.ASSISTANT_NAME, config.USER_PROFILE = "Asha", "Bot", "a nurse"
sent = []


class Fake:
    def __init__(self):
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._c))

    def _c(self, **kw):
        sent.append(kw)
        return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content="ok"))])


a = AIAssistant()
a._client = Fake()
chats = []
for hist, matrix in ((["User: hello"], "[]"), (["User: hi", "AI: hey", "User: add a task"], '[{"id": "101"}]'), (["User: x"], "")):
    a.chat(hist, matrix)
    chats.append({"history": hist, "matrix": matrix, "model": sent[-1]["model"], "messages": sent[-1]["messages"],
                  "has_temperature": "temperature" in sent[-1]})
triggers = [{"reply": r, "trigger": AIAssistant.reply_contains_trigger(r)} for r in
            ["Sounds good! " + TASK_TRIGGER_PHRASE, TASK_TRIGGER_PHRASE.upper(), "no trigger", "", "task addition initiated"]]
out = ANDROID / "app" / "src" / "test" / "resources" / "chat_cases.json"
out.write_text(json.dumps({"trigger_phrase": TASK_TRIGGER_PHRASE, "parse": parse, "chat": chats, "triggers": triggers},
                          ensure_ascii=False, indent=1), encoding="utf-8")
print("wrote", out, len(parse), "parse cases")
