"""
cloud_tasks.py
--------------
Phase 6B-1: the operation layer for tasks in Firebase (layout v2, see `firebase/DATA_LAYOUT.md`, "Phase 6 layout").

Firebase is the one source of truth for tasks. Every client sends OPERATIONS, never a whole task list:

    add      a new task (one transaction; "already there" means it was sent before, so it is never added twice)
    move     imp and urg only go up (one transaction stores the higher of the stored and the wanted value)
    delete   `deleted: true` marker; the task node is never removed and a delete is never undone
    done     `done: true` + `done_at` (or `done: false` to reopen); the task keeps its cell and history
    history  one entry under `history/<key>`
    set      change the title and/or the deadline (`expected_at`), and/or paths inside an extension module (`ext/<module>/...`, T003)

Rules this module lives by:
* Never raises into the caller. Every public method returns an `OpResult`. A cloud that cannot be reached puts the
  operation in the offline queue (saved on disk when a queue file is given) and the result says "queued".
* Field-level writes: an existing task is changed with one multi-path `update` of only the touched fields plus
  `updated_at` (the server clock) in the same write. The only whole-task write is the `move` transaction, which needs the
  stored value to take the maximum, and the first write of `add`.
* Every time stored is UTC text ending in `Z` (owner decision 2026-11-01). `updated_at` is always the server clock.
* The queue replays in order. Replay is safe: `add` aborts when the task already exists, `move` only raises values,
  the other operations write the same fields with the same keys again, and an operation for a task that is missing is dropped.
* Text that goes online passes through `redact_values` first (a saved key pasted into a title never leaves the machine).
* Automatic escalation (6B-4) is `escalate_task`: a `move` that raises only `urg`, saved under the FIXED history key `auto-24h` or
  `auto-1w`. Two clients bumping at once leave one urgency change and one history line (the second finds the value already
  raised and writes nothing; even a forced second write would only replace the same key). WHEN to escalate is decided by
  `app/data_store.py` (it needs the clock and the Warp state); this module only saves what it is told.
* Not here: the local cache and live listener (6B-2, `data_store.py`) and the migration (6B-3, `migration_v2.py`).
"""

from __future__ import annotations

import json
import os
import random
import re
import tempfile
import threading
import time
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable, Optional

from app import settings_store, task_ext
from app.cloud_sync import (SERVER_TIME, TASK_ROOT, CloudError, TransactionAbort, redact_values)
from app.logger import get_logger

log = get_logger(__name__)

QUEUE_VERSION = 1
MAX_QUEUE = 2000            # a very long offline spell must not grow the file forever; new operations are refused past this
TITLE_MAX = 500
LINE_MAX = 1000
IST = timezone(timedelta(hours=5, minutes=30))   # the owner's zone: old stored times without "Z" are read as this

_ID = re.compile(r"^[A-Za-z0-9_\-]{1,40}$")
_UTC_TEXT = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$")
_PUSH_CHARS = "-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz"   # Firebase's order-preserving alphabet
_KEY_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
SET_FIELDS = ("title", "expected_at")
AUTO_KEYS = ("auto-24h", "auto-1w")     # the only history keys of automatic escalation (DATA_LAYOUT rule 4 and 7; the rules accept them)


# ----------------------------------------------------------------------------
# Small helpers (ids, keys, times)
# ----------------------------------------------------------------------------

def push_id(now_ms: int, rand: Optional[Callable[[], float]] = None) -> str:
    """A Firebase-style push key: 8 characters from the time (so keys sort by creation) + 12 random characters.
    Unique even when created offline on two devices; never `max(id)+1`. Fits the rules (letters, digits, `_`, `-`, at most 40)."""
    rnd = rand or random.SystemRandom().random
    n, head = int(now_ms), []
    for _ in range(8):
        head.append(_PUSH_CHARS[n % 64])
        n //= 64
    tail = "".join(_PUSH_CHARS[int(rnd() * 64) % 64] for _ in range(12))
    return "".join(reversed(head)) + tail


_key_seq = [random.SystemRandom().randrange(36 ** 4 // 2)]   # random start per run, so two devices rarely share a suffix
_key_lock = threading.Lock()


_ORDERED_CHARS = "0123456789abcdefghijklmnopqrstuvwxyz"      # in character-code order, so a bigger number sorts as a bigger text


def _base36(n: int, width: int = 4) -> str:
    out = []
    for _ in range(width):
        out.append(_ORDERED_CHARS[n % 36])
        n //= 36
    return "".join(reversed(out))


def history_key(at_ms: int, rand: Optional[Callable[[], float]] = None) -> str:
    """`h<13-digit ms>-<4 of a-z0-9>`: the key shape the rules accept for a normal history entry.
    The last four characters COUNT UP within one run (6B-3), so two entries made in the same millisecond on this device sort in the
    order they were made (a display sorted by `(at_ms, key)` then shows "Created." before "Migrated"). A caller that passes `rand`
    (tests) gets random characters as before. Two devices in the same millisecond have no defined order, as before."""
    if rand is not None:
        return f"h{int(at_ms):013d}-" + "".join(_KEY_CHARS[int(rand() * 36) % 36] for _ in range(4))
    with _key_lock:
        _key_seq[0] = (_key_seq[0] + 1) % (36 ** 4)
        suffix = _base36(_key_seq[0])
    return f"h{int(at_ms):013d}-{suffix}"


def utc_text(value: Any) -> Optional[str]:
    """Any time value as UTC ISO text `YYYY-MM-DDTHH:MM:SSZ`, or None if it cannot be read.
    * aware datetime: converted to UTC;  naive datetime: read as this computer's local time (rule: convert to UTC before storing);
    * text ending in `Z`: kept (checked);  text without a zone (`2026-11-03 23:59:59` or `...T...`): old stored format, read as India time."""
    try:
        if isinstance(value, datetime):
            dt = value.astimezone(timezone.utc)
        else:
            text = str(value).strip()
            if _UTC_TEXT.match(text):
                datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ")      # reject 2026-13-45T..
                return text
            dt = datetime.strptime(text.replace("T", " ")[:19], "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST).astimezone(timezone.utc)
        return dt.strftime("%Y-%m-%dT%H:%M:%SZ")
    except (ValueError, TypeError, OverflowError, OSError):
        return None


def _is_level(v: Any) -> bool:
    return isinstance(v, int) and not isinstance(v, bool) and 1 <= v <= 3


@dataclass
class OpResult:
    """What every operation returns (no exception ever leaves this module).
    ok     the operation was sent, found already done, or safely queued; False means it was refused or lost
    state  sent | queued | noop | missing | deleted | invalid | full | error
    """
    ok: bool
    state: str
    task_id: str = ""
    message: str = ""
    value: Optional[dict] = None


# ----------------------------------------------------------------------------
# The operation layer
# ----------------------------------------------------------------------------

class TaskOps:
    """Sends task operations to Firebase through a `CloudStore` (real: `FirebaseCloudStore`; tests: `MemoryTreeCloud`).
    `queue_path=None` keeps the offline queue in memory only (tests); the app passes a file in the config folder."""

    def __init__(self, cloud, queue_path: Optional[Path] = None, clock: Optional[Callable[[], int]] = None,
                 rand: Optional[Callable[[], float]] = None):
        self.cloud = cloud
        self._path = Path(queue_path) if queue_path else None
        self._clock = clock or (lambda: int(time.time() * 1000))
        self._rand = rand
        self._lock = threading.RLock()         # guards the queue list
        self._send_lock = threading.Lock()     # one replay at a time
        self._queue: list[dict] = []
        self._error = ""
        self._rejected = 0
        self._last_sync_ms = 0
        self._load()

    # -- queue file -------------------------------------------------------------
    def _load(self) -> None:
        if self._path is None or not self._path.exists():
            return
        try:
            data = json.loads(self._path.read_text(encoding="utf-8"))
            ops = [o for o in (data.get("ops") or []) if isinstance(o, dict) and o.get("op") and o.get("id")]
            self._queue = ops
            self._rejected = int(data.get("rejected") or 0)
        except Exception as e:  # noqa: BLE001 - a damaged queue file must never stop the app
            log.warning("Task operation queue unreadable (%s); starting empty and keeping a copy", type(e).__name__)
            try:
                self._path.replace(self._path.with_name(f"{self._path.name}.corrupt-{datetime.now().strftime('%Y%m%d-%H%M%S')}"))
            except OSError:
                pass
            self._queue = []

    def _persist(self) -> None:
        if self._path is None:
            return
        with self._lock:
            payload = json.dumps({"version": QUEUE_VERSION, "ops": self._queue, "rejected": self._rejected}, ensure_ascii=False)
        try:
            self._path.parent.mkdir(parents=True, exist_ok=True)
            fd, tmp = tempfile.mkstemp(dir=str(self._path.parent), prefix=".ops-", suffix=".tmp")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    f.write(payload)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp, self._path)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)
        except OSError as e:
            log.warning("Could not save the task operation queue (%s)", type(e).__name__)

    # -- status -----------------------------------------------------------------
    def pending_count(self) -> int:
        with self._lock:
            return len(self._queue)

    def queued_ops(self) -> list:
        """A copy of the waiting operations, oldest first (for tests and the status screen)."""
        with self._lock:
            return json.loads(json.dumps(self._queue))

    def status(self) -> dict:
        with self._lock:
            pending = len(self._queue)
            state = "synced" if not pending else ("offline" if self._error else "pending")
            return {"state": state, "pending": pending, "last_error": self._error,
                    "rejected": self._rejected, "last_sync_ms": self._last_sync_ms}

    # -- public operations ----------------------------------------------------------
    def add_task(self, title: str, imp: int, urg: int, expected_at: Any = None, created_at: Any = None,
                 line: str = "Created.", task_id: Optional[str] = None, ext: Any = None) -> OpResult:
        """Adds a task. `task_id` is only for migration (the 14 old ids); new tasks get a push key made here, so the same
        call is safe to replay and never needs the network to pick an id. `ext` (optional) is the extension block of the new
        task, `{module: {"v": n, ...}}` (validated by `task_ext.clean_ext`)."""
        try:
            now = self._clock()
            title = self._text(title, TITLE_MAX, "title")
            if isinstance(title, OpResult):
                return title
            if not (_is_level(imp) and _is_level(urg)):
                return OpResult(False, "invalid", message="Importance and urgency must be whole numbers from 1 to 3.")
            tid = task_id or push_id(now, self._rand)
            if not _ID.match(str(tid)):
                return OpResult(False, "invalid", message="That task id is not allowed.")
            created = utc_text(created_at) if created_at is not None else utc_text(datetime.fromtimestamp(now / 1000, timezone.utc))
            if created is None:
                return OpResult(False, "invalid", task_id=tid, message="The creation time could not be read.")
            record: dict = {"title": title, "imp": imp, "urg": urg, "created_at": created}
            if expected_at not in (None, ""):
                due = utc_text(expected_at)
                if due is None:
                    return OpResult(False, "invalid", task_id=tid, message="The deadline could not be read.")
                record["expected_at"] = due
            if ext is not None:
                try:
                    record["ext"] = task_ext.clean_ext(ext, text_filter=redact_values)
                except task_ext.ExtError as e:
                    return OpResult(False, "invalid", task_id=tid, message=str(e))
            note = self._text(line, LINE_MAX, "history line", cut=True)
            if isinstance(note, OpResult):
                return note
            op = {"op": "add", "id": str(tid), "task": record, "at_ms": now, "key": history_key(now, self._rand), "line": note}
            return self._submit(op)
        except Exception:  # noqa: BLE001
            log.exception("add_task failed unexpectedly")
            return OpResult(False, "error", message="The task could not be added.")

    def move_task(self, task_id: str, imp: int, urg: int, line: str = "") -> OpResult:
        """Moves a task to a cell at least as high on both axes: the stored value is the higher of stored and wanted, so two
        devices moving at once agree and nothing is ever lowered. (The 'one importance step at a time' rule stays with the
        caller, as before.)"""
        try:
            if not _ID.match(str(task_id or "")):
                return OpResult(False, "invalid", message="That task id is not allowed.")
            if not (_is_level(imp) and _is_level(urg)):
                return OpResult(False, "invalid", task_id=task_id, message="Importance and urgency must be whole numbers from 1 to 3.")
            note = self._text(line, LINE_MAX, "history line", cut=True, allow_empty=True)
            if isinstance(note, OpResult):
                return note
            now = self._clock()
            return self._submit({"op": "move", "id": task_id, "imp": imp, "urg": urg, "at_ms": now,
                                 "key": history_key(now, self._rand), "line": note or f"Moved to importance {imp}, urgency {urg}."})
        except Exception:  # noqa: BLE001
            log.exception("move_task failed unexpectedly")
            return OpResult(False, "error", task_id=str(task_id), message="The task could not be moved.")

    def escalate_task(self, task_id: str, urg: int, key: str, line: str = "") -> OpResult:
        """Automatic escalation (6B-4): raises only `urg` (importance is never touched) and writes ONE history entry under the fixed
        key `auto-24h` or `auto-1w`. It is a `move` underneath, so the stored value is the higher of stored and wanted: if another
        client (or an earlier run) already raised it, nothing is written and the result is `noop`. A done or deleted task is never
        changed. The caller (`TaskStore`) decides whether it may be called at all (never while the time warp is on)."""
        try:
            if not _ID.match(str(task_id or "")):
                return OpResult(False, "invalid", message="That task id is not allowed.")
            if not _is_level(urg):
                return OpResult(False, "invalid", task_id=task_id, message="Urgency must be a whole number from 1 to 3.")
            if key not in AUTO_KEYS:
                return OpResult(False, "invalid", task_id=task_id, message="That is not an automatic history key.")
            note = self._text(line, LINE_MAX, "history line", cut=True, allow_empty=True)
            if isinstance(note, OpResult):
                return note
            now = self._clock()
            return self._submit({"op": "move", "id": str(task_id), "imp": 1, "urg": urg, "at_ms": now, "key": key,
                                 "line": note or f"[AUTO] Urgency raised to {urg}."})
        except Exception:  # noqa: BLE001
            log.exception("escalate_task failed unexpectedly")
            return OpResult(False, "error", task_id=str(task_id), message="The urgency could not be raised.")

    def delete_task(self, task_id: str) -> OpResult:
        """Marks a task deleted (`deleted: true`). The node stays, so the delete reaches every device and no stale copy can undo it."""
        return self._simple("delete", task_id)

    def set_done(self, task_id: str, done: bool = True, fields: Optional[dict] = None, at_ms: Optional[int] = None,
                 line: str = "") -> OpResult:
        """Finishing a task keeps it (greyed, can be reopened); `done=False` reopens it. `fields` (optional) are ready-made
        `ext/<module>/...` paths (from `task_ext.ext_paths`) written in the SAME multi-path update as `done` and `done_at`."""
        extra: dict = {}
        if fields:
            bad = self._bad_ext_keys(fields)
            if bad:
                return bad
            extra["fields"] = dict(fields)
        if at_ms is not None:      # T006: the caller computed `review/math.done_ms` and needs `done_at` to be exactly that
            if isinstance(at_ms, bool) or not isinstance(at_ms, int) or at_ms <= 0:
                return OpResult(False, "invalid", task_id=str(task_id), message="That completion time is not valid.")
            extra["at_ms"] = at_ms
        if line:                   # T006: history text (default "Marked done." / "Reopened.")
            note = self._text(line, LINE_MAX, "history line", cut=True)
            if isinstance(note, OpResult):
                return note
            extra["line"] = note
        return self._simple("done", task_id, done=bool(done), **extra)

    def set_ext(self, task_id: str, module: str, version: int, fields: dict, line: str = "") -> OpResult:
        """Writes only the named paths of one extension module (R3): ONE multi-path update with `ext/<module>/v`, the paths,
        `updated_at` and one history entry. `None` as a value deletes that path. A bad module name, path part or value (text over
        20000 characters, a list) is refused with state `invalid`. R9: when the stored `v` of the module is higher than `version`
        nothing is written and the result says to update the app."""
        try:
            try:
                paths = task_ext.ext_paths(module, version, fields, text_filter=redact_values)
            except task_ext.ExtError as e:
                return OpResult(False, "invalid", task_id=str(task_id), message=str(e))
            note = self._text(line or f"Updated {module}.", LINE_MAX, "history line", cut=True)
            if isinstance(note, OpResult):
                return note
            return self._simple("set", task_id, fields=paths, line=note)
        except Exception:  # noqa: BLE001
            log.exception("set_ext failed unexpectedly")
            return OpResult(False, "error", task_id=str(task_id), message="The task could not be changed.")

    def append_history(self, task_id: str, line: str, key: Optional[str] = None) -> OpResult:
        """Adds one history entry. A caller that retries the same event passes the same `key` so it is written once."""
        try:
            note = self._text(line, LINE_MAX, "history line", cut=True)
            if isinstance(note, OpResult):
                return note
            return self._simple("history", task_id, line=note, key=key)
        except Exception:  # noqa: BLE001
            log.exception("append_history failed unexpectedly")
            return OpResult(False, "error", task_id=str(task_id), message="The history line could not be added.")

    def set_fields(self, task_id: str, title: Optional[str] = None, expected_at: Any = "unchanged", line: str = "",
                   ext_fields: Optional[dict] = None) -> OpResult:
        """Changes the title and/or the deadline. `expected_at=None` clears the deadline; leave it out to keep it.
        `ext_fields` (optional, T004) are ready-made `ext/<module>/...` paths (from `task_ext.ext_paths`) written in the SAME update."""
        try:
            fields: dict = {}
            if ext_fields:
                bad = self._bad_ext_keys(ext_fields)
                if bad:
                    bad.task_id = str(task_id)
                    return bad
                fields.update(ext_fields)
            if title is not None:
                t = self._text(title, TITLE_MAX, "title")
                if isinstance(t, OpResult):
                    return t
                fields["title"] = t
            if expected_at != "unchanged":
                if expected_at in (None, ""):
                    fields["expected_at"] = None
                else:
                    due = utc_text(expected_at)
                    if due is None:
                        return OpResult(False, "invalid", task_id=str(task_id), message="The deadline could not be read.")
                    fields["expected_at"] = due
            if not fields:
                return OpResult(False, "invalid", task_id=str(task_id), message="Nothing to change.")
            note = self._text(line, LINE_MAX, "history line", cut=True, allow_empty=True)
            if isinstance(note, OpResult):
                return note
            return self._simple("set", task_id, fields=fields, line=note)
        except Exception:  # noqa: BLE001
            log.exception("set_fields failed unexpectedly")
            return OpResult(False, "error", task_id=str(task_id), message="The task could not be changed.")

    def flush(self) -> dict:
        """Sends the queued operations in order. Stops at the first one the cloud cannot take (a network problem), so the
        order is kept. Returns {sent, left, error}. Never raises."""
        sent = 0
        try:
            with self._send_lock:
                while True:
                    with self._lock:
                        if not self._queue:
                            break
                        op = self._queue[0]
                    try:
                        self._apply(op)
                    except CloudError as e:
                        with self._lock:
                            self._error = settings_store.redact_text(str(e) or "Could not reach Firebase.")
                            op["tries"] = int(op.get("tries") or 0) + 1
                        self._persist()
                        break
                    except Exception:  # noqa: BLE001 - a bug or a bad operation must not block the ones behind it
                        log.exception("A queued task operation failed and was dropped")
                        with self._lock:
                            self._rejected += 1
                    with self._lock:
                        if self._queue and self._queue[0] is op:
                            self._queue.pop(0)
                        self._error = ""
                        self._last_sync_ms = self._clock()
                    sent += 1
                    self._persist()
        except Exception:  # noqa: BLE001
            log.exception("flush failed unexpectedly")
        with self._lock:
            return {"sent": sent, "left": len(self._queue), "error": self._error}

    # -- internals ------------------------------------------------------------------
    @staticmethod
    def _text(value: Any, limit: int, what: str, cut: bool = False, allow_empty: bool = False):
        text = redact_values("" if value is None else str(value)).strip()
        if not text and not allow_empty:
            return OpResult(False, "invalid", message=f"The {what} cannot be empty.")
        if len(text) > limit:
            if not cut:
                return OpResult(False, "invalid", message=f"The {what} is longer than {limit} characters.")
            text = text[:limit - 1] + "…"
        return text

    @staticmethod
    def _bad_ext_keys(fields: Any) -> Optional[OpResult]:
        """None when every key is an `ext/<module>/...` path; otherwise a refusal (guards against writing a forbidden top-level field)."""
        if not isinstance(fields, dict) or any(not task_ext.is_ext_key(k) for k in fields):
            return OpResult(False, "invalid", message="Only extension paths can be written here.")
        return None

    def _simple(self, kind: str, task_id: str, **extra) -> OpResult:
        try:
            if not _ID.match(str(task_id or "")):
                return OpResult(False, "invalid", message="That task id is not allowed.")
            if kind == "set":
                allowed = {k: v for k, v in (extra.get("fields") or {}).items() if k not in SET_FIELDS}
                if not isinstance(extra.get("fields"), dict) or not extra["fields"] or (allowed and self._bad_ext_keys(allowed)):
                    return OpResult(False, "invalid", task_id=str(task_id), message="That field cannot be changed here.")
            elif kind == "done" and extra.get("fields"):
                bad = self._bad_ext_keys(extra["fields"])
                if bad:
                    bad.task_id = str(task_id)
                    return bad
            now = self._clock()
            op = {"op": kind, "id": str(task_id), "at_ms": now}
            op.update(extra)
            if kind in ("history", "set", "done"):
                op["key"] = extra.get("key") or history_key(now, self._rand)
            return self._submit(op)
        except Exception:  # noqa: BLE001
            log.exception("%s failed unexpectedly", kind)
            return OpResult(False, "error", task_id=str(task_id), message="The change could not be made.")

    def _submit(self, op: dict) -> OpResult:
        """Sends now when the queue is empty; otherwise goes behind the queue (order is kept). Any CloudError queues the operation."""
        op["op_id"] = f"{op['at_ms']}-{id(op) & 0xffff:04x}-{int((self._rand or random.random)() * 1e6):06d}"
        with self._lock:
            behind = bool(self._queue)
            if behind:
                if len(self._queue) >= MAX_QUEUE:
                    return OpResult(False, "full", task_id=op["id"], message="Too many changes are waiting to be sent. Reconnect and try again.")
                self._queue.append(op)
        if behind:
            self._persist()
            self.flush()
            with self._lock:
                still = any(o.get("op_id") == op["op_id"] for o in self._queue)
            return OpResult(True, "queued" if still else "sent", task_id=op["id"],
                            message="Waiting for the connection." if still else "")
        try:
            result = self._apply(op)
        except CloudError as e:
            return self._queue_after_failure(op, e)
        except Exception:  # noqa: BLE001
            log.exception("A task operation failed and was dropped")
            with self._lock:
                self._rejected += 1
            self._persist()
            return OpResult(False, "error", task_id=op["id"], message="The change could not be made.")
        with self._lock:
            self._error = ""
            self._last_sync_ms = self._clock()
        return result

    def _queue_after_failure(self, op: dict, e: Exception) -> OpResult:
        with self._lock:
            self._error = settings_store.redact_text(str(e) or "Could not reach Firebase.")
            if len(self._queue) >= MAX_QUEUE:
                return OpResult(False, "full", task_id=op["id"], message="Too many changes are waiting to be sent. Reconnect and try again.")
            op["tries"] = 1
            self._queue.append(op)
        self._persist()
        log.info("Task operation queued (offline): %s", op["op"])
        return OpResult(True, "queued", task_id=op["id"], message="Saved here; it will be sent when Firebase can be reached.")

    def _apply(self, op: dict) -> OpResult:
        """Runs one operation against the cloud. Raises CloudError when the cloud cannot be used (the caller queues it)."""
        kind, tid = op["op"], op["id"]
        node = f"{TASK_ROOT}/{tid}"
        at, key = int(op["at_ms"]), op.get("key")
        entry = lambda line: {"at_ms": at, "line": line}  # noqa: E731

        if kind == "add":
            record = dict(op["task"])
            record["updated_at"] = SERVER_TIME
            record["history"] = {key: entry(op.get("line") or "Created.")}

            def make(current):
                if current is not None:
                    raise TransactionAbort()        # already there: an earlier send arrived, so never a second copy
                return json.loads(json.dumps(record))
            committed, value = self.cloud.transaction(node, make)
            return OpResult(True, "sent" if committed else "noop", tid, "" if committed else "The task was already added.", value)

        if kind == "move":
            seen = {"why": ""}

            def raise_to(current):
                seen["why"] = ""
                if not isinstance(current, dict) or "title" not in current:
                    seen["why"] = "missing"
                    raise TransactionAbort()
                if current.get("deleted") is True:
                    seen["why"] = "deleted"
                    raise TransactionAbort()
                imp = max(int(current.get("imp") or 1), int(op["imp"]))
                urg = max(int(current.get("urg") or 1), int(op["urg"]))
                if imp == current.get("imp") and urg == current.get("urg"):
                    seen["why"] = "noop"
                    raise TransactionAbort()
                new = json.loads(json.dumps(current))
                new["imp"], new["urg"] = imp, urg
                new["updated_at"] = SERVER_TIME
                hist = new.get("history") if isinstance(new.get("history"), dict) else {}
                hist[key] = entry(op.get("line") or f"Moved to importance {imp}, urgency {urg}.")
                new["history"] = hist
                return new
            committed, value = self.cloud.transaction(node, raise_to)
            if committed:
                return OpResult(True, "sent", tid, "", value)
            why = seen["why"] or "noop"
            msg = {"missing": "That task is not in Firebase.", "deleted": "That task was deleted.",
                   "noop": "The task was already at that cell or higher."}[why]
            return OpResult(why in ("noop", "deleted"), why, tid, msg, value)

        # The other operations change an existing task with one multi-path update of only the touched fields.
        if self.cloud.get(f"{node}/title") is None:
            return OpResult(False, "missing", tid, "That task is not in Firebase.")
        changes: dict = {"updated_at": SERVER_TIME}
        extra_paths = (op.get("fields") or {}) if kind in ("set", "done") else {}
        for path, wanted in extra_paths.items():       # R9: never write a module that a newer client has already moved on
            m = task_ext.EXT_VERSION_RE.match(path)
            if m:
                stored = task_ext.whole_version(self.cloud.get(f"{node}/ext/{m.group(1)}/v"))
                if stored is not None and isinstance(wanted, int) and stored > wanted:
                    return OpResult(False, "invalid", tid, f"A newer version of the app wrote '{m.group(1)}' for this task: update the app to change it.")
        if kind == "delete":
            changes["deleted"] = True
        elif kind == "done":
            changes["done"] = bool(op["done"])
            if op["done"]:
                changes["done_at"] = at
            changes[f"history/{key}"] = entry(op.get("line") or ("Marked done." if op["done"] else "Reopened."))
            changes.update(extra_paths)
        elif kind == "history":
            changes[f"history/{key}"] = entry(op["line"])
        elif kind == "set":
            changes.update(op["fields"])        # title / expected_at / ext paths (None deletes a path)
            if op.get("line"):
                changes[f"history/{key}"] = entry(op["line"])
        else:
            raise ValueError(f"unknown operation {kind!r}")
        self.cloud.update(node, changes)
        return OpResult(True, "sent", tid)
