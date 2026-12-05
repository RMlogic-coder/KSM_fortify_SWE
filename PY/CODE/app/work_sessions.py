"""
work_sessions.py
----------------
Phase 7 (T005): the work-session engine: a start/stop timer on ONE task at a time, check-ins, a crash-safe heartbeat, and
manual add / edit / delete of sessions. Design: `ACTIVE_DOCS/reference/PHASE7_DESIGN.md` section 3; wire shape: `firebase/DATA_LAYOUT.md`
"Extension slots", module `work` version 1:

    ext/work/sessions/<s + 13-digit start ms + - + 4 chars>/{start_ms, stop_ms (ABSENT while running), src, imp, urg, dev}

Rules this module lives by:
* No threads, no web code. The caller (T007) calls `tick()` about every 30 seconds and `stop_all()` on shutdown. The clock and the
  heartbeat file are injectable, so tests need no real time.
* It talks to the store ONLY through `get_task`, `every_task`, `set_ext` and `warped`.
* Public methods never raise: they return `{"ok": bool, "error": str, ...}`.
* Raw UTC milliseconds are stored. `split_by_local_day` splits at LOCAL midnight only when something is displayed.
* The heartbeat file (`work_beat.json`, config folder) is local only and never uploaded.
* R9: a task whose stored `work` module has a higher `v` than this code implements is never started or edited here.
"""

from __future__ import annotations

import functools
import json
import os
import random
import tempfile
import threading
import time
from datetime import date, datetime, timedelta, timezone, tzinfo
from pathlib import Path
from typing import Any, Callable, Optional

from app import settings_store, task_ext
from app.logger import get_logger

log = get_logger(__name__)

MODULE = "work"
VERSION = 1
MINUTE_MS = 60_000
CHECKIN_FIRST_MS = 15 * MINUTE_MS       # first check-in, and the first interval
CHECKIN_STEP_MS = 15 * MINUTE_MS        # every next interval is this much longer ...
CHECKIN_MAX_MS = 60 * MINUTE_MS         # ... up to this
CHECKIN_ANSWER_MS = 2 * MINUTE_MS       # no answer within this: the session stops when the prompt appeared
BEAT_MS = 30_000                        # heartbeat file is touched at most this often
MAX_SESSION_MS = 24 * 60 * MINUTE_MS
BEAT_FILE = "work_beat.json"
_KEY_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
SRC_VALUES = ("timer", "manual", "edited", "auto")


# ----------------------------------------------------------------------------
# Pure helpers
# ----------------------------------------------------------------------------

def checkin_offset_ms(n: int) -> int:
    """Milliseconds into a session at which check-in number `n` (0, 1, 2, ...) is due: 15, 45, 90, 150, 210, 270 ... minutes.
    The interval before check-in k is min(15 + 15k, 60) minutes."""
    total = 0
    for k in range(max(0, int(n)) + 1):
        total += min(CHECKIN_FIRST_MS + k * CHECKIN_STEP_MS, CHECKIN_MAX_MS)
    return total


def new_session_key(start_ms: int, rand: Optional[Callable[[], float]] = None) -> str:
    """`s` + 13-digit start ms + `-` + 4 chars of a-z0-9 (the style of `history_key`)."""
    r = rand or random.random
    suffix = "".join(_KEY_CHARS[min(35, int(r() * 36))] for _ in range(4))
    return f"s{int(start_ms):013d}-{suffix}"


def _midnight_ms(d: date, tz: Optional[tzinfo]) -> int:
    naive = datetime(d.year, d.month, d.day)
    aware = naive.replace(tzinfo=tz) if tz is not None else naive.astimezone()
    return int(aware.timestamp() * 1000)


def split_by_local_day(start_ms: int, stop_ms: int, tz: Optional[tzinfo] = None) -> list:
    """Splits [start_ms, stop_ms) at local midnight: a list of `(YYYY-MM-DD, part_start_ms, part_stop_ms)` that add up to the whole.
    `tz=None` means this computer's local zone. An empty or reversed range gives []."""
    start_ms, stop_ms = int(start_ms), int(stop_ms)
    if stop_ms <= start_ms:
        return []
    day = datetime.fromtimestamp(start_ms / 1000, tz).date() if tz is not None else datetime.fromtimestamp(start_ms / 1000).date()
    parts, cur = [], start_ms
    while cur < stop_ms:
        nxt = _midnight_ms(day + timedelta(days=1), tz)
        end = min(stop_ms, nxt)
        if end <= cur:                       # a zone oddity must never loop forever
            end = stop_ms
        parts.append((day.isoformat(), cur, end))
        cur, day = end, day + timedelta(days=1)
    return parts


def length_text(ms: int) -> str:
    """`1h 05m`, `45m`, `0m` (history lines)."""
    minutes = max(0, int(ms)) // MINUTE_MS
    return f"{minutes // 60}h {minutes % 60:02d}m" if minutes >= 60 else f"{minutes}m"


def _clock_text(ms: int) -> str:
    return datetime.fromtimestamp(int(ms) / 1000).strftime("%Y-%m-%d %H:%M")


def _is_ms(v: Any) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool) and v == v and v >= 0 and float(v).is_integer()


def _read_sessions(view: Optional[dict]) -> dict:
    """`{key: {start_ms, stop_ms|None, src, imp, urg, dev}}` from a task view; malformed entries are skipped (R4)."""
    mod = task_ext.module_of({"ext": (view or {}).get("ext")}, MODULE, VERSION) or {}
    raw = mod.get("sessions")
    out: dict = {}
    if not isinstance(raw, dict):
        return out
    for key, s in raw.items():
        if not isinstance(s, dict) or not _is_ms(s.get("start_ms")):
            continue
        stop = s.get("stop_ms")
        if stop is not None and not (_is_ms(stop) and stop >= s["start_ms"]):
            continue
        out[str(key)] = {"key": str(key), "start_ms": int(s["start_ms"]), "stop_ms": int(stop) if stop is not None else None,
                         "src": s.get("src") if s.get("src") in SRC_VALUES else "timer", "imp": s.get("imp"), "urg": s.get("urg"),
                         "dev": s.get("dev") if isinstance(s.get("dev"), str) else ""}
    return out


def _safe(fn):
    """Public methods never raise into the caller."""
    @functools.wraps(fn)
    def wrapper(self, *a, **kw):
        try:
            return fn(self, *a, **kw)
        except Exception as e:  # noqa: BLE001
            log.exception("work_sessions.%s failed unexpectedly", fn.__name__)
            return {"ok": False, "error": "The work session could not be changed (%s)." % type(e).__name__}
    return wrapper


def _fail(text: str, **extra) -> dict:
    return {"ok": False, "error": text, **extra}


# ----------------------------------------------------------------------------
# The engine
# ----------------------------------------------------------------------------

class WorkSessions:
    def __init__(self, store, device_id: str, clock: Optional[Callable[[], int]] = None, beat_path: Optional[Path] = None,
                 rand: Optional[Callable[[], float]] = None):
        self.store = store
        self.device_id = str(device_id)
        self._clock = clock or (lambda: int(time.time() * 1000))
        self._beat_path = Path(beat_path) if beat_path else settings_store.config_dir() / BEAT_FILE
        self._rand = rand
        self._lock = threading.RLock()
        self._run: Optional[dict] = None          # {task_id, key, start_ms, n (next check-in), prompt_ms (or None), last_beat}

    # -- reading ----------------------------------------------------------------------------------------------
    def sessions_of(self, task_id: str) -> list:
        """The sessions of one task, oldest first (a running one has `stop_ms` None and `running` True)."""
        view = self.store.get_task(task_id)
        out = sorted(_read_sessions(view).values(), key=lambda s: (s["start_ms"], s["key"]))
        return [dict(s, running=s["stop_ms"] is None) for s in out]

    def total_ms(self, task_id: str, until_ms: Optional[int] = None) -> int:
        """Closed sessions summed, plus the running one up to `until_ms` (default: now)."""
        until = int(until_ms) if until_ms is not None else self._clock()
        total = 0
        for s in self.sessions_of(task_id):
            total += (s["stop_ms"] - s["start_ms"]) if s["stop_ms"] is not None else max(0, until - s["start_ms"])
        return total

    def running(self) -> Optional[dict]:
        """None, or `{task_id, title, session_key, start_ms, elapsed_ms, checkin_due, checkin_deadline_ms}` for the session started here."""
        with self._lock:
            run = dict(self._run) if self._run else None
        if run is None:
            return None
        view = self.store.get_task(run["task_id"])
        now = self._clock()
        return {"task_id": run["task_id"], "title": view["title"] if view else "", "session_key": run["key"],
                "start_ms": run["start_ms"], "elapsed_ms": max(0, now - run["start_ms"]),
                "checkin_due": run["prompt_ms"] is not None,
                "checkin_deadline_ms": run["prompt_ms"] + CHECKIN_ANSWER_MS if run["prompt_ms"] is not None else None}

    # -- timer --------------------------------------------------------------------------------------------------
    @_safe
    def start(self, task_id: str) -> dict:
        """Starts a session on an active task; a running one (on another task) is stopped at the same millisecond. Refused for a done,
        deleted or missing task, while the Time Warp is on (the timer must use the real clock), and for a task whose `work` module was
        written by a newer app (R9)."""
        with self._lock:
            if getattr(self.store, "warped", False):
                return _fail("The timer cannot start while the time warp is on.")
            tid = str(task_id)
            view = self.store.get_task(tid)
            if view is None:
                return _fail("That task is not here any more (missing or deleted).")
            if view["done"]:
                return _fail("That task is done. Reopen it to work on it again.")
            if self._newer_module(view):
                return _fail("A newer version of the app wrote the work sessions of this task: update the app to use them here.")
            if self._run and self._run["task_id"] == tid:
                return {"ok": True, "already": True, "session_key": self._run["key"]}
            now = self._clock()
            stopped = None
            if self._run:
                res = self._stop_run(now, "timer", reason="")
                if not res["ok"]:
                    return res
                stopped = res.get("task_id")
            key = new_session_key(now, self._rand)
            record = {"start_ms": now, "src": "timer", "imp": view["imp"], "urg": view["urg"], "dev": self.device_id}
            err = self._write(tid, {f"sessions/{key}": record}, "Work session started")
            if err:
                return _fail(err)
            self._run = {"task_id": tid, "key": key, "start_ms": now, "n": 0, "prompt_ms": None, "last_beat": 0}
            self._beat(now, force=True)
            return {"ok": True, "session_key": key, "start_ms": now, "stopped_task_id": stopped}

    @_safe
    def stop(self, task_id: Optional[str] = None, src: str = "timer") -> dict:
        """Stops the running session (`task_id`, when given, must be the running task)."""
        with self._lock:
            if not self._run:
                return _fail("No work session is running.")
            if task_id is not None and str(task_id) != self._run["task_id"]:
                return _fail("That task is not the one being timed.")
            return self._stop_run(self._clock(), src if src in SRC_VALUES else "timer", reason="")

    @_safe
    def stop_all(self, src: str = "timer") -> dict:
        """For shutdown: stops the running session (if any). Nothing running is not an error."""
        with self._lock:
            if not self._run:
                return {"ok": True, "stopped": False}
            res = self._stop_run(self._clock(), src if src in SRC_VALUES else "timer", reason="")
            return dict(res, stopped=bool(res.get("ok")))

    def _stop_run(self, stop_ms: int, src: str, reason: str, force_clear: bool = False) -> dict:
        run = self._run
        stop_ms = max(int(stop_ms), run["start_ms"])
        auto = src == "auto"
        line = f"Work session stopped{' automatically' if auto else ''} ({length_text(stop_ms - run['start_ms'])})" + (f": {reason}" if reason else "")
        err = self._write(run["task_id"], {f"sessions/{run['key']}/stop_ms": stop_ms, f"sessions/{run['key']}/src": src}, line)
        if err and not force_clear:
            return _fail(err)
        tid = run["task_id"]
        self._run = None
        self._clear_beat()
        if err:
            return {"ok": False, "error": err, "task_id": tid, "stop_ms": stop_ms}
        return {"ok": True, "task_id": tid, "session_key": run["key"], "stop_ms": stop_ms, "length_ms": stop_ms - run["start_ms"]}

    # -- tick and check-ins ------------------------------------------------------------------------------------
    @_safe
    def tick(self) -> dict:
        """Call about every 30 seconds (and from the UI poll). Writes the heartbeat, stops a session whose task was finished or
        deleted elsewhere, raises the check-in when it is due and applies the 2-minute no-answer stop."""
        with self._lock:
            if not self._run:
                return {"ok": True, "running": False}
            now = self._clock()
            run = self._run
            view = self.store.get_task(run["task_id"])
            if view is None or view["done"]:
                why = "the task was deleted on another device" if view is None else "the task was marked done elsewhere"
                res = self._stop_run(now, "auto", reason=why, force_clear=True)
                return dict(res, running=False, auto_stopped=True)
            if run["prompt_ms"] is not None:
                if now >= run["prompt_ms"] + CHECKIN_ANSWER_MS:                   # no answer: stop at the moment the prompt appeared
                    res = self._stop_run(run["prompt_ms"], "auto", reason="no answer to the check-in")
                    return dict(res, running=False, auto_stopped=bool(res.get("ok")))
            elif now - run["start_ms"] >= checkin_offset_ms(run["n"]):
                run["prompt_ms"] = now
            self._beat(now)
            return {"ok": True, "running": True, "checkin_due": run["prompt_ms"] is not None}

    @_safe
    def answer_checkin(self, keep_going: bool) -> dict:
        """"Keep going" schedules the next check-in; "Stop now" stops the session (src `timer`: the owner pressed it)."""
        with self._lock:
            if not self._run or self._run["prompt_ms"] is None:
                return _fail("There is no check-in waiting.")
            if keep_going:
                self._run["n"] += 1
                self._run["prompt_ms"] = None
                return {"ok": True, "stopped": False}
            res = self._stop_run(self._clock(), "timer", reason="")
            return dict(res, stopped=bool(res.get("ok")))

    # -- crash recovery -------------------------------------------------------------------------------------------
    @_safe
    def recover_orphans(self) -> dict:
        """At app start: a session still open on THIS device (no `stop_ms`, `dev` = this device, not the one running now) is closed at the
        last heartbeat (`src` `auto`; with no usable heartbeat, at its own start so no time is invented). Sessions open on another device
        are left alone."""
        with self._lock:
            beat = self._read_beat()
            now = self._clock()
            fixed = []
            for view in self.store.every_task():
                for s in _read_sessions(view).values():
                    if s["stop_ms"] is not None or s["dev"] != self.device_id:
                        continue
                    if self._run and self._run["key"] == s["key"]:
                        continue
                    if self._newer_module(view):
                        continue
                    last = s["start_ms"]
                    if beat and beat.get("key") == s["key"] and beat.get("task_id") == view["id"] and _is_ms(beat.get("beat_ms")):
                        last = min(max(int(beat["beat_ms"]), s["start_ms"]), now)
                    err = self._write(view["id"], {f"sessions/{s['key']}/stop_ms": last, f"sessions/{s['key']}/src": "auto"},
                                      f"Work session closed after the app stopped unexpectedly ({length_text(last - s['start_ms'])})")
                    if not err:
                        fixed.append({"task_id": view["id"], "session_key": s["key"], "stop_ms": last})
            if fixed:
                self._clear_beat()
            return {"ok": True, "closed": fixed}

    # -- manual sessions --------------------------------------------------------------------------------------------
    @_safe
    def add_session(self, task_id: str, start_ms: int, stop_ms: int) -> dict:
        """Adds a finished session by hand (also on a done task). One history line."""
        with self._lock:
            view, err = self._editable(task_id)
            if err:
                return _fail(err)
            err = self._check_range(start_ms, stop_ms, exclude=None)
            if err:
                return _fail(err)
            start_ms, stop_ms = int(start_ms), int(stop_ms)
            key = new_session_key(start_ms, self._rand)
            record = {"start_ms": start_ms, "stop_ms": stop_ms, "src": "manual", "imp": view["imp"], "urg": view["urg"], "dev": self.device_id}
            err = self._write(view["id"], {f"sessions/{key}": record},
                              f"Work session added by hand ({_clock_text(start_ms)} to {_clock_text(stop_ms)})")
            return _fail(err) if err else {"ok": True, "session_key": key}

    @_safe
    def edit_session(self, task_id: str, key: str, start_ms: int, stop_ms: int) -> dict:
        """Changes the times of a finished session (src becomes `edited`). A running session cannot be edited: stop it first."""
        with self._lock:
            view, err = self._editable(task_id)
            if err:
                return _fail(err)
            cur = _read_sessions(view).get(str(key))
            if cur is None:
                return _fail("That work session was not found.")
            if cur["stop_ms"] is None:
                return _fail("That session is still running. Stop it first.")
            err = self._check_range(start_ms, stop_ms, exclude=(view["id"], cur["key"]))
            if err:
                return _fail(err)
            start_ms, stop_ms = int(start_ms), int(stop_ms)
            err = self._write(view["id"], {f"sessions/{cur['key']}/start_ms": start_ms, f"sessions/{cur['key']}/stop_ms": stop_ms,
                                           f"sessions/{cur['key']}/src": "edited"},
                              f"Work session edited ({_clock_text(start_ms)} to {_clock_text(stop_ms)})")
            return _fail(err) if err else {"ok": True, "session_key": cur["key"]}

    @_safe
    def delete_session(self, task_id: str, key: str) -> dict:
        """Removes a finished session. A running session cannot be deleted: stop it first."""
        with self._lock:
            view, err = self._editable(task_id)
            if err:
                return _fail(err)
            cur = _read_sessions(view).get(str(key))
            if cur is None:
                return _fail("That work session was not found.")
            if cur["stop_ms"] is None:
                return _fail("That session is still running. Stop it first.")
            err = self._write(view["id"], {f"sessions/{cur['key']}": None},
                              f"Work session deleted ({_clock_text(cur['start_ms'])} to {_clock_text(cur['stop_ms'])})")
            return _fail(err) if err else {"ok": True}

    # -- internals ------------------------------------------------------------------------------------------------------
    @staticmethod
    def _newer_module(view: dict) -> bool:
        v = task_ext.stored_version({"ext": view.get("ext")}, MODULE)
        return v is not None and v > VERSION

    def _editable(self, task_id: str):
        view = self.store.get_task(str(task_id))
        if view is None:
            return None, "That task is not here any more (missing or deleted)."
        if self._newer_module(view):
            return None, "A newer version of the app wrote the work sessions of this task: update the app to change them."
        return view, ""

    def _check_range(self, start_ms: Any, stop_ms: Any, exclude: Optional[tuple]) -> str:
        if not (_is_ms(start_ms) and _is_ms(stop_ms)):
            return "The start and stop times must be valid times."
        start_ms, stop_ms = int(start_ms), int(stop_ms)
        if start_ms >= stop_ms:
            return "The start must be before the stop."
        if stop_ms > self._clock():
            return "A work session cannot end in the future."
        if stop_ms - start_ms > MAX_SESSION_MS:
            return "A work session cannot be longer than 24 hours."
        for view in self.store.every_task():
            for s in _read_sessions(view).values():
                if exclude and (view["id"], s["key"]) == exclude:
                    continue
                end = s["stop_ms"] if s["stop_ms"] is not None else float("inf")      # a running session has no end yet
                if start_ms < end and s["start_ms"] < stop_ms:
                    return "That time overlaps another work session (" + (view["title"][:40] or "a task") + ")."
        return ""

    def _write(self, task_id: str, fields: dict, line: str) -> str:
        """One `set_ext` on the `work` module; returns "" or the refusal text."""
        try:
            self.store.set_ext(task_id, MODULE, VERSION, fields, line=line)
            return ""
        except Exception as e:  # noqa: BLE001 - TaskStoreError text is meant for the owner; anything else is generic
            text = str(e) if e.__class__.__name__ == "TaskStoreError" else "The work session could not be saved."
            return settings_store.redact_text(text) or "The work session could not be saved."

    # -- heartbeat file (local only) ----------------------------------------------------------------------------------------
    def _beat(self, now: int, force: bool = False) -> None:
        run = self._run
        if not run or (not force and now - run["last_beat"] < BEAT_MS):
            return
        run["last_beat"] = now
        payload = json.dumps({"task_id": run["task_id"], "key": run["key"], "beat_ms": now, "device_id": self.device_id})
        try:
            self._beat_path.parent.mkdir(parents=True, exist_ok=True)
            fd, tmp = tempfile.mkstemp(dir=str(self._beat_path.parent), prefix=".beat-", suffix=".tmp")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    f.write(payload)
                os.replace(tmp, self._beat_path)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)
        except OSError as e:
            log.warning("Could not write the work heartbeat (%s)", type(e).__name__)

    def _read_beat(self) -> Optional[dict]:
        try:
            data = json.loads(self._beat_path.read_text(encoding="utf-8"))
            return data if isinstance(data, dict) and data.get("device_id", self.device_id) == self.device_id else None
        except (OSError, ValueError):
            return None

    def _clear_beat(self) -> None:
        try:
            self._beat_path.unlink()
        except OSError:
            pass
