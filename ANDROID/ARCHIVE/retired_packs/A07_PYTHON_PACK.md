# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A07.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/prompt_templates.py lines 1-295
```python
"""
prompt_templates.py
-------------------
What a prompt is made of (Phase 5, step 5A).

A prompt is a TEMPLATE owned by the code: an ordered list of blocks, each LOCKED or
EDITABLE.

    LOCKED    the program searches for it, the parser reads it, or it describes the
              data the program sends. Its text ships with the program (the files in
              prompts/), is shown read-only and changes only with a code upgrade.
              It is never stored in Firebase.
    EDITABLE  everything else (persona, behaviour, tone, scoring rules, ...). The
              shipped text is the default; later steps let the owner change it.

The prompt files in prompts/ hold the shipped text of every block:

    @@@ block <id> <editable|locked> [tight]     starts a block ("tight" = join it to
                                                 the block above with no blank line)
    @@@ insert                                   where the owner's extra blocks go
    @@@ # ...                                    a comment line

Which blocks exist, their order and which are locked is decided HERE (LAYOUTS), not by
the file: a file whose blocks do not match the layout is refused, so a damaged or
hand-edited file can never silently turn a locked block into an editable one.

The default prompt (every block at its shipped text, placeholders filled) equals the
Phase 4 prompt word for word; tests/fixtures/phase4_prompts/ pins that.

No GUI, network or Firebase code in here.
"""

from __future__ import annotations

import logging
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Optional

from app import config

log = logging.getLogger("ksm.prompts")

# Kept verbatim (misspelled on purpose): the model is told to say exactly this when a
# new task is found, and the chat code looks for it in the reply. ONE source of truth;
# editable prompt text writes {TRIGGER_PHRASE} instead of the phrase.
TASK_TRIGGER_PHRASE = "task addtion initiated"

TEMPLATE_VERSION = 1

EDITABLE = "editable"
LOCKED = "locked"
INSERT = "insert"            # layout entry: where the extra blocks go

ROLES = ("chat", "task_extraction", "audit", "screen_scan")

# role -> ordered layout. ("insert",) marks the insert point; otherwise (block id, kind).
LAYOUTS: dict[str, tuple] = {
    "chat": (
        ("identity", EDITABLE),
        ("behaviour", EDITABLE),
        ("duplicate_check", EDITABLE),
        ("trigger_rule", LOCKED),
        ("scale", EDITABLE),
        (INSERT,),
        ("confirmation", LOCKED),
    ),
    "task_extraction": (
        ("identity", EDITABLE),
        ("input_context", LOCKED),
        ("dedup_rules", EDITABLE),
        ("dedup_reply", LOCKED),
        ("translation", EDITABLE),
        ("analysis", EDITABLE),
        ("categorization", LOCKED),
        ("importance_rules", EDITABLE),
        ("urgency_rules", EDITABLE),
        (INSERT,),
        ("output_format", LOCKED),
    ),
    "audit": (
        ("identity", EDITABLE),
        ("data_description", LOCKED),
        ("mission", EDITABLE),
        ("tone", EDITABLE),
        (INSERT,),
    ),
    "screen_scan": (
        ("role", EDITABLE),
        ("job", EDITABLE),
        ("rules", EDITABLE),
        (INSERT,),
    ),
}

# role -> name of the config attribute that holds the shipped file path (looked up at
# call time so tests can point it somewhere else)
ROLE_FILE_ATTR = {
    "chat": "GENERAL_HELPER_PROMPT_FILE",
    "task_extraction": "TASK_TRANSLATION_PROMPT_FILE",
    "audit": "STRATEGY_AUDIT_PROMPT_FILE",
    "screen_scan": "SCREEN_PROMPT_FILE",
}

# Block ids that are locked in at least one role. Firebase rules and the store must never accept these
# ids as editable text (checked by tests/test_config_scopes.py).
LOCKED_BLOCK_IDS = frozenset(
    entry[0] for layout in LAYOUTS.values() for entry in layout
    if len(entry) == 2 and entry[1] == LOCKED
)

# Placeholders the program fills in. {FULL_SESSION_CONTEXT} is deliberately NOT here: the
# extraction prompt mentions it by name and the code appends the real value after the prompt.
FILLED_TOKENS = ("USER_NAME", "ASSISTANT_NAME", "USER_PROFILE", "TRIGGER_PHRASE")
LEFT_AS_WRITTEN_TOKENS = ("FULL_SESSION_CONTEXT",)

# What the parser reads out of the model's answer (see AIAssistant.parse_tasks).
EXTRACTION_LABEL_PATTERNS = (
    r"task\s?:-",
    r"importance\s*:-",
    r"urgency\s*:-",
    r"expected completion date\s*:-",
    r"expected completion time\s*:-",
)
DUPLICATE_MARKER = "DUPLICATE_DETECTED"


class PromptTemplateError(ValueError):
    """A prompt file that does not match its template (user-presentable message)."""


@dataclass(frozen=True)
class Block:
    id: str
    locked: bool
    text: str
    tight: bool = False      # join to the block above with a single line break


# ----------------------------------------------------------------------------
# Reading the shipped files
# ----------------------------------------------------------------------------

_MARKER_RE = re.compile(r"^@@@\s+(block|insert|#)(?:\s+(.*))?$")


def shipped_path(role: str) -> Path:
    if role not in LAYOUTS:
        raise PromptTemplateError(f"Unknown prompt role: {role!r}")
    return Path(getattr(config, ROLE_FILE_ATTR[role]))


def parse_shipped(role: str, raw: str) -> list[Block]:
    """Turns the text of a prompt file into blocks and checks it against the layout.
    Returns the blocks in layout order (the insert point is not a block)."""
    if role not in LAYOUTS:
        raise PromptTemplateError(f"Unknown prompt role: {role!r}")
    found: list = []          # ("block", id, kind, tight, [lines]) or ("insert",)
    current = None
    for line in raw.splitlines():
        m = _MARKER_RE.match(line)
        if m:
            what, rest = m.group(1), (m.group(2) or "").split()
            if what == "#":
                continue
            if what == "insert":
                current = None
                found.append(("insert",))
                continue
            if len(rest) < 2 or rest[1] not in (EDITABLE, LOCKED) or any(w != "tight" for w in rest[2:]):
                raise PromptTemplateError(f"{role}: bad block line: {line!r}")
            current = ["block", rest[0], rest[1], "tight" in rest[2:], []]
            found.append(current)
        elif line.startswith("@@@"):
            raise PromptTemplateError(f"{role}: unknown marker line: {line[:60]!r}")
        elif current is not None:
            current[4].append(line)
        elif line.strip():
            raise PromptTemplateError(f"{role}: text outside any block: {line[:60]!r}")

    expected = LAYOUTS[role]
    if len(found) != len(expected):
        raise PromptTemplateError(
            f"{role}: the file has {len(found)} entries but the template has {len(expected)}")
    blocks: list[Block] = []
    for entry, want in zip(found, expected):
        if want[0] == INSERT:
            if entry[0] != "insert":
                raise PromptTemplateError(f"{role}: the insert point is missing or in the wrong place")
            continue
        if entry[0] != "block" or entry[1] != want[0]:
            got = entry[1] if entry[0] == "block" else "insert"
            raise PromptTemplateError(f"{role}: expected block {want[0]!r} here, found {got!r}")
        if entry[2] != want[1]:
            raise PromptTemplateError(f"{role}: block {want[0]!r} must be {want[1]} (the file says {entry[2]})")
        text = "\n".join(entry[4]).strip("\n")
        if not text:
            raise PromptTemplateError(f"{role}: block {want[0]!r} is empty")
        if want[1] == EDITABLE and TASK_TRIGGER_PHRASE in text.lower():
            raise PromptTemplateError(
                f"{role}: editable block {want[0]!r} contains the trigger phrase; write {{TRIGGER_PHRASE}}")
        blocks.append(Block(id=want[0], locked=want[1] == LOCKED, text=text, tight=entry[3]))
    return blocks


def load_shipped(role: str) -> list[Block]:
    path = shipped_path(role)
    try:
        raw = path.read_text(encoding="utf-8")
    except OSError as e:
        raise PromptTemplateError(f"Cannot read the prompt file {path.name}: {e}") from e
    return parse_shipped(role, raw)


# ----------------------------------------------------------------------------
# Building the text
# ----------------------------------------------------------------------------


def assemble(role: str, blocks: Iterable[Block], overrides: Optional[dict] = None,
             disabled: Iterable[str] = (), extras: Iterable[tuple] = ()) -> str:
    """Joins the blocks in layout order. Placeholders are NOT filled (see fill()).

    overrides  {block id: text} replaces the text of EDITABLE blocks only (locked ones are ignored)
    disabled   ids of EDITABLE blocks to leave out (locked ones cannot be switched off)
    extras     (order, text) pairs added at the insert point, sorted by order
    """
    by_id = {b.id: b for b in blocks}
    overrides = overrides or {}
    off = set(disabled)
    pieces: list[tuple[str, bool]] = []      # (text, join tightly to the previous piece)
    prev_was_block = False
    for entry in LAYOUTS[role]:
        if entry[0] == INSERT:
            for _order, text in sorted(extras, key=lambda e: e[0]):
                if text and text.strip():
                    pieces.append((text.strip("\n"), False))
            prev_was_block = False
            continue
        block = by_id.get(entry[0])
        if block is None:
            raise PromptTemplateError(f"{role}: block {entry[0]!r} is missing")
        if not block.locked and block.id in off:
            prev_was_block = False
            continue
        text = block.text
        if not block.locked and overrides.get(block.id) is not None:
            text = overrides[block.id]
        pieces.append((text.strip("\n"), block.tight and prev_was_block))
        prev_was_block = True
    out = ""
    for i, (text, tight) in enumerate(pieces):
        out += text if i == 0 else ("\n" if tight else "\n\n") + text
    return out


def shipped_text(role: str) -> str:
    """The default prompt for a role, placeholders NOT yet filled. Raises PromptTemplateError."""
    return assemble(role, load_shipped(role))


def fill(text: str) -> str:
    """Fills the placeholders from config. Only these exact tokens are replaced, so other
    braces in a prompt are safe."""
    return (
        text.replace("{USER_NAME}", config.USER_NAME)
        .replace("{ASSISTANT_NAME}", config.ASSISTANT_NAME)
        .replace("{USER_PROFILE}", config.USER_PROFILE)
        .replace("{TRIGGER_PHRASE}", TASK_TRIGGER_PHRASE)
    )


# ----------------------------------------------------------------------------
# The wire: what the program needs to find in a finished prompt
# ----------------------------------------------------------------------------


def wire_problems(role: str, text: str) -> list[str]:
    """Checks a FINISHED prompt (placeholders filled) for the words the program depends on.
    Returns a list of problems; empty means the connection to the code is intact."""
    low = text.lower()
    problems: list[str] = []
    if role == "chat":
        if TASK_TRIGGER_PHRASE not in low:
            problems.append("the task trigger phrase is missing")
    elif role == "task_extraction":
        if DUPLICATE_MARKER.lower() not in low:
            problems.append(f"{DUPLICATE_MARKER} is missing")
        for pattern in EXTRACTION_LABEL_PATTERNS:
            if not re.search(pattern, text, re.IGNORECASE):
                problems.append(f"the output label matching {pattern!r} is missing")
    elif role not in LAYOUTS:
        problems.append(f"unknown role {role!r}")
    return problems
```

## app/prompt_use.py lines 1-93
```python
"""
prompt_use.py
--------------
The one door the AI modules use to get their prompt text (Phase 5D).

`built(role)` returns the finished prompt of a role from the shared `PromptStore`: the active prompt from Firebase if it
is valid, otherwise the last good copy in the config folder, otherwise the shipped text (the store decides). It uses memory
only: no network call and no file read after the first load, so an AI call never waits for Firebase.

When Firebase prompts are switched on but the text in use is NOT the online one (the online copy has not arrived yet,
the app is offline, a block was refused, or the self-check fell back to the shipped prompt), a plain warning is logged
once per change and kept for the screens (`notes()`), so the owner can see which text the AI really got.

`PromptTemplateError` is NOT swallowed here: it means the shipped prompt file itself is unusable, and each caller keeps
its own old behaviour (chat: empty persona and a log line; audit: a clear error; screen scan: the fallback prompt).
"""

from __future__ import annotations

import dataclasses
import threading

from app import prompt_store, prompt_templates
from app.logger import get_logger
from app.prompt_store import Built
from app.prompt_templates import PromptTemplateError  # noqa: F401  (re-exported for the callers)

log = get_logger(__name__)

_lock = threading.Lock()
_logged: dict[str, tuple] = {}       # role -> the warnings last logged for it (so the log is not flooded)
_notes: dict[str, list] = {}         # role -> warnings of the last use


def _online_note(store, built: Built) -> list:
    """Why the text in use is not the online one, in plain words; empty when it is (or nothing online is expected)."""
    try:
        if not store.enabled() or built.source == "firebase":
            return []
    except Exception:  # noqa: BLE001
        return []
    label = built.role.replace("_", " ")
    if built.fell_back:
        return [f"The {label} prompt from Firebase could not be used; the shipped text was used instead."]
    if built.source == "cache":
        return [f"The {label} prompt is the last copy saved on this PC; the online version has not been loaded (offline or still starting)."]
    return [f"The {label} prompt is the shipped text; the online version has not been loaded (offline or still starting)."]


def _remember(role: str, built: Built, extra: list) -> Built:
    warnings = list(built.warnings) + [w for w in extra if w not in built.warnings]
    with _lock:
        _notes[role] = warnings
        key = tuple(warnings)
        if _logged.get(role) != key:
            _logged[role] = key
            for w in warnings:
                log.warning("Prompt %s: %s", role, w)
    return dataclasses.replace(built, warnings=warnings) if warnings != built.warnings else built


def built(role: str, store=None) -> Built:
    """The finished prompt for `role`. Raises PromptTemplateError only when the shipped file itself is unusable.
    A bug in the store never reaches the AI call: the shipped text is used and the problem is logged."""
    store = store or prompt_store.get_store()
    try:
        result = store.build(role)
    except PromptTemplateError:
        raise
    except Exception:  # noqa: BLE001
        log.exception("The prompt library failed for %s; using the shipped text", role)
        text = prompt_templates.fill(prompt_templates.shipped_text(role))     # may raise PromptTemplateError: callers know it
        result = Built(role, text, source="shipped", warnings=["The prompt library failed; the shipped text was used."], fell_back=True)
        return _remember(role, result, [])
    return _remember(role, result, _online_note(store, result))


def text(role: str, store=None) -> str:
    return built(role, store).text


def notes(role: str = "") -> list:
    """Warnings of the last use of a role (or of every role when no role is given)."""
    with _lock:
        if role:
            return list(_notes.get(role, []))
        return [w for r in sorted(_notes) for w in _notes[r]]


def reset_for_tests() -> None:
    with _lock:
        _logged.clear()
        _notes.clear()
```

## app/prompt_store.py lines 29-205
```python
* Never stored in Firebase: locked block text, API keys, anything else outside the rules for `ksm/config`.
"""

from __future__ import annotations

import json
import os
import random
import re
import tempfile
import threading
import time
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Any, Callable, Optional

from app import cloud_sync, config, prompt_templates, settings_store
from app.cloud_sync import CloudError, SERVER_TIME, TransactionAbort
from app.logger import get_logger
from app.prompt_templates import (EDITABLE, INSERT, LAYOUTS, LOCKED_BLOCK_IDS, ROLES, TASK_TRIGGER_PHRASE,
                                  PromptTemplateError)

log = get_logger(__name__)

CONFIG_ROOT = f"{cloud_sync.ROOT}/config"
PROMPTS_ROOT = f"{CONFIG_ROOT}/prompts"
ACTIVE_ROOT = f"{CONFIG_ROOT}/prompt_active"
VERSIONS_ROOT = f"{cloud_sync.ROOT}/config_versions/prompts"

CACHE_FILE = "prompts_cache.json"
CACHE_VERSION = 1

MAX_BLOCK_CHARS = 4000
MAX_TOTAL_CHARS = 20000
SOFT_WARN_CHARS = 6000          # about 1500 tokens: the chat prompt goes out with every message
MAX_TITLE_CHARS = 100
MAX_NAME_CHARS = 100
MAX_DESCRIPTION_CHARS = 500
MAX_NOTE_CHARS = 500
DEFAULT_KEEP = 30

EXTRA_ID = "extra"              # the owner's free block at the insert point (always exists, empty at first)
CUSTOM_PREFIX = "x-"            # custom blocks the owner adds

BUILTIN_IDS = {
    "chat": "chat-default",
    "task_extraction": "task-extraction-default",
    "audit": "audit-default",
    "screen_scan": "screen-scan-default",
}
BUILTIN_NAMES = {
    "chat": "Chat (default)",
    "task_extraction": "Task extraction (default)",
    "audit": "Strategy audit (default)",
    "screen_scan": "Screen scan (default)",
}
_BUILTIN_ROLE = {v: k for k, v in BUILTIN_IDS.items()}

_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,60}$")
_CUSTOM_BLOCK_RE = re.compile(r"^x-[A-Za-z0-9_-]{1,57}$")
_TOKEN_RE = re.compile(r"\{([A-Za-z_][A-Za-z0-9_]*)\}")
# Key shapes that must never leave the machine even if that key is not saved on THIS computer (typed on another device).
_KEY_SHAPES = (re.compile(r"gsk_[A-Za-z0-9]{20,}"), re.compile(r"AIza[0-9A-Za-z_\-]{30,}"))
_PUSH_CHARS = "-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz"


# ----------------------------------------------------------------------------
# Small helpers
# ----------------------------------------------------------------------------


def push_id(now_ms: Optional[int] = None) -> str:
    """A Firebase-style push key: 8 characters of time (so keys sort by creation) then 12 random ones."""
    now = int(now_ms if now_ms is not None else time.time() * 1000)
    stamp = ""
    for _ in range(8):
        stamp = _PUSH_CHARS[now % 64] + stamp
        now //= 64
    return stamp + "".join(random.choice(_PUSH_CHARS) for _ in range(12))


def new_block_id() -> str:
    """An id for a custom block the owner adds (starts with x-)."""
    return CUSTOM_PREFIX + push_id()


def estimate_tokens(text: str) -> int:
    """A rough count (about 4 characters per token) for the size warning and the preview. Uses no AI tokens."""
    return (len(text) + 3) // 4


def layout_ids(role: str) -> list:
    """Ids of the blocks the template has for a role, in order (locked and editable, not the insert point)."""
    return [e[0] for e in LAYOUTS[role] if e[0] != INSERT]


def editable_layout_ids(role: str) -> list:
    return [e[0] for e in LAYOUTS[role] if e[0] != INSERT and e[1] == EDITABLE]


def locked_layout_ids(role: str) -> set:
    return {e[0] for e in LAYOUTS[role] if e[0] != INSERT and e[1] != EDITABLE}


def block_kind(role: str, block_id: str) -> str:
    """'locked', 'layout' (an editable block of the template), 'extra', 'custom' or '' (not allowed)."""
    if block_id in locked_layout_ids(role) or block_id in LOCKED_BLOCK_IDS:
        return "locked"
    if block_id in editable_layout_ids(role):
        return "layout"
    if block_id == EXTRA_ID:
        return "extra"
    if _CUSTOM_BLOCK_RE.match(block_id):
        return "custom"
    return ""


def _title_for(block_id: str) -> str:
    return block_id.replace("_", " ").replace("-", " ").strip().capitalize() or block_id


def _now_ms() -> int:
    return int(time.time() * 1000)


def _int(value, fallback: int = 0) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return fallback


def _secrets_in(text: str) -> bool:
    if settings_store.redact_text(text) != text:
        return True
    return any(rx.search(text) for rx in _KEY_SHAPES)


# ----------------------------------------------------------------------------
# The guard rules for editable text
# ----------------------------------------------------------------------------


def check_text(role: str, text: Any) -> tuple:
    """Guard rules for ONE editable block. Returns (errors, warnings); an empty errors list means it may be used."""
    errors: list = []
    warnings: list = []
    if not isinstance(text, str):
        return ["The text must be text."], warnings
    low = text.lower()
    if TASK_TRIGGER_PHRASE in low:
        errors.append("It contains the task trigger phrase. Write {TRIGGER_PHRASE} instead.")
    if role == "task_extraction":
        if prompt_templates.DUPLICATE_MARKER.lower() in low:
            errors.append(f"It contains {prompt_templates.DUPLICATE_MARKER}, a word the program reads in the answer.")
        for pattern in prompt_templates.EXTRACTION_LABEL_PATTERNS:
            if re.search(pattern, text, re.IGNORECASE):
                errors.append("It contains an output label line (for example 'task :-') that the program reads in the answer.")
                break
    if len(text) > MAX_BLOCK_CHARS:
        errors.append(f"It is {len(text)} characters; a block may have at most {MAX_BLOCK_CHARS}.")
    if _secrets_in(text):
        errors.append("It contains what looks like an API key. Keys are never stored in a prompt.")
    known = set(prompt_templates.FILLED_TOKENS) | set(prompt_templates.LEFT_AS_WRITTEN_TOKENS)
    unknown = sorted({t for t in _TOKEN_RE.findall(text) if t not in known and t.isupper()})
    if unknown:
        warnings.append("Unknown placeholder(s) will be sent as written: " + ", ".join("{" + t + "}" for t in unknown))
    return errors, warnings


# ----------------------------------------------------------------------------
# Results
# ----------------------------------------------------------------------------


@dataclass
```

## app/prompt_store.py lines 206-220
```python
class Built:
    """A finished prompt for one role."""
    role: str
    text: str
    prompt_id: str = ""
    source: str = "shipped"          # "shipped" (nothing edited in use), "firebase" or "cache"
    warnings: list = field(default_factory=list)
    fell_back: bool = False          # True: the self-check failed and the shipped default was used instead

    def as_dict(self) -> dict:
        return {"role": self.role, "text": self.text, "prompt_id": self.prompt_id, "source": self.source,
                "warnings": list(self.warnings), "fell_back": self.fell_back,
                "chars": len(self.text), "tokens": estimate_tokens(self.text)}


```

## app/prompt_store.py lines 609-693
```python
    def _insert_blocks(self, node: dict) -> list:
        """The `extra` block and the custom blocks, in the order they are used."""
        rows = []
        extra = node["blocks"].get(EXTRA_ID) or {"text": "", "enabled": True}
        rows.append((extra.get("order", 0), 0, {
            "id": EXTRA_ID, "title": "Extra instructions", "kind": "extra", "locked": False, "text": extra["text"],
            "enabled": extra["enabled"], "default_text": "", "modified": bool(extra["text"].strip()) or not extra["enabled"],
            "order": extra.get("order", 0)}))
        for bid, blk in node["blocks"].items():
            if block_kind(node["role"], bid) == "custom":
                rows.append((blk.get("order", 0), 1, {
                    "id": bid, "title": blk.get("title") or "Custom block", "kind": "custom", "locked": False,
                    "text": blk["text"], "enabled": blk["enabled"], "default_text": "", "modified": True,
                    "order": blk.get("order", 0)}))
        rows.sort(key=lambda r: (r[0], r[1], r[2]["id"]))
        return [r[2] for r in rows]

    # ---- validating a change ------------------------------------------------------------------------------
    def _apply_changes(self, node: dict, changes: dict) -> tuple:
        """Applies {block id: {"text"?, "enabled"?, "title"?, "order"?} | None} to a copy of node's blocks.
        None removes a custom block. Returns (blocks, errors, warnings)."""
        role = node["role"]
        blocks = json.loads(json.dumps(node["blocks"]))
        errors: list = []
        warnings: list = []
        for bid, spec in (changes or {}).items():
            bid = str(bid)
            kind = block_kind(role, bid)
            if kind == "locked":
                errors.append(f"'{bid}' is a locked block. Its text changes only with a program upgrade.")
                continue
            if not kind:
                errors.append(f"'{bid}' is not a block of this prompt.")
                continue
            if spec is None:
                if kind == "custom":
                    blocks.pop(bid, None)
                else:
                    errors.append(f"The block '{bid}' cannot be removed; reset it instead.")
                continue
            if not isinstance(spec, dict):
                errors.append(f"The change for '{bid}' is not valid.")
                continue
            cur = blocks.get(bid) or {"text": "", "enabled": True}
            entry = dict(cur)
            if "text" in spec:
                if not isinstance(spec["text"], str):
                    errors.append(f"The text of '{bid}' must be text.")
                    continue
                errs, warns = check_text(role, spec["text"])
                if errs:
                    errors.extend(f"{_title_for(bid)}: {e}" for e in errs)
                    continue
                warnings.extend(f"{_title_for(bid)}: {w}" for w in warns)
                entry["text"] = spec["text"]
            elif bid not in blocks:
                if kind == "layout":                      # switching a shipped block on or off: start from its shipped text
                    try:
                        entry["text"] = next(b.text for b in prompt_templates.load_shipped(role) if b.id == bid)
                    except (PromptTemplateError, StopIteration):
                        errors.append(f"The shipped text of '{bid}' is not available.")
                        continue
            if "enabled" in spec:
                if not isinstance(spec["enabled"], bool):
                    errors.append(f"'enabled' of '{bid}' must be true or false.")
                    continue
                entry["enabled"] = spec["enabled"]
            if kind == "custom":
                if "title" in spec:
                    if not isinstance(spec["title"], str) or len(spec["title"]) > MAX_TITLE_CHARS:
                        errors.append(f"The title of '{bid}' is too long (at most {MAX_TITLE_CHARS} characters).")
                        continue
                    entry["title"] = spec["title"]
                entry.setdefault("title", "")
            if kind in ("custom", "extra") and "order" in spec:
                if not isinstance(spec["order"], (int, float)) or isinstance(spec["order"], bool):
                    errors.append(f"The order of '{bid}' must be a number.")
                    continue
                entry["order"] = spec["order"]
            blocks[bid] = entry
        total = sum(len(b["text"]) for b in blocks.values())
        if total > MAX_TOTAL_CHARS:
            errors.append(f"The editable text adds up to {total} characters; the limit is {MAX_TOTAL_CHARS}.")
        return blocks, errors, warnings

```

## app/prompt_store.py lines 704-769
```python
    def build(self, role: str) -> Built:
        """The finished prompt for a role (placeholders filled). Memory only: no network, no disk read after the first call
        for the same state. Raises PromptTemplateError only if the SHIPPED file itself is unusable."""
        if role not in LAYOUTS:
            raise PromptTemplateError(f"Unknown prompt role: {role!r}")
        key = (self._rev, config.USER_NAME, config.ASSISTANT_NAME, config.USER_PROFILE)
        with self._lock:
            hit = self._built.get(role)
            if hit and hit[0] == key:
                return hit[1]
            result = self._build_now(role)
            self._built[role] = (key, result)
            return result

    def text(self, role: str) -> str:
        return self.build(role).text

    def _build_now(self, role: str, node: Optional[dict] = None, prompt_id: Optional[str] = None) -> Built:
        shipped = prompt_templates.load_shipped(role)
        default = prompt_templates.fill(prompt_templates.assemble(role, shipped))
        pid = prompt_id or self.active_id(role)
        node = node or self._effective_node(pid)
        warnings: list = list(self._warnings)
        if node is None or not node["blocks"]:
            return Built(role, default, pid, "shipped", warnings)
        overrides: dict = {}
        disabled: list = []
        extras: list = []
        total = 0
        for bid, blk in node["blocks"].items():
            kind = block_kind(role, bid)
            if kind in ("locked", ""):
                warnings.append(f"Block '{bid}' is not an editable block of this prompt and was ignored.")
                continue
            errors, _ = check_text(role, blk["text"])      # the guard is applied again at use
            if errors:
                warnings.append(f"Block '{bid}' was not used: {errors[0]}")
                continue
            if not blk["enabled"]:
                if kind == "layout":
                    disabled.append(bid)
                continue
            total += len(blk["text"])
            if kind == "layout":
                overrides[bid] = blk["text"]
            else:
                extras.append((blk.get("order", 0), blk["text"]))
        if total > MAX_TOTAL_CHARS:
            warnings.append(f"The editable text is over {MAX_TOTAL_CHARS} characters; the shipped prompt is used.")
            return Built(role, default, pid, "shipped", warnings, fell_back=True)
        text = prompt_templates.fill(prompt_templates.assemble(role, shipped, overrides, disabled, extras))
        problems = prompt_templates.wire_problems(role, text)
        if problems:
            warnings.append("The edited prompt lost words the program needs (" + "; ".join(problems) +
                            "); the shipped prompt is used.")
            return Built(role, default, pid, "shipped", warnings, fell_back=True)
        if len(text) > SOFT_WARN_CHARS:
            warnings.append(f"This prompt is long ({len(text)} characters, about {estimate_tokens(text)} tokens) and is "
                            "sent with every request.")
        if role == "screen_scan":
            low = text.lower()
            if "password" not in low or "plain text" not in low:
                warnings.append("Recommended: keep the lines that hide passwords and keys, and the 'plain text only' rule.")
        source = "firebase" if self._from_cloud else "cache"
        return Built(role, text, pid, source, warnings)

```

## tests/test_prompt_templates.py lines 1-296
```python
"""Phase 5A: prompts are built from blocks (locked / editable) and the default prompt is unchanged.

tests/fixtures/phase4_prompts/ holds the four prompts exactly as they were in Phase 4. They pin that
splitting the prompts into blocks changed no word. If the owner later changes a shipped default on
purpose, update the matching fixture in the same commit (they may be retired after Phase 5F)."""
import logging
from pathlib import Path
from types import SimpleNamespace

import pytest

from app import config, prompt_templates as pt
from app.ai_assistant import TASK_TRIGGER_PHRASE, AIAssistant
from app.screen_analyzer import FALLBACK_PROMPT, ScreenAnalyzer
from app.strategy_officer import StrategyOfficer, StrategyOfficerError

FIXTURES = Path(__file__).parent / "fixtures" / "phase4_prompts"
OLD_FILE = {
    "chat": "general_helper.txt",
    "task_extraction": "task_translation_prompt.txt",
    "audit": "strategy_audit.txt",
    "screen_scan": "screen_analyzer.txt",
}


def _good(role):
    """The shipped file for a role as text (to build slightly damaged copies from)."""
    return pt.shipped_path(role).read_text(encoding="utf-8")


def _use_file(monkeypatch, role, tmp_path, text):
    path = tmp_path / f"{role}.txt"
    path.write_text(text, encoding="utf-8")
    monkeypatch.setattr(config, pt.ROLE_FILE_ATTR[role], path)
    return path


# ------------------------------------------------------------ nothing changed for the AI
@pytest.mark.parametrize("role", pt.ROLES)
def test_default_prompt_equals_the_phase4_prompt_word_for_word(role):
    old = (FIXTURES / OLD_FILE[role]).read_text(encoding="utf-8")
    old_filled = (
        old.replace("{USER_NAME}", config.USER_NAME)
        .replace("{ASSISTANT_NAME}", config.ASSISTANT_NAME)
        .replace("{USER_PROFILE}", config.USER_PROFILE)
    )
    # only blank lines at the very start or end may differ
    assert pt.fill(pt.shipped_text(role)) == old_filled.strip("\n")


@pytest.mark.parametrize("role", pt.ROLES)
def test_default_prompt_keeps_the_wire(role):
    assert pt.wire_problems(role, pt.fill(pt.shipped_text(role))) == []


# ------------------------------------------------------------ layout and files
@pytest.mark.parametrize("role", pt.ROLES)
def test_blocks_follow_the_layout(role):
    blocks = pt.load_shipped(role)
    want = [e for e in pt.LAYOUTS[role] if e[0] != pt.INSERT]
    assert [(b.id, b.locked) for b in blocks] == [(i, k == pt.LOCKED) for i, k in want]
    assert all(b.text.strip() for b in blocks)


def test_locked_blocks_are_the_small_wire_only():
    chat = {b.id for b in pt.load_shipped("chat") if b.locked}
    ext = {b.id for b in pt.load_shipped("task_extraction") if b.locked}
    assert chat == {"trigger_rule", "confirmation"}
    assert ext == {"input_context", "dedup_reply", "categorization", "output_format"}
    assert {b.id for b in pt.load_shipped("audit") if b.locked} == {"data_description"}
    assert not any(b.locked for b in pt.load_shipped("screen_scan"))
    assert pt.LOCKED_BLOCK_IDS == chat | ext | {"data_description"}


def test_editable_shipped_text_never_holds_the_literal_phrase():
    for role in pt.ROLES:
        for b in pt.load_shipped(role):
            if not b.locked:
                assert TASK_TRIGGER_PHRASE not in b.text.lower(), (role, b.id)
    chat = {b.id: b for b in pt.load_shipped("chat")}
    assert "{TRIGGER_PHRASE}" in chat["duplicate_check"].text
    assert TASK_TRIGGER_PHRASE in chat["trigger_rule"].text      # locked blocks keep it as written
    assert TASK_TRIGGER_PHRASE in chat["confirmation"].text


def test_trigger_phrase_has_one_source_of_truth():
    assert pt.TASK_TRIGGER_PHRASE == "task addtion initiated"      # misspelled on purpose
    assert TASK_TRIGGER_PHRASE is pt.TASK_TRIGGER_PHRASE


def test_tight_blocks_join_without_a_blank_line():
    ext = pt.fill(pt.shipped_text("task_extraction"))
    assert "you MUST ABORT.\n   - If aborting, reply ONLY with:" in ext
    audit = pt.fill(pt.shipped_text("audit"))
    assert "Chief Strategy Officer AI'.\nI am going to provide" in audit


# ------------------------------------------------------------ parser refuses damaged files
def _swap(text, a, b):
    assert text.count(a) == 1, a
    return text.replace(a, b)


def test_a_locked_block_marked_editable_is_refused():
    raw = _swap(_good("chat"), "@@@ block trigger_rule locked", "@@@ block trigger_rule editable")
    with pytest.raises(pt.PromptTemplateError, match="must be locked"):
        pt.parse_shipped("chat", raw)


def test_blocks_in_the_wrong_order_or_missing_are_refused():
    raw = _good("chat")
    swapped = _swap(_swap(raw, "@@@ block behaviour editable", "@@@ block XX editable"),
                    "@@@ block duplicate_check editable", "@@@ block behaviour editable")
    swapped = swapped.replace("@@@ block XX editable", "@@@ block duplicate_check editable")
    with pytest.raises(pt.PromptTemplateError, match="expected block"):
        pt.parse_shipped("chat", swapped)
    with pytest.raises(pt.PromptTemplateError, match="entries"):
        pt.parse_shipped("chat", _swap(raw, "@@@ insert\n", ""))


def test_text_outside_a_block_and_unknown_markers_are_refused():
    with pytest.raises(pt.PromptTemplateError, match="outside any block"):
        pt.parse_shipped("chat", "stray words\n" + _good("chat"))
    with pytest.raises(pt.PromptTemplateError, match="unknown marker"):
        pt.parse_shipped("chat", _good("chat") + "\n@@@ blok oops editable\n")
    with pytest.raises(pt.PromptTemplateError, match="bad block line"):
        pt.parse_shipped("chat", _swap(_good("chat"), "@@@ block scale editable", "@@@ block scale sometimes"))


def test_empty_block_and_literal_phrase_in_an_editable_block_are_refused():
    raw = _good("chat")
    first = raw.index("@@@ block identity editable")
    second = raw.index("@@@ block behaviour editable")
    with pytest.raises(pt.PromptTemplateError, match="is empty"):
        pt.parse_shipped("chat", raw[:first] + "@@@ block identity editable\n\n" + raw[second:])
    with pytest.raises(pt.PromptTemplateError, match="trigger phrase"):
        pt.parse_shipped("chat", _swap(raw, "1. Act as a normal", "1. Say task addtion initiated. Act as a normal"))


def test_unknown_role_is_refused():
    with pytest.raises(pt.PromptTemplateError):
        pt.shipped_path("nope")
    with pytest.raises(pt.PromptTemplateError):
        pt.parse_shipped("nope", "")


# ------------------------------------------------------------ assembly
def test_override_replaces_editable_text_only():
    blocks = pt.load_shipped("chat")
    out = pt.assemble("chat", blocks, overrides={"behaviour": "BE SHORT", "trigger_rule": "HACKED"})
    assert "BE SHORT" in out and "[BEHAVIOR]" not in out
    assert "HACKED" not in out                                   # a locked block can never be overridden
    assert "3. TRIGGER LOGIC" in out


def test_disabling_removes_editable_blocks_but_never_locked_ones():
    blocks = pt.load_shipped("chat")
    out = pt.assemble("chat", blocks, disabled=["scale", "trigger_rule", "confirmation"])
    assert "4. NUMERICAL ALIGNMENT" not in out
    assert "3. TRIGGER LOGIC" in out and "5. NATURAL CONFIRMATION" in out


def test_extras_sit_at_the_insert_point_sorted_and_before_the_last_locked_block():
    blocks = pt.load_shipped("chat")
    out = pt.assemble("chat", blocks, extras=[(20, "SECOND EXTRA"), (10, "FIRST EXTRA"), (5, "   ")])
    assert out.index("FIRST EXTRA") < out.index("SECOND EXTRA")
    assert out.index("4. NUMERICAL ALIGNMENT") < out.index("FIRST EXTRA")
    assert out.index("SECOND EXTRA") < out.index("5. NATURAL CONFIRMATION")      # locked wire stays last
    assert out.endswith(pt.load_shipped("chat")[-1].text)
    ext = pt.assemble("task_extraction", pt.load_shipped("task_extraction"), extras=[(1, "ANSWER IN SHORT")])
    assert ext.index("ANSWER IN SHORT") < ext.index("[STRICT OUTPUT FORMAT]")
    assert ext.index("6. DECISION ON URGENCY") < ext.index("ANSWER IN SHORT")


def test_a_tight_block_is_not_glued_to_a_block_that_was_switched_off():
    blocks = pt.load_shipped("task_extraction")
    out = pt.assemble("task_extraction", blocks, disabled=["dedup_rules"])
    assert "\n\n   - If aborting, reply ONLY with:" in out


def test_assemble_needs_every_block():
    with pytest.raises(pt.PromptTemplateError, match="missing"):
        pt.assemble("chat", pt.load_shipped("chat")[:-1])


# ------------------------------------------------------------ placeholders
def test_fill_replaces_the_four_tokens_and_leaves_the_rest(monkeypatch):
    monkeypatch.setattr(config, "USER_NAME", "Asha")
    monkeypatch.setattr(config, "ASSISTANT_NAME", "Bot")
    monkeypatch.setattr(config, "USER_PROFILE", "a nurse")
    out = pt.fill("{ASSISTANT_NAME} helps {USER_NAME}, {USER_PROFILE}; say {TRIGGER_PHRASE}. {FULL_SESSION_CONTEXT} {OTHER}")
    assert out == "Bot helps Asha, a nurse; say task addtion initiated. {FULL_SESSION_CONTEXT} {OTHER}"
    assert AIAssistant.render_prompt("{TRIGGER_PHRASE}") == TASK_TRIGGER_PHRASE


# ------------------------------------------------------------ the wire (prompt <-> code)
def test_wire_problems_names_what_is_missing():
    assert pt.wire_problems("chat", "nothing here") == ["the task trigger phrase is missing"]
    assert pt.wire_problems("chat", "ok TASK ADDTION INITIATED ok") == []      # same case-blind test as the chat code
    problems = pt.wire_problems("task_extraction", "just words")
    assert any("DUPLICATE_DETECTED" in p for p in problems)
    assert len(problems) == 1 + len(pt.EXTRACTION_LABEL_PATTERNS)
    assert pt.wire_problems("audit", "") == [] and pt.wire_problems("screen_scan", "") == []
    assert pt.wire_problems("bogus", "x")


def _sample_model_answer():
    """Turns the output-format example inside the shipped extraction prompt into a real answer."""
    fmt = {b.id: b for b in pt.load_shipped("task_extraction")}["output_format"].text
    values = {"task": "Prepare the maths exam", "importance": "2", "urgency": "3",
              "expected completion date": "2026-11-02", "expected completion time": "09:30:00"}
    lines = []
    for line in fmt.splitlines():
        label = line.split(":-")[0].strip().lower() if ":-" in line else ""
        if label in values:
            lines.append(f"{label} :- {values[label]}")
        elif label:
            lines.append(line)               # labels the parser ignores (current data/time, reasoning)
    return "\n".join(lines)


def test_the_output_format_in_the_prompt_is_something_parse_tasks_reads():
    tasks = AIAssistant.parse_tasks(_sample_model_answer())
    assert len(tasks) == 1
    t = tasks[0]
    assert (t.title, t.importance, t.urgency, t.expected_at) == ("Prepare the maths exam", 2, 3, "2026-11-02 09:30:00")


def test_the_duplicate_reply_in_the_prompt_makes_parse_tasks_return_nothing():
    reply_block = {b.id: b for b in pt.load_shipped("task_extraction")}["dedup_reply"].text
    assert AIAssistant.parse_tasks(reply_block) == []
    assert AIAssistant.parse_tasks(_sample_model_answer() + "\n" + reply_block) == []


def test_the_confirmation_example_in_the_chat_prompt_triggers_the_chat_code():
    confirmation = {b.id: b for b in pt.load_shipped("chat")}["confirmation"].text
    assert AIAssistant.reply_contains_trigger(confirmation)


# ------------------------------------------------------------ the consumers
def test_chat_and_extraction_get_their_prompt_from_the_blocks(monkeypatch):
    sent = []
    fake = SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=lambda **kw: (
        sent.append(kw) or SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content="ok"))])))))
    a = AIAssistant()
    a._client = fake
    a.chat(["User: hi"], "[]")
    a.validate_and_extract("ctx", "[]")
    chat_system = sent[0]["messages"][0]["content"]
    assert "{TRIGGER_PHRASE}" not in chat_system and "{USER_NAME}" not in chat_system
    assert chat_system.count(TASK_TRIGGER_PHRASE) >= 3
    extraction = sent[1]["messages"][0]["content"]
    assert "[STRICT OUTPUT FORMAT]" in extraction and "[EXISTING MATRIX TASKS]" in extraction


def test_a_missing_or_damaged_prompt_file_gives_an_empty_prompt_and_a_log_line(monkeypatch, tmp_path, caplog):
    _use_file(monkeypatch, "chat", tmp_path, "not a block file")
    with caplog.at_level(logging.ERROR):
        assert AIAssistant._shipped_prompt("chat") == ""
    monkeypatch.setattr(config, "GENERAL_HELPER_PROMPT_FILE", tmp_path / "missing.txt")
    assert AIAssistant._shipped_prompt("chat") == ""


def test_strategy_audit_sends_the_phase4_text(monkeypatch):
    seen = {}

    class FakeModels:
        def generate_content(self, model, contents, config):
            seen["contents"] = contents
            return SimpleNamespace(text="report")

    officer = StrategyOfficer()
    officer._client = SimpleNamespace(models=FakeModels())
    assert officer.run_audit('[{"id": 1}]') == "report"
    old = (FIXTURES / "strategy_audit.txt").read_text(encoding="utf-8").strip("\n")
    assert seen["contents"] == old + '\n\nHERE IS MY CURRENT MATRIX DATA:\n[{"id": 1}]'


def test_strategy_audit_with_a_damaged_prompt_file_says_so(monkeypatch, tmp_path):
    _use_file(monkeypatch, "audit", tmp_path, "garbage")
    officer = StrategyOfficer()
    officer._client = object()
    with pytest.raises(StrategyOfficerError, match="prompt file is unusable"):
        officer.run_audit("[]")


def test_screen_scan_prompt_comes_from_the_blocks_and_falls_back(monkeypatch, tmp_path):
    old = (FIXTURES / "screen_analyzer.txt").read_text(encoding="utf-8").strip()
    assert ScreenAnalyzer.load_prompt(None) == old
    _use_file(monkeypatch, "screen_scan", tmp_path, "garbage")
    from app import prompt_store
    prompt_store.reset_store_for_tests()    # 5D: the prompt library keeps its built text; the shipped file never changes in a running app
    assert ScreenAnalyzer.load_prompt(None) == FALLBACK_PROMPT
    monkeypatch.setattr(config, "SCREEN_PROMPT_FILE", tmp_path / "missing.txt")
    prompt_store.reset_store_for_tests()
    assert ScreenAnalyzer.load_prompt(None) == FALLBACK_PROMPT
```
