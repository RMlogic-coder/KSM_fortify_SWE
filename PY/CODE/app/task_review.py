"""
task_review.py
--------------
Phase 7 (T006): efficiency of a finished task, stored two ways side by side (never merged) in `ext/review` v1:
  `math`  the calculated result, formula `f1`, frozen at completion (so a later formula never rewrites an old result);
  `self`  the owner's own 1 to 5 rating with an optional note.
Design: `ACTIVE_DOCS/reference/PHASE7_DESIGN.md` sections 2, 4, 5. Contract: `firebase/DATA_LAYOUT.md` "Extension slots", CHG-001.

Part 1 (`compute_math`, `review_paths`, `format_duration_ms`) is pure: no I/O, no clock. All arithmetic is whole-number
half-up rounding, floor(x + 0.5), done with integers (never Python's round(), which rounds halves to even) so that every
platform gets the same number.
Part 2 (`complete`, `rate`, `refresh_math`) is the glue between TaskStore and WorkSessions; it adds no Firebase path of its own.

A change of formula later means a NEW id (f2) and a new CHG, never an edit of f1.
"""

from __future__ import annotations

import time
from typing import Any, Optional

from . import task_ext
from .cloud_sync import redact_values

FORMULA = "f1"
MODULE = "review"
VERSION = 1
MIN_ACTIVE_MS = 60_000           # under one minute of work no efficiency is calculated
NOTE_MAX = 500
SHOW_CAP_PCT = 999               # screens show at most this; the stored number is never capped
RATING_LABELS = {1: "Lowest", 2: "Below average", 3: "Average", 4: "Good", 5: "My best"}
_MIN, _HOUR, _DAY = 60_000, 3_600_000, 86_400_000


class ReviewError(ValueError):
    """Bad input to the math or the glue; the text is safe to show to the owner."""


# ----------------------------------------------------------------------------
# Part 1: pure
# ----------------------------------------------------------------------------

def _ms(v: Any, what: str, optional: bool = False) -> Optional[int]:
    if v is None and optional:
        return None
    if isinstance(v, bool) or not isinstance(v, (int, float)) or v != v or v in (float("inf"), float("-inf")):
        raise ReviewError(f"{what} must be a number of milliseconds.")
    return int(v)


def half_up_ratio(num: int, den: int) -> int:
    """floor(100 * num / den + 0.5) in whole numbers: `(200 * num + den) // (2 * den)`. `den` must be positive. Negative
    results round half up too (-12.5 -> -12)."""
    return (200 * num + den) // (2 * den)


def compute_math(created_ms, due_ms, done_ms, active_ms, estimate_min, imp, urg, at_ms) -> dict:
    """Formula f1. Returns the `review/math` dict (optional keys are left out, never null):
    f, at_ms, imp, urg (cell at completion), created_ms, due_ms?, done_ms, active_ms, calendar_ms, estimate_min?, eff_pct?, margin_pct?, on_time?.
    - `calendar_ms` = done - created (0 if the clock ran backwards).
    - `eff_pct` only with an estimate and `active_ms` of at least 60 000: floor(100 * estimate_ms / active_ms + 0.5); 100 = on plan,
      above 100 = faster than planned. Stored uncapped; screens show at most 999.
    - `margin_pct` only with a deadline LATER than `created_ms`: floor(100 * (due - done) / (due - created) + 0.5); negative = late.
    - `on_time` whenever a deadline exists: done_ms <= due_ms.
    `created_ms` may be None for a task without a creation time: then created_ms, calendar_ms and margin_pct are left out."""
    created = _ms(created_ms, "created_ms", optional=True)
    due = _ms(due_ms, "due_ms", optional=True)
    done = _ms(done_ms, "done_ms")
    active = _ms(active_ms, "active_ms")
    at = _ms(at_ms, "at_ms")
    if active < 0:
        raise ReviewError("active_ms cannot be negative.")
    est = None
    if estimate_min is not None:
        if isinstance(estimate_min, bool) or not isinstance(estimate_min, int) or estimate_min < 1:
            raise ReviewError("The estimate must be a whole number of minutes, 1 or more.")
        est = estimate_min
    for name, val in (("imp", imp), ("urg", urg)):
        if isinstance(val, bool) or not isinstance(val, int) or not 1 <= val <= 3:
            raise ReviewError(f"{name} must be 1, 2 or 3.")
    out: dict = {"f": FORMULA, "at_ms": at, "imp": imp, "urg": urg}
    if created is not None:
        out["created_ms"] = created
    if due is not None:
        out["due_ms"] = due
    out["done_ms"] = done
    out["active_ms"] = active
    if created is not None:
        out["calendar_ms"] = max(0, done - created)
    if est is not None:
        out["estimate_min"] = est
        if active >= MIN_ACTIVE_MS:
            out["eff_pct"] = half_up_ratio(est * _MIN, active)
    if due is not None:
        if created is not None and due > created:
            out["margin_pct"] = half_up_ratio(due - done, due - created)
        out["on_time"] = done <= due
    return out


def review_paths(math: Optional[dict], rating: Any = None, note: str = "", rated_at_ms: Optional[int] = None) -> dict:
    """The ready-made `ext/review/...` paths of ONE update (for `TaskStore.set_done(extra_fields=...)`): `math` and, when `rating`
    is given, `self`. Rating is a whole number 1 to 5 or None; note up to 500 characters (secrets are masked). Raises ReviewError."""
    fields: dict = {}
    if math is not None:
        fields["math"] = dict(math)
    if rating is not None:
        fields["self"] = _self_value(rating, note, rated_at_ms if rated_at_ms is not None else (math or {}).get("at_ms"))
    if not fields:
        raise ReviewError("Nothing to write.")
    try:
        return task_ext.ext_paths(MODULE, VERSION, fields, text_filter=redact_values)
    except task_ext.ExtError as e:
        raise ReviewError(str(e)) from e


def _self_value(rating: Any, note: Any, at_ms: Any) -> dict:
    if isinstance(rating, bool) or not isinstance(rating, int) or rating not in RATING_LABELS:
        raise ReviewError("The rating must be a whole number from 1 to 5.")
    text = "" if note is None else str(note).strip()
    if len(text) > NOTE_MAX:
        raise ReviewError(f"The note is longer than {NOTE_MAX} characters.")
    out: dict = {"rating": rating, "at_ms": _ms(at_ms, "at_ms")}
    if text:
        out["note"] = text
    return out


def format_duration_ms(ms: Any) -> str:
    """'2d 4h 10m', '3h 0m', '45m', '0m' (the largest non-zero unit, then every smaller unit; under a minute is '0m')."""
    try:
        total = max(0, int(ms))
    except (TypeError, ValueError):
        total = 0
    d, rest = divmod(total, _DAY)
    h, rest = divmod(rest, _HOUR)
    m = rest // _MIN
    if d:
        return f"{d}d {h}h {m}m"
    if h:
        return f"{h}h {m}m"
    return f"{m}m"


def efficiency_text(math: Optional[dict]) -> str:
    """Short text for history lines and screens, e.g. 'efficiency 120%, 40% of the time left' or 'no efficiency (no estimate)'."""
    if not isinstance(math, dict):
        return "no result"
    parts = []
    eff = math.get("eff_pct")
    if isinstance(eff, int):
        parts.append(f"efficiency {min(eff, SHOW_CAP_PCT)}%")
    elif math.get("estimate_min") is None:
        parts.append("no efficiency (no estimate)")
    else:
        parts.append("no efficiency (under a minute of work)")
    margin = math.get("margin_pct")
    if isinstance(margin, int):
        parts.append(f"margin {margin}%")
    return ", ".join(parts)


# ----------------------------------------------------------------------------
# Part 2: glue (TaskStore + WorkSessions)
# ----------------------------------------------------------------------------

def _error(store):
    from .data_store import TaskStoreError
    return TaskStoreError


def _now(work_or_none: Any, now_ms: Optional[int]) -> int:
    if now_ms is not None:
        return _ms(now_ms, "now_ms")
    clock = getattr(work_or_none, "_clock", None)
    return int(clock()) if callable(clock) else int(time.time() * 1000)


def _estimate(view: dict) -> Optional[int]:
    plan = task_ext.module_of({"ext": view.get("ext") or {}}, "plan", 1) or {}
    est = plan.get("estimate_min")
    return est if isinstance(est, int) and not isinstance(est, bool) and est >= 1 else None


def _stored_math(view: dict) -> Optional[dict]:
    mod = task_ext.module_of({"ext": view.get("ext") or {}}, MODULE, VERSION) or {}
    m = mod.get("math")
    return m if isinstance(m, dict) else None


def _refuse_newer_review(view: dict) -> None:
    stored = task_ext.stored_version({"ext": view.get("ext") or {}}, MODULE)
    if stored is not None and stored > VERSION:
        raise _error(None)("A newer version of the app wrote the review of this task: update the app to change it.")


def complete(store, work, task_id, rating: Any = None, note: str = "", now_ms: Optional[int] = None) -> dict:
    """Done with its review: stops this task's running session first, computes `review/math` (f1), then ONE update writes `done`,
    `done_at` (equal to `math.done_ms`), `ext/review/math`, `ext/review/self` (only when `rating` is given), `updated_at` and one history
    line. A review left by an earlier completion is replaced and the history line names the old result. Raises TaskStoreError for a
    missing, deleted or already-done task or a newer review module, ReviewError for a bad rating or note (nothing is stopped or written).
    Returns the new view of the task."""
    Err = _error(store)
    if rating is not None or note:
        _self_value(rating if rating is not None else 1, note, 0)     # validates the note even without a rating; rating None is allowed
    view = store.get_task(task_id)
    if view is None:
        raise Err("That task is not here any more (missing or deleted).")
    if view["done"]:
        raise Err("That task is already done.")
    _refuse_newer_review(view)
    run = work.running()
    if run and run.get("task_id") == view["id"]:
        res = work.stop(view["id"])
        if not res.get("ok"):
            raise Err(res.get("error") or "The running work session could not be stopped.")
        view = store.get_task(task_id) or view
    now = _now(work, now_ms)
    math = compute_math(view.get("created_ms"), view.get("expected_ms"), now, work.total_ms(view["id"], until_ms=now),
                        _estimate(view), view["imp"], view["urg"], now)
    old = _stored_math(view)
    line = "Marked done."
    if old is not None:
        line += f" Earlier result replaced: {efficiency_text(old)}."
    return store.set_done(view["id"], extra_fields=review_paths(math, rating, note, now), at_ms=now, line=line)


def rate(store, task_id, rating: Any, note: str = "", now_ms: Optional[int] = None) -> dict:
    """Writes only `ext/review/self` (plus `updated_at` and the history line 'Rated 4 of 5 by owner'); `rating=None` removes it
    ('Rating removed by owner'). Works on a done task only. Raises TaskStoreError / ReviewError. Returns the new view."""
    Err = _error(store)
    view = store.get_task(task_id)
    if view is None:
        raise Err("That task is not here any more (missing or deleted).")
    if not view["done"]:
        raise Err("Only a finished task can be rated.")
    _refuse_newer_review(view)
    if rating is None:
        return store.set_ext(view["id"], MODULE, VERSION, {"self": None}, line="Rating removed by owner.")
    value = _self_value(rating, note, _now(getattr(store, "_ops", None), now_ms))      # the same clock the store writes with
    return store.set_ext(view["id"], MODULE, VERSION, {"self": value}, line=f"Rated {rating} of 5 by owner")


def refresh_math(store, work, task_id, now_ms: Optional[int] = None) -> dict:
    """Recalculates `review/math` of a DONE task after its work sessions were added, edited or deleted by hand (D022). The completion
    time, the deadline and the cell stay as stored; only `active_ms`, `eff_pct` and `at_ms` can change. Writes nothing when the result
    is unchanged. History line names the old and new result. Returns the new view."""
    Err = _error(store)
    view = store.get_task(task_id)
    if view is None:
        raise Err("That task is not here any more (missing or deleted).")
    if not view["done"] or view.get("done_ms") is None:
        raise Err("Only a finished task has a result to recalculate.")
    _refuse_newer_review(view)
    old = _stored_math(view) if task_ext.review_is_current({"ext": view.get("ext") or {}, "done_at": view.get("done_ms")}) else None
    imp = old["imp"] if old and isinstance(old.get("imp"), int) else view["imp"]
    urg = old["urg"] if old and isinstance(old.get("urg"), int) else view["urg"]
    now = _now(work, now_ms)
    new = compute_math(view.get("created_ms"), view.get("expected_ms"), view["done_ms"], work.total_ms(view["id"], until_ms=view["done_ms"]),
                       _estimate(view), imp, urg, now)
    if old is not None and {k: v for k, v in old.items() if k != "at_ms"} == {k: v for k, v in new.items() if k != "at_ms"}:
        return view
    line = (f"Result recalculated after a work session change: {efficiency_text(old)} -> {efficiency_text(new)}" if old is not None
            else f"Result calculated after a work session change: {efficiency_text(new)}")
    return store.set_ext(view["id"], MODULE, VERSION, {"math": new}, line=line)
