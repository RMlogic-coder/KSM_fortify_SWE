"""
data_store.py
-------------
Phase 6B-2: the task list. Firebase (`ksm/tasks`, layout v2, see `firebase/DATA_LAYOUT.md`) is the ONE source of truth;
`TaskStore` is only a cache of it for this computer.

How it works, in plain words:
* A live listener on `ksm/tasks` hands over the whole tree after every change. Each snapshot REPLACES the cache, so a
  task that is gone from Firebase is gone here too (S5: a stale cache never brings a deleted task back). The cache is
  never uploaded.
* Every change (add, move, delete) is an OPERATION sent through `app/cloud_tasks.py` (`TaskOps`). An operation that
  cannot be sent waits in a queue file in the config folder and is replayed in order on start and after reconnecting.
  What waits is shown on top of the cache, so an offline add is visible at once.
* The cache is saved to `tasks_cache.json` in the config folder so the app can show the last known tasks offline.
  `matrix_data_pro.json` is not touched any more (it is the source for the one-time migration, 6B-3).
* Guard: tasks are used only when `ksm/meta.schema` is 2 or more (known from Firebase, or from the saved cache while
  offline). Otherwise the store is "not ready": it shows no tasks, refuses changes and says "migration needed". The app
  can therefore never run on a half-converted layout.
* The GUI keeps the shape it always had (text id, local time text `YYYY-MM-DD HH:MM:SS`, history as a list of lines);
  the conversion from/to the stored UTC format happens only in this file.
* Nothing here raises into the GUI except `TaskStoreError` from add/delete/move (the WebAPI shows its text).
* Automatic escalation (6B-4, DATA_LAYOUT rule 7): `escalation_for` computes it from `expected_at` and the clock (24 hours or less
  left = urgency 3; 7 days or less = urgency at least 2; a done or deleted task is never escalated). `all_tasks()` SHOWS the computed
  urgency; `run_auto_escalation()` SAVES it through `TaskOps.escalate_task` (only goes up, fixed history keys `auto-24h` and
  `auto-1w`, so two computers doing it at once leave one change and one history line). Saving uses the REAL time and happens
  only while the time warp (Warp) is zero; with Warp on the screen shows the warped value and nothing is written.

Any UI that wants live updates can subscribe() a no-arg callback; it is called after every change.
"""

from __future__ import annotations

import json
import os
import tempfile
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable, Optional

from app import cloud_sync, settings_store, task_ext
from app.cloud_tasks import TaskOps
from app.logger import get_logger

log = get_logger(__name__)

TIME_FMT = "%Y-%m-%d %H:%M:%S"
UTC_FMT = "%Y-%m-%dT%H:%M:%SZ"
CACHE_VERSION = 1
ESCALATE_URGENT = timedelta(hours=24)      # 24 hours or less left (or overdue): urgency 3
ESCALATE_SOON = timedelta(days=7)          # 7 days or less left: urgency at least 2
ESCALATE_RETRY_S = 30.0                    # after a failed send, wait this long before trying again
PLAN_VERSION = 1                           # ext/plan module version this code writes (DATA_LAYOUT "Module shapes")
ESTIMATE_MAX_MIN = 14400
NOTE_MAX = 2000
MIGRATION_TEXT = ("Tasks live in Firebase, which is not converted to the new layout yet (migration needed). "
                  "Tasks cannot be shown or changed until that step has run.")


class TaskStoreError(RuntimeError):
    """Raised when the store refuses a change (not ready, not connected yet, or the operation layer refused it)."""


# ----------------------------------------------------------------------------
# Pure helpers: stored format <-> what the screen shows
# ----------------------------------------------------------------------------

def _local_from_dt(dt: datetime) -> str:
    return dt.astimezone().strftime(TIME_FMT)


def local_text_from_utc(value: Any) -> str:
    """`2026-11-03T18:29:59Z` -> this computer's local time as `YYYY-MM-DD HH:MM:SS`. Unreadable or empty -> ''."""
    try:
        dt = datetime.strptime(str(value), "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
        return _local_from_dt(dt)
    except (ValueError, TypeError, OverflowError, OSError):
        return ""


def local_text_from_ms(ms: Any) -> str:
    try:
        return _local_from_dt(datetime.fromtimestamp(int(ms) / 1000, timezone.utc))
    except (ValueError, TypeError, OverflowError, OSError):
        return ""


def _set_path(rec: dict, path: str, value: Any) -> None:
    """One multi-path key (`title`, `ext/work/sessions/s1`) applied to a stored record like Firebase does: `None` deletes the path
    and prunes the empty parents it leaves behind (Firebase keeps no empty objects)."""
    parts = [p for p in str(path).split("/") if p]
    if not parts:
        return
    chain = [rec]
    node = rec
    for part in parts[:-1]:
        nxt = node.get(part)
        if not isinstance(nxt, dict):
            if value is None:
                return
            nxt = node[part] = {}
        node = nxt
        chain.append(node)
    if value is None:
        node.pop(parts[-1], None)
        for i in range(len(chain) - 1, 0, -1):          # prune empty parents (never the record itself)
            if not chain[i]:
                chain[i - 1].pop(parts[i - 1], None)
    else:
        node[parts[-1]] = json.loads(json.dumps(value))


def _newer_module_wins(rec: dict, fields: Any) -> bool:
    """Mirror of the R9 check in `TaskOps._apply`: some `ext/<module>/v` in `fields` is lower than the stored `v`."""
    for path, wanted in (fields or {}).items():
        m = task_ext.EXT_VERSION_RE.match(str(path))
        if m:
            stored = task_ext.stored_version(rec, m.group(1))
            if stored is not None and isinstance(wanted, int) and stored > wanted:
                return True
    return False


def apply_op(snap: dict, op: dict) -> None:
    """The effect of one queued/sent operation on a dict `{task id: stored record}`. Mirrors the rules of
    `cloud_tasks.TaskOps._apply` (add only if absent, imp/urg only up, a deleted task stays deleted). Used to show waiting
    operations on top of the last snapshot. Idempotent."""
    kind, tid = op.get("op"), str(op.get("id"))
    at, key = op.get("at_ms"), op.get("key")
    if kind == "add":
        if tid in snap:
            return
        rec = json.loads(json.dumps(op.get("task") or {}))
        rec["history"] = {key or "h0": {"at_ms": at, "line": op.get("line") or "Created."}}
        snap[tid] = rec
        return
    rec = snap.get(tid)
    if not isinstance(rec, dict) or "title" not in rec:
        return
    if kind == "delete":
        rec["deleted"] = True
        return
    if rec.get("deleted") is True:
        return
    if kind in ("set", "done") and _newer_module_wins(rec, op.get("fields")):
        return                                       # R9: the cloud refuses the whole operation, so show nothing
    hist = rec.get("history")
    if not isinstance(hist, dict):
        hist = {}
        rec["history"] = hist
    if kind == "move":
        imp = max(int(rec.get("imp") or 1), int(op.get("imp") or 1))
        urg = max(int(rec.get("urg") or 1), int(op.get("urg") or 1))
        if imp == rec.get("imp") and urg == rec.get("urg"):
            return
        rec["imp"], rec["urg"] = imp, urg
        hist[key] = {"at_ms": at, "line": op.get("line") or f"Moved to importance {imp}, urgency {urg}."}
    elif kind == "done":
        rec["done"] = bool(op.get("done"))
        if op.get("done"):
            rec["done_at"] = at
        hist[key] = {"at_ms": at, "line": op.get("line") or ("Marked done." if op.get("done") else "Reopened.")}
        for path, value in (op.get("fields") or {}).items():       # ext paths written in the same update (T003)
            _set_path(rec, path, value)
    elif kind == "history":
        hist[key] = {"at_ms": at, "line": op.get("line") or ""}
    elif kind == "set":
        for field_name, value in (op.get("fields") or {}).items():
            _set_path(rec, field_name, value)          # plain fields and nested `ext/...` paths; None deletes
        if op.get("line"):
            hist[key] = {"at_ms": at, "line": op["line"]}


def escalation_for(rec: Any, now_utc: datetime) -> Optional[tuple]:
    """DATA_LAYOUT rule 7 for one stored record at the moment `now_utc` (a timezone-aware UTC time).
    Returns `(wanted_urgency, history_key, history_line)` when the urgency must go UP, otherwise None. Never lowers anything. None for a
    deleted or done task, for a task with no (or unreadable) `expected_at`, and when the stored urgency is already high enough."""
    if not isinstance(rec, dict) or rec.get("deleted") is True or rec.get("done") is True:
        return None
    try:
        due = datetime.strptime(str(rec.get("expected_at")), UTC_FMT).replace(tzinfo=timezone.utc)
        stored = int(rec.get("urg"))
    except (ValueError, TypeError, OverflowError):
        return None
    left = due - now_utc
    if left <= ESCALATE_URGENT:
        wanted, key, why = 3, "auto-24h", "24 hours or less left"
    elif left <= ESCALATE_SOON:
        wanted, key, why = 2, "auto-1w", "7 days or less left"
    else:
        return None
    if wanted <= stored:
        return None
    return wanted, key, f"[AUTO] Urgency raised to {wanted}: {why}."


def utc_ms(value: Any) -> Optional[int]:
    """Stored UTC text `YYYY-MM-DDTHH:MM:SSZ` as UTC milliseconds, or None when empty or unreadable."""
    try:
        dt = datetime.strptime(str(value), UTC_FMT).replace(tzinfo=timezone.utc)
        return int(dt.timestamp() * 1000)
    except (ValueError, TypeError, OverflowError, OSError):
        return None


def _to_int(value: Any) -> int:
    try:
        return int(value)
    except (ValueError, TypeError):
        return 0


def view_task(tid: str, rec: dict) -> Optional[dict]:
    """A stored record as the GUI knows a task, or None if the record is malformed."""
    try:
        imp, urg = int(rec["imp"]), int(rec["urg"])
        title = str(rec["title"])
    except (KeyError, ValueError, TypeError):
        return None
    hist = rec.get("history")
    entries = []
    if isinstance(hist, dict):
        for k, v in hist.items():
            if isinstance(v, dict):
                entries.append((_to_int(v.get("at_ms")), str(k), str(v.get("line") or "")))
    entries.sort()
    done_at = rec.get("done_at")
    return {
        "id": str(tid),
        "title": title,
        "imp": imp,
        "urg": urg,
        "created_at": local_text_from_utc(rec.get("created_at")),
        "expected_at": local_text_from_utc(rec.get("expected_at")),
        "history": [f"[{local_text_from_ms(at)}] {line}" for at, _, line in entries],
        # T003: extra facts for the Phase 7 screens (the existing keys above are unchanged)
        "ext": task_ext.ext_of(rec),
        "done": rec.get("done") is True,
        "done_ms": int(done_at) if isinstance(done_at, (int, float)) and not isinstance(done_at, bool) else None,
        "created_ms": utc_ms(rec.get("created_at")),
        "expected_ms": utc_ms(rec.get("expected_at")),
    }


def _tree_to_snap(tree: Any) -> dict:
    """What the listener delivers (a dict, or a list for dense integer keys, or None) as `{id: record}`. Records without
    the basic fields are ignored."""
    items: list = []
    if isinstance(tree, dict):
        items = list(tree.items())
    elif isinstance(tree, list):
        items = [(i, v) for i, v in enumerate(tree) if v is not None]
    out: dict = {}
    for k, v in items:
        if isinstance(v, dict) and "title" in v and "imp" in v and "urg" in v:
            out[str(k)] = v
        else:
            log.warning("Ignoring an unreadable task record in Firebase (%s)", str(k)[:40])
    return out


# ----------------------------------------------------------------------------
# The store
# ----------------------------------------------------------------------------

class TaskStore:
    def __init__(self, cloud=None, queue_path: Optional[Path] = None, cache_path: Optional[Path] = None,
                 background: bool = True, retry_s: Optional[float] = 30.0, max_retry_s: float = 300.0,
                 watch_s: Optional[float] = 15.0, ops: Optional[TaskOps] = None):
        folder = settings_store.config_dir()
        self._cloud = cloud if cloud is not None else cloud_sync.FirebaseCloudStore()
        self._cache_path = Path(cache_path) if cache_path else folder / "tasks_cache.json"
        self._ops = ops or TaskOps(self._cloud, Path(queue_path) if queue_path else folder / "task_ops_queue.json")
        self._background = background
        self._retry_s = retry_s                  # first pause before a retry; None = never retry (tests)
        self._max_retry_s = max_retry_s
        self._watch_s = watch_s                  # how often a dead listener / waiting queue is looked for; None = never (tests)

        self._lock = threading.RLock()
        self._connect_lock = threading.Lock()
        self._kick_lock = threading.Lock()
        self._thread: Optional[threading.Thread] = None
        self._again = False
        self._subscribers: list[Callable[[], None]] = []
        self._handle = None
        self._timer: Optional[threading.Timer] = None
        self._watch_timer: Optional[threading.Timer] = None
        self._delay = 0.0
        self._started = False
        self._stopped = False

        self.master_offset = timedelta(0)        # the desktop time warp (display only; NOTHING is written to Firebase while it is not zero)
        self._snap: dict = {}                    # last snapshot of ksm/tasks: {id: stored record}
        self._schema: Optional[int] = None       # ksm/meta.schema as last seen (Firebase, or the saved cache); 0 = missing
        self._checked = False                    # the schema was read from Firebase in this run
        self._seen = False                       # a snapshot arrived in this run
        self._escalated: set = set()             # (task id, history key) already handled in this run: not tried again
        self._esc_busy = False                   # a background escalation send is running
        self._esc_next = 0.0                     # time.time() before which a failed send is not retried
        self._events = 0
        self._last_event_ms = 0
        self._attempts = 0
        self._error = ""
        self._cache_warning = ""
        self._load_cache()

    # -- subscription -----------------------------------------------------
    def subscribe(self, callback: Callable[[], None]) -> None:
        self._subscribers.append(callback)

    def _notify(self) -> None:
        for cb in list(self._subscribers):
            try:
                cb()
            except Exception:  # noqa: BLE001 - one bad subscriber must not break the others
                log.exception("TaskStore subscriber failed")

    # -- the cache file ---------------------------------------------------------
    def _load_cache(self) -> None:
        path = self._cache_path
        if not path.exists():
            return
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            if not isinstance(data, dict) or not isinstance(data.get("tasks"), dict):
                raise ValueError("unexpected shape")
            schema = data.get("schema")
            self._snap = _tree_to_snap(data["tasks"])
            self._schema = int(schema) if isinstance(schema, int) and not isinstance(schema, bool) else None
        except (OSError, ValueError, TypeError) as e:
            stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
            try:
                path.replace(path.with_name(f"{path.name}.corrupt-{stamp}"))
            except OSError:
                pass
            self._snap, self._schema = {}, None
            self._cache_warning = f"The saved copy of the tasks could not be read ({type(e).__name__}); it will be loaded again from Firebase."
            log.warning(self._cache_warning)

    def _save_cache(self) -> None:
        with self._lock:
            payload = json.dumps({"version": CACHE_VERSION, "schema": self._schema, "tasks": self._snap}, ensure_ascii=False)
        try:
            self._cache_path.parent.mkdir(parents=True, exist_ok=True)
            fd, tmp = tempfile.mkstemp(dir=str(self._cache_path.parent), prefix=".tasks-", suffix=".tmp")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    f.write(payload)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp, self._cache_path)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)
        except OSError as e:
            log.warning("Could not save the task cache (%s)", type(e).__name__)

    # -- time helpers (display; the stored time is UTC) ---------------------------------
    def now(self) -> datetime:
        return datetime.now() + self.master_offset

    def now_str(self) -> str:
        return self.now().strftime(TIME_FMT)

    def _utc_now(self) -> datetime:
        """The REAL time in UTC (no warp). Tests replace this."""
        return datetime.now(timezone.utc)

    def now_utc(self) -> datetime:
        """The time the screen works with: real time plus the Warp offset, in UTC."""
        return self._utc_now() + self.master_offset

    @property
    def warped(self) -> bool:
        with self._lock:
            return self.master_offset != timedelta(0)

    def set_time_warp(self, days: float = 0, hours: float = 0) -> None:
        with self._lock:
            self.master_offset = timedelta(days=days, hours=hours)
        self._notify()

    # -- state ---------------------------------------------------------------------
    @property
    def ready(self) -> bool:
        """Tasks may be shown and changed only on layout v2 (schema 2 or more)."""
        with self._lock:
            return self._schema is not None and self._schema >= 2

    @property
    def load_warning(self) -> str:
        """A line for the red banner when the task list cannot be used (empty when all is well)."""
        with self._lock:
            if self._schema is not None and self._schema >= 2:
                return self._cache_warning
            if self._checked:
                return MIGRATION_TEXT
            return "Waiting for Firebase to open the task list" + (f" ({self._error})" if self._error else ".")

    def _require_ready(self) -> None:
        if not self.ready:
            with self._lock:
                checked = self._checked
            raise TaskStoreError(MIGRATION_TEXT if checked else "Not connected to Firebase yet, so tasks cannot be changed.")

    # -- reading -----------------------------------------------------------------
    def _view_snap(self) -> dict:
        with self._lock:
            snap = json.loads(json.dumps(self._snap))
        for op in self._ops.queued_ops():          # waiting changes are shown on top of the last snapshot
            try:
                apply_op(snap, op)
            except Exception:  # noqa: BLE001
                log.exception("A waiting task operation could not be shown")
        return snap

    def _views(self, include_done: bool) -> list[dict]:
        out = []
        now = self.now_utc()
        for tid, rec in self._view_snap().items():
            if not isinstance(rec, dict) or rec.get("deleted") is True:
                continue
            if rec.get("done") is True:
                if not include_done:
                    continue
            else:
                esc = escalation_for(rec, now)     # the screen shows the computed urgency (rule 7); run_auto_escalation saves it
                if esc is not None:
                    rec = dict(rec)
                    rec["urg"] = esc[0]
            task = view_task(tid, rec)
            if task is not None:
                out.append(task)
        out.sort(key=lambda t: (t["created_at"], t["id"]))
        return out

    def all_tasks(self) -> list[dict]:
        """Visible tasks (not deleted, not done), oldest first."""
        if not self.ready:
            return []
        return self._views(include_done=False)

    def every_task(self) -> list[dict]:
        """All tasks that are not deleted, done ones included, oldest first (T003; for the DONE tab and the work sessions)."""
        if not self.ready:
            return []
        return self._views(include_done=True)

    def get_task(self, task_id) -> Optional[dict]:
        """The view of one task, done or not; None when it is missing or deleted."""
        tid = str(task_id)
        return next((t for t in self.every_task() if t["id"] == tid), None)

    def as_json(self) -> str:
        return json.dumps(self.all_tasks(), indent=2)

    # -- changes (all go through the operation layer) -----------------------------------------
    def add_task(self, title: str, importance: int, urgency: int, expected_at: str, origin: str = "MANUAL", ext: Any = None,
                 estimate_min: Optional[int] = None, note: Optional[str] = None) -> dict:
        """expected_at must be 'YYYY-MM-DD HH:MM:SS' (this computer's local time). `ext` (optional) is the extension block of the
        new task, `{module: {"v": n, ...}}`. `estimate_min` and `note` (optional, T004) are written into `ext/plan`.
        Raises ValueError / TaskStoreError."""
        due = datetime.strptime(expected_at, TIME_FMT)       # raises if malformed
        self._require_ready()
        plan = self._plan_fields(estimate_min if estimate_min is not None else "unchanged", note if note is not None else "unchanged")
        if plan:
            ext = dict(ext or {})
            ext["plan"] = {"v": PLAN_VERSION, **{k.split("/", 1)[1]: v for k, v in plan.items() if k != "plan/v" and v is not None}}
        res = self._ops.add_task(title, int(importance), int(urgency), expected_at=due, line=f"[{origin}] Created.", ext=ext)
        if not res.ok:
            raise TaskStoreError(res.message or "The task could not be added.")
        self._notify()
        task = next((t for t in self.all_tasks() if t["id"] == res.task_id), None)
        return task or {"id": res.task_id, "title": str(title).strip(), "imp": int(importance), "urg": int(urgency),
                        "created_at": self.now_str(), "expected_at": expected_at, "history": []}

    def set_ext(self, task_id, module: str, version: int, fields: dict, line: str = "") -> dict:
        """Writes only the named paths of one extension module of a task (see `TaskOps.set_ext`). Returns the new view of the task.
        Raises TaskStoreError when the store is not ready, the task is missing or deleted, or the operation layer refuses it
        (bad module or path, a value over 20000 characters, a module written by a newer version of the app)."""
        self._require_ready()
        res = self._ops.set_ext(str(task_id), module, version, fields, line=line)
        if not res.ok or res.state in ("missing", "deleted"):
            raise TaskStoreError(res.message or "The task could not be changed.")
        self._notify()
        return self.get_task(task_id) or {}

    # -- Done, Reopen, Edit, the completed list (T004) ---------------------------------------------------------
    @staticmethod
    def _plan_fields(estimate_min: Any, note: Any) -> dict:
        """`ext/plan` paths for an estimate and/or a note (`"unchanged"` skips one, `None` clears it); `{}` when both are unchanged.
        Keys are `plan/<field>` so callers can see the module; `ext_paths` adds the `ext/` prefix later. Raises TaskStoreError."""
        out: dict = {}
        if estimate_min != "unchanged":
            if estimate_min is None:
                out["plan/estimate_min"] = None
            else:
                ok = isinstance(estimate_min, int) and not isinstance(estimate_min, bool) and 1 <= estimate_min <= ESTIMATE_MAX_MIN
                if not ok:
                    raise TaskStoreError(f"The estimate must be a whole number of minutes from 1 to {ESTIMATE_MAX_MIN}.")
                out["plan/estimate_min"] = estimate_min
        if note != "unchanged":
            text = None if note is None else str(note).strip()
            if text:
                if len(text) > NOTE_MAX:
                    raise TaskStoreError(f"The note is longer than {NOTE_MAX} characters.")
                out["plan/note"] = text
            else:
                out["plan/note"] = None
        if out:
            out["plan/v"] = PLAN_VERSION
        return out

    def _task_or_refuse(self, task_id, want_done: bool, what: str) -> dict:
        self._require_ready()
        task = self.get_task(task_id)
        if task is None:
            raise TaskStoreError("That task is not here any more (missing or deleted).")
        if task["done"] != want_done:
            raise TaskStoreError(f"That task is {'already done' if task['done'] else 'not done'}, so it cannot be {what}.")
        return task

    def set_done(self, task_id, extra_fields: Optional[dict] = None, at_ms: Optional[int] = None, line: str = "") -> dict:
        """Marks an active task done (it keeps its cell and history; `all_tasks()` hides it, `done_tasks()` lists it). `extra_fields`
        are ready-made `ext/<module>/...` paths (T006 attaches `ext/review` here), written in the SAME update as `done` and `done_at`.
        `at_ms` (optional, T006) fixes `done_at` to a value the caller already used inside those paths; `line` replaces "Marked done.".
        Raises TaskStoreError for a missing, deleted or already-done task (nothing is written). Returns the new view."""
        task = self._task_or_refuse(task_id, False, "marked done")
        res = self._ops.set_done(task["id"], True, fields=extra_fields, at_ms=at_ms, line=line)
        if not res.ok or res.state in ("missing", "deleted"):
            raise TaskStoreError(res.message or "The task could not be marked done.")
        self._notify()
        return self.get_task(task["id"]) or task

    def reopen_task(self, task_id) -> dict:
        """Brings a done task back: same cell, history, sessions and review stay. Raises TaskStoreError when it is not done (or gone)."""
        task = self._task_or_refuse(task_id, True, "reopened")
        res = self._ops.set_done(task["id"], False)
        if not res.ok or res.state in ("missing", "deleted"):
            raise TaskStoreError(res.message or "The task could not be reopened.")
        self._notify()
        return self.get_task(task["id"]) or task

    def done_tasks(self) -> list[dict]:
        """Done tasks (not deleted), newest completion first; a task finished by an old client is listed too."""
        return sorted((t for t in self.every_task() if t["done"]), key=lambda t: (t["done_ms"] or 0, t["id"]), reverse=True)

    def edit_task(self, task_id, title: Optional[str] = None, expected_at: Any = "unchanged",
                  estimate_min: Any = "unchanged", note: Any = "unchanged") -> dict:
        """Edits an ACTIVE task with ONE update and ONE history line: title, deadline (`None` clears it; text `YYYY-MM-DD HH:MM:SS`
        local time), estimate in minutes (`None` clears it) and note (`None` or empty clears it). Importance and urgency never change here
        (a later deadline does not lower an urgency that already escalated). Done, deleted or missing tasks are refused
        (Reopen first). A change that changes nothing writes nothing. Raises TaskStoreError / ValueError (bad deadline text)."""
        task = self._task_or_refuse(task_id, False, "edited")
        parts, ext_fields = [], {}
        new_title = None
        if title is not None:
            t = str(title).strip()
            if t != task["title"]:
                new_title = t
                parts.append(f'title "{task["title"]}" -> "{t}"')
        due_arg: Any = "unchanged"
        if expected_at != "unchanged":
            if expected_at in (None, ""):
                due_new = ""
            else:
                datetime.strptime(expected_at, TIME_FMT)       # raises ValueError if malformed
                due_new = expected_at
            if due_new != task["expected_at"]:
                due_arg = None if due_new == "" else datetime.strptime(due_new, TIME_FMT)
                parts.append(f"deadline {task['expected_at'] or 'none'} -> {due_new or 'none'}")
        plan_old = task_ext.module_of({"ext": task["ext"]}, "plan", PLAN_VERSION) or {}
        if task_ext.stored_version({"ext": task["ext"]}, "plan") is not None and task_ext.module_of({"ext": task["ext"]}, "plan", PLAN_VERSION) is None \
                and (estimate_min != "unchanged" or note != "unchanged"):
            raise TaskStoreError("A newer version of the app wrote the plan of this task: update the app to change it.")
        plan = self._plan_fields(estimate_min, note)
        if plan:
            est_old, note_old = plan_old.get("estimate_min"), plan_old.get("note")
            changed = {}
            if "plan/estimate_min" in plan and plan["plan/estimate_min"] != est_old:
                changed["estimate_min"] = plan["plan/estimate_min"]
                parts.append(f"estimate {est_old if est_old is not None else 'none'} -> "
                             f"{(str(plan['plan/estimate_min']) + ' min') if plan['plan/estimate_min'] is not None else 'none'}")
            if "plan/note" in plan and plan["plan/note"] != note_old:
                changed["note"] = plan["plan/note"]
                parts.append("note changed" if plan["plan/note"] is not None else "note removed")
            if changed:
                ext_fields = task_ext.ext_paths("plan", PLAN_VERSION, changed)
        if not parts:
            return task                                         # nothing changed: nothing written
        res = self._ops.set_fields(task["id"], title=new_title, expected_at=due_arg, line="Edited: " + "; ".join(parts),
                                   ext_fields=ext_fields or None)
        if not res.ok or res.state in ("missing", "deleted"):
            raise TaskStoreError(res.message or "The task could not be edited.")
        self._notify()
        return self.get_task(task["id"]) or task

    def delete_task(self, task_id) -> None:
        """Marks the task deleted in Firebase (it is never removed there). A task that is already gone is not an error."""
        self._require_ready()
        res = self._ops.delete_task(str(task_id))
        if not res.ok and res.state != "missing":
            raise TaskStoreError(res.message or "The task could not be deleted.")
        self._notify()

    def migrate_task(self, task_id, new_imp: int, new_urg: int) -> Optional[dict]:
        """Manual drag-and-drop move. Only to an equal-or-higher cell, one importance step at a time (the rule stays here;
        Firebase's rules only forbid going down). Returns None when the move is not allowed or the task is gone."""
        self._require_ready()
        tid = str(task_id)
        task = next((t for t in self.all_tasks() if t["id"] == tid), None)
        if task is None:
            return None
        new_imp, new_urg = int(new_imp), int(new_urg)
        if new_imp < task["imp"] or new_urg < task["urg"] or abs(new_imp - task["imp"]) > 1:
            return None
        res = self._ops.move_task(tid, new_imp, new_urg, line=f"[MANUAL] Migrated: {task['imp']},{task['urg']} -> {new_imp},{new_urg}")
        if res.state in ("missing", "deleted"):         # gone or deleted on another device: nothing was written
            return None
        if not res.ok:
            raise TaskStoreError(res.message or "The task could not be moved.")
        self._notify()
        return next((t for t in self.all_tasks() if t["id"] == tid), task)

    def run_auto_escalation(self) -> bool:
        """Saves automatic escalation (DATA_LAYOUT rule 7). Called often (every screen refresh), so it is cheap and never blocks on
        the network: the sends run in a background thread (in the foreground when the store was made with `background=False`).
        Writes nothing while Warp is not zero, while the store is not ready, or for a done, deleted or already-high-enough task.
        Returns True when at least one change was found to send, False otherwise. Never raises."""
        try:
            if self._stopped or not self.ready or self.warped or time.time() < self._esc_next:
                return False
            now = self._utc_now()                    # the REAL clock: a saved value must never come from the warp
            todo = []
            for tid, rec in self._view_snap().items():
                esc = escalation_for(rec, now)
                if esc is not None and (tid, esc[1]) not in self._escalated:
                    todo.append((tid, esc))
            if not todo:
                return False
            if not self._background:
                self._send_escalations(todo)
                return True
            with self._lock:
                if self._esc_busy:
                    return True                      # the next refresh looks again
                self._esc_busy = True
            threading.Thread(target=self._send_escalations, args=(todo,), daemon=True, name="ksm-tasks-escalate").start()
            return True
        except Exception:  # noqa: BLE001 - escalation must never break the screen
            log.exception("Automatic escalation failed")
            return False

    def _send_escalations(self, todo: list) -> None:
        changed = False
        try:
            for tid, (urg, key, line) in todo:
                if self._stopped or self.warped:      # Warp may have been switched on while waiting: write nothing
                    break
                res = self._ops.escalate_task(tid, urg, key, line=line)
                if res.state in ("error", "full"):
                    self._esc_next = time.time() + ESCALATE_RETRY_S
                    break
                with self._lock:
                    self._escalated.add((tid, key))
                changed = changed or res.state in ("sent", "queued")
        except Exception:  # noqa: BLE001
            log.exception("Automatic escalation could not be saved")
            self._esc_next = time.time() + ESCALATE_RETRY_S
        finally:
            with self._lock:
                self._esc_busy = False
        if changed:
            self._notify()

    # -- connection to Firebase ---------------------------------------------------------------
    def start(self) -> None:
        """Opens the connection in the background (checks the layout, opens the live listener, sends what waits).
        Returns at once. Never raises."""
        with self._lock:
            if self._started:
                return
            self._started = True
            self._stopped = False
        self._kick()
        self._arm_watch()

    def stop(self) -> None:
        with self._lock:
            self._stopped = True
            watch, self._watch_timer = self._watch_timer, None
        if watch is not None:
            watch.cancel()
        self._cancel_retry()
        self._close()

    def sync_now(self) -> None:
        """Asks for a re-check and a send of waiting changes right away. Returns at once."""
        self._kick()

    def _kick(self) -> None:
        if self._stopped:
            return
        if not self._background:
            self._run_safely()
            return
        with self._kick_lock:
            if self._thread is not None:
                self._again = True               # a run is busy (maybe waiting on a slow network): run once more after it
                return
            self._thread = threading.Thread(target=self._loop, daemon=True, name="ksm-tasks-live")
            self._thread.start()

    def _loop(self) -> None:
        while True:
            self._run_safely()
            with self._kick_lock:
                if not self._again:
                    self._thread = None
                    return
                self._again = False

    def _run_safely(self) -> None:
        try:
            self._connect()
        except Exception:  # noqa: BLE001
            log.exception("Task connection run failed")

    def _record_error(self, e: Exception) -> None:
        msg = settings_store.redact_text(str(e) or type(e).__name__)
        with self._lock:
            self._error = msg
        log.info("Tasks: %s", msg)

    def _connect(self) -> None:
        """One pass: read the layout version, open the listener if needed, send the waiting operations. Blocking (the
        network). Safe to repeat."""
        with self._connect_lock:
            if self._stopped:
                return
            try:
                raw = self._cloud.get(f"{cloud_sync.META_PATH}/schema")
            except Exception as e:  # noqa: BLE001 - offline: keep working from the saved copy, retry later
                self._record_error(e)
                self._schedule_retry()
                return
            schema = int(raw) if isinstance(raw, (int, float)) and not isinstance(raw, bool) else 0
            with self._lock:
                changed = schema != self._schema
                self._schema = schema
                self._checked = True
            if schema < 2:                          # guard: never work on a half-converted layout
                self._close()
                with self._lock:
                    self._snap, self._seen, self._error = {}, False, ""
                self._cancel_retry()
                self._save_cache()
                self._notify()
                return
            if changed:
                self._save_cache()
            with self._lock:
                need_listener = self._handle is None
            if need_listener:
                try:
                    handle = self._cloud.listen(cloud_sync.TASK_ROOT, self._on_tree)
                except Exception as e:  # noqa: BLE001
                    self._record_error(e)
                    self._schedule_retry()
                    return
                with self._lock:
                    self._handle = handle
            result = self._ops.flush()                # sends what waited while offline, in order
            if result.get("error") and result.get("left"):
                self._record_error(RuntimeError(result["error"]))
                self._schedule_retry()
                return
            with self._lock:
                self._error = ""
                self._attempts = 0
            self._delay = 0.0
            self._cancel_retry()
            self._notify()

    def _on_tree(self, tree: Any) -> None:
        """Called by the listener (on the SDK's thread) with the whole `ksm/tasks` tree after each change. The snapshot
        replaces the cache: a task that is not in it any more is gone (S5)."""
        if self._stopped:
            return
        snap = _tree_to_snap(tree)
        with self._lock:
            self._snap = snap
            self._seen = True
            self._events += 1
            self._last_event_ms = int(time.time() * 1000)
        self._save_cache()
        self._notify()

    def _close(self) -> None:
        with self._lock:
            handle, self._handle = self._handle, None
        if handle is not None:
            try:
                handle.close()
            except Exception:  # noqa: BLE001
                log.exception("Could not close the task listener")

    def _schedule_retry(self) -> None:
        if self._retry_s is None or self._stopped:
            return
        with self._lock:
            self._delay = min(self._max_retry_s, self._retry_s if self._delay <= 0 else self._delay * 2)
            if self._timer is not None:
                self._timer.cancel()
            self._timer = threading.Timer(self._delay, self._kick)
            self._timer.daemon = True
            self._timer.start()

    def _cancel_retry(self) -> None:
        with self._lock:
            timer, self._timer = self._timer, None
        if timer is not None:
            timer.cancel()

    # -- the watchdog: a dead listener is replaced, waiting changes are retried ----------------------
    def _arm_watch(self) -> None:
        if self._watch_s is None or self._stopped:
            return
        with self._lock:
            if self._stopped:
                return
            timer = threading.Timer(self._watch_s, self._watch_tick)
            timer.daemon = True
            self._watch_timer = timer
        timer.start()

    def _watch_tick(self) -> None:
        try:
            if self._stopped:
                return
            with self._lock:
                handle = self._handle
                checked, schema = self._checked, self._schema
            if handle is not None and not handle.alive and not getattr(handle, "closed", False):
                with self._lock:
                    self._attempts += 1
                    n = self._attempts
                    self._error = f"The live connection to Firebase was lost. Reconnecting (try {n})..."
                log.warning("Tasks: the listener died; reconnecting (try %d)", n)
                self._close()
                self._kick()
            elif (checked and (schema is None or schema < 2)) or self._ops.pending_count() > 0:
                self._kick()                       # look again for the migration / send what waits
        except Exception:  # noqa: BLE001
            log.exception("Task watchdog failed")
        finally:
            self._arm_watch()

    # -- what the screens show ----------------------------------------------------------------------------
    def status(self) -> dict:
        q = self._ops.status()
        with self._lock:
            h = self._handle
            listening = h is not None and not getattr(h, "closed", False) and getattr(h, "alive", True)
            ready = self._schema is not None and self._schema >= 2
            migration = self._checked and not ready
            error = self._error or (q.get("last_error") or "")
            pending = int(q.get("pending") or 0)
            if migration:
                state = "migration"
            elif not ready:
                state = "offline" if error else "pending"
            elif pending:
                state = "offline" if error else "pending"
            elif listening and self._seen:
                state = "synced"
            else:
                state = "offline" if error else "pending"
            return {"state": state, "switch": True, "ready": ready, "migration_needed": migration,
                    "pending": pending, "last_error": settings_store.redact_text(str(error)),
                    "listening": listening, "events": self._events, "last_event_ms": self._last_event_ms,
                    "reconnecting": self._attempts > 0, "attempts": self._attempts,
                    "last_sync_ms": int(q.get("last_sync_ms") or 0), "rejected": int(q.get("rejected") or 0)}

    def pending_count(self, prefix: Optional[str] = None) -> int:
        return self._ops.pending_count()
