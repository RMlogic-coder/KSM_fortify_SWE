"""
legacy_migration.py
-------------------
Phase 7 T012: brings OLD deleted tasks into the DONE tab, chosen by hand (plan: `ACTIVE_DOCS/reference/LEGACY_MIGRATION.md`).
Run it through `migrate_legacy.py` (CODE folder). Nothing here is automatic and nothing here deletes anything.

    python migrate_legacy.py inventory [--from-export FILE]     reads only; writes legacy_plan.json (recommendations)
    python migrate_legacy.py dry-run --plan legacy_plan.json    checks every rule, prints the exact writes, changes nothing (default)
    python migrate_legacy.py apply --plan P --batch lm-...      backup, typed confirmation, one write per task, then verify
    python migrate_legacy.py verify --plan P --batch lm-...     reads every written node back and reports differences
    python migrate_legacy.py undo --batch lm-...                removes the copies / restores in-place tasks of that batch

Two modes, chosen by the task's state:
  copy    the task is deleted: a NEW node `ksm/tasks/m-<old id>` is created if absent (a second run reports ALREADY);
          the old deleted node is never touched.
  inplace the task is still active: ONE update on the same node (done, done_at, updated_at, one history line, ext/legacy,
          optional ext/review/self).
Never written: `review/math` (no sessions, no honest number), work sessions, estimate.

Safety: dry run is the default; apply needs the typed phrase `MIGRATE <n> TASKS`; `ksm/meta/schema` must be 2; the tool always uses
the REAL clock (the desktop Time Warp lives in the app's memory and is never read or applied here); text dates without a zone are
read in the PC's time zone; tests use MemoryTreeCloud, never the real Firebase; no secret is read or written.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
from dataclasses import dataclass, field
from datetime import datetime, timezone, tzinfo
from pathlib import Path
from typing import Any, Callable, Optional

from app import task_ext
from app.cloud_sync import META_PATH, SERVER_TIME, TASK_ROOT, CloudError, MemoryTreeCloud, TransactionAbort
from app.cloud_tasks import LINE_MAX, TITLE_MAX, history_key, utc_text

PLAN_VERSION = 1
SCHEMA = 2
COPY_PREFIX = "m-"
ACTIONS = ("migrate", "skip", "drop", "leave", "decide")
DONE_SRC = ("owner", "deleted_at", "due", "guess")
NOTE_MAX = 500
LEGACY_V = 1
REVIEW_V = 1
MIGRATION_WINDOW_MS = 15 * 60 * 1000          # deletions stamped within this time after `meta/migrated_at` carry the migration time, not the real one
DEADLINE_SLACK_MS = 30 * 24 * 3600 * 1000     # a done date more than 30 days before the deadline is only a warning
TITLE_HINT_MAX = 32
ID_RE = re.compile(r"^[A-Za-z0-9_\-]{1,40}$")
BATCH_RE = re.compile(r"^lm-[a-z0-9][a-z0-9\-]{0,30}$")
TEST_TITLE_RE = re.compile(r"\btest\b|^varade?$", re.IGNORECASE)
PLACEHOLDER_TITLE = "(deleted task)"
_UTC_RE = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$")
_LOCAL_RE = re.compile(r"^(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2})(?::(\d{2}))?$")
_SRC_LABEL = {"owner": "the owner's memory", "deleted_at": "the deletion time", "due": "the deadline", "guess": "an estimate"}

HOW_TO_EDIT = ("Change action (migrate | skip | drop | leave | decide), done_at (UTC text, or write local text as YYYY-MM-DD HH:MM and the tool "
               "converts it with this PC's time zone), done_src (owner | deleted_at | due | guess), rating (1 to 5 or null), note (up to 500 "
               "characters), copy_history (true|false), cell ('last_known' or [imp, urg]; copy mode only). 'decide' blocks the apply step "
               "until you change it.")


class LegacyError(RuntimeError):
    """A problem the owner must hear about in plain words (bad plan file, wrong schema, unreadable export)."""


# ----------------------------------------------------------------------------
# Times
# ----------------------------------------------------------------------------

def local_tz() -> tzinfo:
    """This computer's time zone (what a typed `YYYY-MM-DD HH:MM` means)."""
    return datetime.now().astimezone().tzinfo or timezone.utc


def parse_when(text: Any, tz: Optional[tzinfo] = None) -> Optional[int]:
    """UTC milliseconds of a plan date, or None. `YYYY-MM-DDTHH:MM:SSZ` is UTC; `YYYY-MM-DD HH:MM[:SS]` (or with `T`) is read in `tz`."""
    if not isinstance(text, str):
        return None
    s = text.strip()
    try:
        if _UTC_RE.match(s):
            dt = datetime.strptime(s, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
        else:
            m = _LOCAL_RE.match(s)
            if not m:
                return None
            dt = datetime.strptime(f"{m.group(1)} {m.group(2)}:{m.group(3) or '00'}", "%Y-%m-%d %H:%M:%S").replace(tzinfo=tz or local_tz())
        return int(dt.timestamp()) * 1000
    except (ValueError, OverflowError, OSError):
        return None


def ms_text(ms: int) -> str:
    return datetime.fromtimestamp(ms / 1000, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _now(now: Optional[datetime]) -> datetime:
    return (now or datetime.now(timezone.utc)).astimezone(timezone.utc)


def _now_ms(now: datetime) -> int:
    return int(now.timestamp()) * 1000


def _created_ms(rec: dict) -> Optional[int]:
    text = utc_text(rec.get("created_at")) if rec.get("created_at") is not None else None
    return parse_when(text) if text else None


# ----------------------------------------------------------------------------
# Reading
# ----------------------------------------------------------------------------

def read_tasks(cloud) -> dict:
    raw = cloud.get(TASK_ROOT)
    if isinstance(raw, list):
        raw = {str(i): v for i, v in enumerate(raw) if v is not None}
    return {str(k): v for k, v in raw.items() if isinstance(v, dict)} if isinstance(raw, dict) else {}


def check_schema(cloud, allow_missing: bool = False) -> Optional[str]:
    """None when `ksm/meta/schema` is 2, else the refusal text. `allow_missing` is for a read-only export that has no meta part."""
    value = cloud.get(f"{META_PATH}/schema")
    if value is None and allow_missing:
        return None
    if isinstance(value, bool) or value != SCHEMA:
        return f"Firebase layout is {value!r}, this tool needs {SCHEMA}. Nothing was done."
    return None


def load_export(path: Path) -> MemoryTreeCloud:
    """A read-only in-memory copy of a Firebase console export (whole database, the `ksm` part, or just the tasks)."""
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise LegacyError(f"The export file could not be read: {type(e).__name__}.") from e
    if not isinstance(data, dict):
        raise LegacyError("The export file is not a JSON object.")
    tree = data if "ksm" in data else ({"ksm": data} if "tasks" in data else {"ksm": {"tasks": data}})
    cloud = MemoryTreeCloud()
    cloud.tree = json.loads(json.dumps(tree))
    return cloud


# ----------------------------------------------------------------------------
# Inventory: the plan file with recommendations
# ----------------------------------------------------------------------------

def _hint(title: Any) -> str:
    t = str(title or "").strip()
    return t if len(t) <= TITLE_HINT_MAX else t[:TITLE_HINT_MAX].rstrip() + "…"


def _cell(rec: dict) -> list:
    return [rec.get("imp"), rec.get("urg")]


def classify(tid: str, rec: dict, now_ms: int, migrated_ms: Optional[int], tz: tzinfo) -> dict:
    """The recommendation for one stored task: group, action, done_at text, done_src and a reason."""
    out = {"group": "", "action": "leave", "done_at": None, "done_src": None, "why": ""}
    title = str(rec.get("title") or "")
    created = _created_ms(rec)
    expected = parse_when(utc_text(rec.get("expected_at"))) if rec.get("expected_at") is not None else None
    if rec.get("deleted") is True:
        if title.strip() == PLACEHOLDER_TITLE:
            out.update(group="placeholder", action="drop", why="Empty stub: the title was lost before the 6B-3 migration. Nothing to bring over.")
        elif TEST_TITLE_RE.search(title):
            out.update(group="test", action="skip", why="Looks like a test task (by its title). Left as it is.")
        else:
            out["group"] = "real-deleted"
            upd = rec.get("updated_at")
            chosen, src = None, None
            if isinstance(upd, (int, float)) and not isinstance(upd, bool) and migrated_ms is not None and upd > migrated_ms + MIGRATION_WINDOW_MS:
                chosen, src = int(upd), "deleted_at"
                out["why"] = "Deleted after the 2026-11-02 migration: updated_at is the real deletion time (about the completion)."
            elif expected is not None:
                chosen, src = expected, "due"
                out["why"] = "Deleted before the migration: the real date is lost (updated_at is the migration time). Default = the deadline; replace with the date you remember."
            if chosen is None or (created is not None and chosen < created):
                out.update(action="decide", why="No usable completion date (no deadline, or it is before the creation). Type the date you remember.")
            else:
                out.update(action="migrate", done_at=ms_text(chosen), done_src=src)
    elif rec.get("done") is True:
        out.update(group="done", action="leave", why="Already marked done.")
    else:
        overdue = expected is not None and expected < now_ms and (migrated_ms is None or (created is not None and created < migrated_ms))
        if overdue:
            out.update(group="old-active", action="decide", why="Still active but overdue since before the migration. If you did it: migrate in place with the date you remember; if not: leave it.")
        else:
            out.update(group="recent-active", action="leave", why="Active and in use.")
    return out


def inventory(cloud, now: Optional[datetime] = None, tz: Optional[tzinfo] = None, source: str = "Firebase", allow_missing_schema: bool = False) -> dict:
    """Reads only. Returns the plan dict (shape of `reference/legacy_plan_draft.json`)."""
    bad = check_schema(cloud, allow_missing=allow_missing_schema)
    if bad:
        raise LegacyError(bad)
    moment = _now(now)
    now_ms, tz = _now_ms(moment), tz or local_tz()
    migrated_ms = parse_when(cloud.get(f"{META_PATH}/migrated_at"))
    rows = []
    tasks = read_tasks(cloud)
    for tid in sorted(tasks, key=lambda t: (len(t), t)):
        rec = tasks[tid]
        c = classify(tid, rec, now_ms, migrated_ms, tz)
        rows.append({
            "id": tid, "title_hint": _hint(rec.get("title")), "state": "deleted" if rec.get("deleted") is True else "active",
            "created": rec.get("created_at"), "deadline": rec.get("expected_at"), "last_cell": _cell(rec), "group": c["group"],
            "action": c["action"], "done_at": c["done_at"], "done_src": c["done_src"], "why": c["why"], "rating": None, "note": "",
            "copy_history": True, "cell": "last_known",
        })
    return {"plan_version": PLAN_VERSION, "made": moment.strftime("%Y-%m-%d"), "source": f"{source}, {len(rows)} tasks",
            "how_to_edit": HOW_TO_EDIT, "tasks": rows}


def format_inventory(plan: dict) -> list:
    lines = [f"{'id':>6} | {'state':<7} | {'group':<13} | {'action':<8} | {'cell':<5} | {'created':<20} | {'done_at (src)':<34} | title"]
    for r in plan["tasks"]:
        cell = "/".join(str(x) for x in (r.get("last_cell") or ["?", "?"]))
        done = f"{r.get('done_at') or '-'} ({r.get('done_src') or '-'})"
        lines.append(f"{r['id']:>6} | {r['state']:<7} | {r['group']:<13} | {r['action']:<8} | {cell:<5} | {str(r.get('created') or '-'):<20} | {done:<34} | {r['title_hint']}")
    return lines


def load_plan(path: Path) -> dict:
    try:
        plan = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise LegacyError(f"The plan file could not be read ({type(e).__name__}). Check the file is valid JSON.") from e
    return plan


# ----------------------------------------------------------------------------
# Checking the plan and building the writes
# ----------------------------------------------------------------------------

@dataclass
class RowResult:
    id: str
    action: Any = None
    status: str = "ignored"          # write | already | ignored | error
    mode: Optional[str] = None       # copy | inplace
    path: str = ""
    errors: list = field(default_factory=list)
    warnings: list = field(default_factory=list)
    write: Any = None                # copy: the whole node; inplace: the multi-path mapping
    hist_key: str = ""
    done_ms: Optional[int] = None


def _is_int(v: Any) -> bool:
    return isinstance(v, int) and not isinstance(v, bool)


def _legacy_of(rec: Any) -> dict:
    mod = task_ext.ext_of(rec).get("legacy")
    return mod if isinstance(mod, dict) else {}


def _history_entries(rec: dict) -> dict:
    h = rec.get("history")
    if not isinstance(h, dict):
        return {}
    return {str(k): {"at_ms": v["at_ms"], "line": v["line"]} for k, v in h.items()
            if isinstance(v, dict) and isinstance(v.get("at_ms"), (int, float)) and not isinstance(v.get("at_ms"), bool) and isinstance(v.get("line"), str)}


def _legacy_fields(tid: str, batch: str, mode: str, src: str, cell_src: str, now_ms: int, note: str, with_self: bool) -> dict:
    f = {"from_id": tid, "batch": batch, "mode": mode, "done_src": src, "cell_src": cell_src, "migrated_ms": now_ms}
    if note and not with_self:
        f["note"] = note            # the note lives in `review/self` when there is a rating, else here
    return f


def _check_row(row: Any, tasks: dict, batch: str, now_ms: int, tz: tzinfo) -> RowResult:
    tid = str(row.get("id")) if isinstance(row, dict) else "?"
    res = RowResult(id=tid, action=row.get("action") if isinstance(row, dict) else None)
    if not isinstance(row, dict) or not isinstance(row.get("id"), str):
        res.status, res.errors = "error", ["row has no text `id`"]
        return res
    action = row.get("action")
    if action not in ACTIONS:
        res.status, res.errors = "error", [f"unknown action {action!r} (use migrate, skip, drop, leave or decide)"]
        return res
    if action == "decide":
        res.status, res.errors = "error", ["still `decide`: change the action to migrate, skip or leave"]
        return res
    if action != "migrate":
        res.status = "ignored"
        return res
    err = res.errors
    rec = tasks.get(tid)
    if rec is None:
        res.status, res.errors = "error", ["the task is not in Firebase"]
        return res
    deleted = rec.get("deleted") is True
    actual = "deleted" if deleted else "active"
    if row.get("state") != actual:
        err.append(f"stale plan: the plan says state {row.get('state')!r}, Firebase has {actual!r}")
    if row.get("created") != rec.get("created_at"):
        err.append("stale plan: `created` differs from Firebase")
    res.mode = "copy" if deleted else "inplace"
    target = f"{COPY_PREFIX}{tid}" if deleted else tid
    res.path = f"{TASK_ROOT}/{target}"
    if not ID_RE.match(target):
        err.append(f"the id {target!r} is not allowed")
    if err:
        res.status = "error"
        return res

    # already done by this batch, or taken by something else
    if deleted:
        other = tasks.get(target)
        if other is not None:
            lg = _legacy_of(other)
            if lg.get("batch") == batch and lg.get("from_id") == tid:
                res.status = "already"
                return res
            res.status, res.errors = "error", [f"the id {target} is already taken by another node"]
            return res
    elif rec.get("done") is True:
        lg = _legacy_of(rec)
        if lg.get("batch") == batch and lg.get("from_id") == tid:
            res.status = "already"
            return res
        res.status, res.errors = "error", ["the task is already done"]
        return res

    if task_ext.stored_version(rec, "review") is not None and task_ext.stored_version(rec, "review") > REVIEW_V:
        err.append("the task has a `review` module from a newer client (R9): not written")
    if not deleted and _legacy_of(rec):
        err.append("the task already carries `ext/legacy` of another batch")

    title = rec.get("title")
    if not isinstance(title, str) or not 1 <= len(title) <= TITLE_MAX:
        err.append("the stored title is not valid")
    created = _created_ms(rec)
    if created is None:
        err.append("the stored `created_at` cannot be read")
    done_ms = parse_when(row.get("done_at"), tz)
    if done_ms is None:
        err.append("done_at is missing or unreadable (use YYYY-MM-DDTHH:MM:SSZ, or local YYYY-MM-DD HH:MM)")
    else:
        if created is not None and done_ms < created:
            err.append("done_at is before created_at")
        if done_ms > now_ms:
            err.append("done_at is in the future")
        exp = parse_when(utc_text(rec.get("expected_at"))) if rec.get("expected_at") is not None else None
        if exp is not None and done_ms < exp - DEADLINE_SLACK_MS:
            res.warnings.append("done_at is more than 30 days before the deadline")
    src = row.get("done_src")
    if src not in DONE_SRC:
        err.append(f"done_src must be one of {', '.join(DONE_SRC)}")
    rating = row.get("rating")
    if rating is not None and not (_is_int(rating) and 1 <= rating <= 5):
        err.append("rating must be a whole number 1 to 5 or null")
    note = row.get("note")
    if note is None:
        note = ""
    if not isinstance(note, str) or len(note) > NOTE_MAX:
        err.append(f"note must be text of at most {NOTE_MAX} characters")
        note = ""
    copy_history = row.get("copy_history", True)
    if not isinstance(copy_history, bool):
        err.append("copy_history must be true or false")
    cell = row.get("cell", "last_known")
    imp, urg, cell_src = rec.get("imp"), rec.get("urg"), "last_known"
    if isinstance(cell, list):
        if deleted and len(cell) == 2 and all(_is_int(x) and 1 <= x <= 3 for x in cell):
            imp, urg, cell_src = cell[0], cell[1], "owner"
        elif not deleted:
            err.append("an own cell cannot be set in place (importance and urgency never go down); use the copy mode or 'last_known'")
        else:
            err.append("cell must be 'last_known' or [imp, urg] with two numbers 1 to 3")
    elif cell != "last_known":
        err.append("cell must be 'last_known' or [imp, urg]")
    if cell_src == "last_known" and not (_is_int(imp) and _is_int(urg) and 1 <= imp <= 3 and 1 <= urg <= 3):
        err.append("the stored importance or urgency is not 1 to 3")
    if err:
        res.status = "error"
        return res

    with_self = rating is not None
    res.done_ms = done_ms
    res.hist_key = history_key(now_ms)
    label = _SRC_LABEL[src]
    date = ms_text(now_ms)[:10]
    line = (f"Migrated from deleted task {tid} on {date} (batch {batch}); completed date from {label}." if deleted
            else f"Migrated in place on {date} (batch {batch}); completed date from {label}.")[:LINE_MAX]
    legacy = _legacy_fields(tid, batch, res.mode, src, cell_src, now_ms, note, with_self)
    self_fields = {"rating": rating, "at_ms": now_ms}
    if note:
        self_fields["note"] = note
    try:
        if deleted:
            hist = _history_entries(rec) if copy_history else {}
            while res.hist_key in hist:
                res.hist_key = history_key(now_ms)
            hist[res.hist_key] = {"at_ms": now_ms, "line": line}
            node: dict = {"title": title, "imp": imp, "urg": urg, "created_at": rec["created_at"], "done": True, "done_at": done_ms,
                          "updated_at": SERVER_TIME, "history": hist}
            if isinstance(rec.get("expected_at"), str) and rec["expected_at"]:
                node["expected_at"] = rec["expected_at"]
            ext = {"legacy": {"v": LEGACY_V, **legacy}}
            if with_self:
                ext["review"] = {"v": REVIEW_V, "self": self_fields}
            node["ext"] = task_ext.clean_ext(ext)
            res.write = node
        else:
            mapping: dict = {"done": True, "done_at": done_ms, "updated_at": SERVER_TIME,
                             f"history/{res.hist_key}/at_ms": now_ms, f"history/{res.hist_key}/line": line}
            mapping.update(task_ext.ext_paths("legacy", LEGACY_V, legacy))
            if with_self:
                mapping.update(task_ext.ext_paths("review", REVIEW_V, {"self": self_fields}))
            res.write = mapping
    except task_ext.ExtError as e:
        res.status, res.errors = "error", [f"extension data refused: {e}"]
        return res
    res.status = "write"
    return res


def check_plan(cloud, plan: Any, batch: str, now: Optional[datetime] = None, tz: Optional[tzinfo] = None) -> tuple:
    """Every rule, no writes. Returns (plan_errors, [RowResult]). Reads Firebase once."""
    moment = _now(now)
    now_ms, tz = _now_ms(moment), tz or local_tz()
    errors: list = []
    if not isinstance(batch, str) or not BATCH_RE.match(batch):
        errors.append("the batch id must look like lm-20261109-1300 (lm- then lowercase letters, digits, dashes)")
    if not isinstance(plan, dict) or plan.get("plan_version") != PLAN_VERSION or not isinstance(plan.get("tasks"), list):
        errors.append(f"the plan file is not a plan_version {PLAN_VERSION} file with a `tasks` list")
        return errors, []
    bad = check_schema(cloud)
    if bad:
        errors.append(bad)
        return errors, []
    tasks = read_tasks(cloud)
    seen: set = set()
    results = []
    for row in plan["tasks"]:
        rid = row.get("id") if isinstance(row, dict) else None
        if isinstance(rid, str) and rid in seen:
            errors.append(f"task id {rid} appears twice in the plan")
            continue
        if isinstance(rid, str):
            seen.add(rid)
        results.append(_check_row(row, tasks, batch, now_ms, tz))
    return errors, results


def _show(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, indent=1, sort_keys=True)


def dry_run(cloud, plan: Any, batch: str, now: Optional[datetime] = None, tz: Optional[tzinfo] = None) -> dict:
    """Checks everything and lists the exact writes. Changes nothing. `ok` is False when anything is refused."""
    perr, rows = check_plan(cloud, plan, batch, now, tz)
    n = sum(1 for r in rows if r.status == "write")
    ok = not perr and all(r.status != "error" for r in rows)
    lines = [f"Dry run for batch {batch}: nothing is written."]
    lines += [f"ERROR: {e}" for e in perr]
    for r in rows:
        head = f"[{r.status.upper()}] {r.id} ({r.action})"
        if r.mode:
            head += f" {r.mode} -> {r.path}"
        lines.append(head)
        lines += [f"    ERROR: {e}" for e in r.errors] + [f"    warning: {w}" for w in r.warnings]
        if r.status == "write":
            lines.append(("    set (create if absent): " if r.mode == "copy" else "    update: ") + _show(r.write).replace("\n", "\n    "))
    lines.append(f"{n} task(s) would be written, {sum(1 for r in rows if r.status == 'already')} already done by this batch, "
                 f"{sum(1 for r in rows if r.status == 'ignored')} left as they are." + ("" if ok else " REFUSED: fix the errors above."))
    return {"ok": ok, "write_count": n, "phrase": f"MIGRATE {n} TASKS", "rows": rows, "plan_errors": perr, "lines": lines}


# ----------------------------------------------------------------------------
# Apply, verify, undo
# ----------------------------------------------------------------------------

def _dump(path: Path, data: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1, sort_keys=True)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def _batch_dir(backup_dir: Path, batch: str) -> Path:
    return Path(backup_dir) / batch


def apply(cloud, plan: Any, batch: str, confirm: Optional[str], backup_dir: Path, now: Optional[datetime] = None, tz: Optional[tzinfo] = None) -> dict:
    """The only command that writes. Returns {status, message, rows, backup, log, verify}. Status: applied | failed | refused | nothing."""
    out: dict = {"status": "refused", "message": "", "rows": [], "backup": None, "log": None, "verify": None}
    try:
        perr, rows = check_plan(cloud, plan, batch, now, tz)
    except CloudError as e:
        out.update(status="failed", message=f"Firebase could not be reached: {e}. Nothing was written.")
        return out
    problems = perr + [f"{r.id}: {e}" for r in rows for e in r.errors]
    if problems:
        out["message"] = "Refused, nothing was written: " + "; ".join(problems)
        return out
    todo = [r for r in rows if r.status == "write"]
    if not todo:
        out.update(status="nothing", message="Nothing to write: every migrate row is already done by this batch.")
        return out
    phrase = f"MIGRATE {len(todo)} TASKS"
    if confirm != phrase:
        out["message"] = f"Refused, nothing was written: type exactly {phrase} to confirm."
        return out

    moment = _now(now)
    bdir = _batch_dir(backup_dir, batch)
    before_file = bdir / "before.json"
    try:
        saved = json.loads(before_file.read_text(encoding="utf-8")) if before_file.exists() else {"touched": {}}
        touched = saved.get("touched", {})
        for r in todo:                                              # the FIRST state of a node wins (a re-run after a stop keeps the true original)
            touched.setdefault(r.path, cloud.get(r.path))
        _dump(before_file, {"batch": batch, "made_ms": _now_ms(moment), "touched": touched,
                            "modes": {**saved.get("modes", {}), **{r.path: r.mode for r in todo}}})
    except (OSError, ValueError, CloudError) as e:
        out.update(status="failed", message=f"The backup could not be written ({type(e).__name__}). Nothing was written.")
        return out
    out["backup"] = str(before_file)

    log: list = []
    failed = ""
    for r in todo:
        entry = {"id": r.id, "mode": r.mode, "path": r.path, "hist_key": r.hist_key}
        try:
            if r.mode == "copy":
                def make(current, node=r.write):
                    if current is not None:
                        raise TransactionAbort()                    # never a second copy
                    return json.loads(json.dumps(node))
                committed, _ = cloud.transaction(r.path, make)
                if committed:
                    entry["result"] = "written"
                else:
                    lg = _legacy_of(cloud.get(r.path))
                    if lg.get("batch") == batch and lg.get("from_id") == r.id:
                        entry["result"] = "already"
                    else:
                        entry["result"] = "error"
                        entry["error"] = "the id was taken by another node meanwhile"
                        failed = f"{r.id}: the id was taken meanwhile"
            else:
                cloud.update(r.path, r.write)
                entry["result"] = "written"
        except Exception as e:  # noqa: BLE001 - stop at the first error, whatever it is, and say so
            entry["result"], entry["error"] = "error", f"{type(e).__name__}: {e}"[:300]
            failed = f"{r.id}: {entry['error']}"
        log.append(entry)
        out["rows"].append(entry)
        if failed:
            break
    log_file = bdir / "log.json"
    try:
        _dump(log_file, {"batch": batch, "at_ms": _now_ms(moment), "rows": log, "stopped": failed or None})
        out["log"] = str(log_file)
    except OSError:
        pass
    if failed:
        out.update(status="failed", message=f"Stopped at the first error ({failed}). Tasks before it are written; fix the cause and run apply again "
                   f"(they report ALREADY), or run undo --batch {batch}.")
        return out
    out["verify"] = verify(cloud, plan, batch, backup_dir, tz)
    out.update(status="applied", message=f"{sum(1 for e in log if e['result'] == 'written')} task(s) written, batch {batch}. "
               + ("Verified: every node reads back as planned." if out["verify"]["ok"] else "VERIFY FOUND DIFFERENCES: see the list."))
    return out


def _strip(node: Any, batch: str) -> Any:
    """A task node without what this tool adds, to compare with the original."""
    if not isinstance(node, dict):
        return node
    n = json.loads(json.dumps(node))
    for k in ("done", "done_at", "updated_at"):
        n.pop(k, None)
    h = n.get("history")
    if isinstance(h, dict):
        for k in [k for k, v in h.items() if isinstance(v, dict) and str(v.get("line", "")).startswith("Migrated ") and f"(batch {batch})" in str(v.get("line"))]:
            del h[k]
        if not h:
            n.pop("history", None)
    ext = n.get("ext")
    if isinstance(ext, dict):
        ext.pop("legacy", None)
        rv = ext.get("review")
        if isinstance(rv, dict):
            rv.pop("self", None)
            rv.pop("v", None)
            if not rv:
                ext.pop("review")
        if not ext:
            n.pop("ext")
    return n


def verify(cloud, plan: Any, batch: str, backup_dir: Optional[Path] = None, tz: Optional[tzinfo] = None) -> dict:
    """Reads every migrate row's node back and compares it with the plan. Returns {ok, checked, differences}."""
    tz = tz or local_tz()
    diffs: list = []
    checked = 0
    before = {}
    if backup_dir is not None:
        bf = _batch_dir(backup_dir, batch) / "before.json"
        try:
            before = json.loads(bf.read_text(encoding="utf-8")).get("touched", {})
        except (OSError, ValueError):
            before = {}
    tasks = read_tasks(cloud)
    for row in plan.get("tasks", []) if isinstance(plan, dict) else []:
        if not isinstance(row, dict) or row.get("action") != "migrate":
            continue
        tid = str(row.get("id"))
        src = tasks.get(tid)
        deleted = src is not None and src.get("deleted") is True
        target = f"{COPY_PREFIX}{tid}" if deleted else tid
        path = f"{TASK_ROOT}/{target}"
        node = tasks.get(target)
        checked += 1
        d = lambda msg, t=tid: diffs.append(f"{t}: {msg}")  # noqa: E731
        if node is None:
            d(f"the node {target} is missing")
            continue
        lg = _legacy_of(node)
        for key, want in (("from_id", tid), ("batch", batch), ("mode", "copy" if deleted else "inplace"), ("done_src", row.get("done_src"))):
            if lg.get(key) != want:
                d(f"ext/legacy/{key} is {lg.get(key)!r}, expected {want!r}")
        if lg.get("v") != LEGACY_V:
            d("ext/legacy/v is not 1")
        if node.get("done") is not True:
            d("done is not true")
        want_ms = parse_when(row.get("done_at"), tz)
        if node.get("done_at") != want_ms:
            d(f"done_at is {node.get('done_at')!r}, the plan gives {want_ms!r}")
        if not isinstance(node.get("updated_at"), (int, float)):
            d("updated_at is not a number")
        if node.get("deleted") is True:
            d("the node carries the deleted marker")
        if task_ext.module_of(node, "review", 1) and "math" in (task_ext.module_of(node, "review", 1) or {}):
            d("review/math is present (this tool never writes it)")
        rv = (task_ext.module_of(node, "review", 1) or {}).get("self")
        rating = row.get("rating")
        if rating is None and rv is not None:
            d("review/self is present but the plan has no rating")
        if rating is not None and (not isinstance(rv, dict) or rv.get("rating") != rating):
            d("review/self/rating differs from the plan")
        new_lines = [k for k, v in (node.get("history") or {}).items() if isinstance(v, dict) and f"(batch {batch})" in str(v.get("line", "")) and str(v.get("line", "")).startswith("Migrated ")]
        if len(new_lines) != 1:
            d(f"expected exactly one Migrated history line, found {len(new_lines)}")
        orig = src if deleted else before.get(path)
        if orig is None:
            if not deleted:
                d("no backup of the original found: the unchanged fields were not compared")
            continue
        if deleted:
            for key in ("title", "created_at", "expected_at"):
                if node.get(key) != orig.get(key):
                    d(f"{key} differs from the source task")
            if row.get("cell", "last_known") == "last_known" and (node.get("imp"), node.get("urg")) != (orig.get("imp"), orig.get("urg")):
                d("the cell differs from the source task")
            old = _history_entries(orig)
            if row.get("copy_history", True) is not False:
                for k, v in old.items():
                    if (node.get("history") or {}).get(k) != v:
                        d(f"history line {k} differs from the source")
            elif len((node.get("history") or {})) != 1:
                d("copy_history is false but more than the one new line was written")
        elif _strip(node, batch) != _strip(orig, batch):
            d("fields outside done, done_at, updated_at, one history line and ext/legacy / review/self changed")
    return {"ok": not diffs, "checked": checked, "differences": diffs}


def undo(cloud, batch: str, backup_dir: Path, confirm: Optional[str] = None) -> dict:
    """Removes the copies of `batch` and restores the in-place tasks from `before.json`. Only touches nodes whose `ext/legacy.batch` is `batch`.
    Without `confirm` it only previews. Status: undone | preview | refused | nothing | failed."""
    out: dict = {"status": "refused", "message": "", "lines": []}
    if not isinstance(batch, str) or not BATCH_RE.match(batch):
        out["message"] = "the batch id must look like lm-20261109-1300"
        return out
    bf = _batch_dir(backup_dir, batch) / "before.json"
    try:
        saved = json.loads(bf.read_text(encoding="utf-8"))
        touched = saved["touched"]
    except (OSError, ValueError, KeyError):
        out["message"] = f"No backup for batch {batch} was found ({bf}). Nothing was changed."
        return out
    try:
        bad = check_schema(cloud)
        if bad:
            out["message"] = bad
            return out
        plan_ops, refusals = [], []
        for path, was in touched.items():
            cur = cloud.get(path)
            if was is None:
                if cur is None:
                    out["lines"].append(f"{path}: already removed")
                elif _legacy_of(cur).get("batch") == batch and _legacy_of(cur).get("mode") == "copy":
                    plan_ops.append(("delete", path, None))
                else:
                    refusals.append(f"{path}: not a node of batch {batch}")
            else:
                if cur == was:
                    out["lines"].append(f"{path}: already restored")
                elif _legacy_of(cur).get("batch") == batch and _legacy_of(cur).get("mode") == "inplace":
                    plan_ops.append(("restore", path, was))
                else:
                    refusals.append(f"{path}: not a node of batch {batch} (or changed by something else)")
        if refusals:
            out["message"] = "Refused, nothing was changed: " + "; ".join(refusals)
            return out
        for op, path, _ in plan_ops:
            out["lines"].append(f"{path}: would be {'removed' if op == 'delete' else 'restored'}")
        if not plan_ops:
            out.update(status="nothing", message="Nothing to undo.")
            return out
        phrase = f"UNDO {len(plan_ops)} TASKS"
        if confirm is None:
            out.update(status="preview", message=f"Preview only. To do it, confirm with: {phrase}")
            return out
        if confirm != phrase:
            out["message"] = f"Refused, nothing was changed: type exactly {phrase} to confirm."
            return out
        for op, path, was in plan_ops:
            if op == "delete":
                cloud.delete(path)
            else:
                cloud.set(path, json.loads(json.dumps(was)))
        _dump(_batch_dir(backup_dir, batch) / "undo_log.json", {"batch": batch, "ops": [[o, p] for o, p, _ in plan_ops]})
        out.update(status="undone", message=f"{len(plan_ops)} task(s) undone for batch {batch}.")
        return out
    except (CloudError, OSError) as e:
        out.update(status="failed", message=f"Stopped: {type(e).__name__}: {e}. Run undo again.")
        return out


# ----------------------------------------------------------------------------
# Command line
# ----------------------------------------------------------------------------

def _default_backup_dir() -> Path:
    from app import settings_store
    return settings_store.config_dir() / "migrations"


def main(argv: Optional[list] = None, cloud=None, now: Optional[datetime] = None, tz: Optional[tzinfo] = None,
         input_fn: Callable[[str], str] = input, out: Callable[[str], None] = print) -> int:
    """`cloud`, `now`, `tz`, `input_fn` exist for tests. The real command line has no flag for the clock (no Time Warp, real time only)."""
    ap = argparse.ArgumentParser(description="Bring old deleted KSM tasks into the DONE tab (Phase 7 T012). Dry run is the default; only `apply` writes.")
    ap.add_argument("--backup-dir", type=Path, default=None, help="where migrations/<batch>/before.json go (default: the app's config folder)")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("inventory", help="list every task and write legacy_plan.json (reads only)")
    p.add_argument("--from-export", type=Path, default=None, help="read a Firebase console export file instead of the live database")
    p.add_argument("--out", type=Path, default=Path("legacy_plan.json"))
    p.add_argument("--overwrite", action="store_true", help="replace an existing plan file (your edits would be lost)")
    p = sub.add_parser("dry-run", help="check the plan and print the exact writes (changes nothing)")
    p.add_argument("--plan", type=Path, default=Path("legacy_plan.json"))
    p.add_argument("--batch", default=None)
    p.add_argument("--from-export", type=Path, default=None)
    p = sub.add_parser("apply", help="back up, ask for the typed phrase, write, verify")
    p.add_argument("--plan", type=Path, default=Path("legacy_plan.json"))
    p.add_argument("--batch", required=True)
    p.add_argument("--confirm", default=None, help="the typed phrase (otherwise you are asked)")
    p = sub.add_parser("verify", help="read the written nodes back and compare with the plan")
    p.add_argument("--plan", type=Path, default=Path("legacy_plan.json"))
    p.add_argument("--batch", required=True)
    p = sub.add_parser("undo", help="remove the copies and restore the in-place tasks of a batch")
    p.add_argument("--batch", required=True)
    p.add_argument("--confirm", default=None)
    args = ap.parse_args(argv)
    backup_dir = args.backup_dir or _default_backup_dir()
    tz = tz or local_tz()
    try:
        from_export = getattr(args, "from_export", None)
        if from_export is not None:
            cloud, source = load_export(from_export), f"export file {Path(from_export).name}"
        else:
            if cloud is None:
                from app.cloud_sync import FirebaseCloudStore
                cloud = FirebaseCloudStore()
            source = "Firebase"
        moment = _now(now)
        if args.cmd == "inventory":
            if args.out.exists() and not args.overwrite:
                out(f"{args.out} already exists (it may hold your edits). Use --overwrite to replace it, or --out for another name.")
                return 2
            plan = inventory(cloud, moment, tz, source, allow_missing_schema=from_export is not None)
            args.out.write_text(json.dumps(plan, ensure_ascii=False, indent=1), encoding="utf-8")
            for line in format_inventory(plan):
                out(line)
            out(f"Plan written to {args.out}. Edit `action`, dates, ratings and notes, then run dry-run. Nothing was changed in Firebase.")
            return 0
        if args.cmd == "undo":
            res = undo(cloud, args.batch, backup_dir, args.confirm)
            for line in res["lines"]:
                out(line)
            out(f"[{res['status'].upper()}] {res['message']}")
            return 0 if res["status"] in ("undone", "preview", "nothing") else 1
        plan = load_plan(args.plan)
        batch = args.batch or "lm-" + moment.strftime("%Y%m%d-%H%M")
        if args.cmd == "dry-run":
            res = dry_run(cloud, plan, batch, moment, tz)
            for line in res["lines"]:
                out(line)
            return 0 if res["ok"] else 1
        if args.cmd == "verify":
            res = verify(cloud, plan, batch, backup_dir, tz)
            for d in res["differences"]:
                out("DIFFERENCE: " + d)
            out(f"[{'OK' if res['ok'] else 'DIFFERENCES'}] {res['checked']} node(s) checked.")
            return 0 if res["ok"] else 1
        # apply: show the dry run, then ask for the phrase
        res = dry_run(cloud, plan, batch, moment, tz)
        for line in res["lines"]:
            out(line)
        if not res["ok"]:
            return 1
        confirm = args.confirm
        if confirm is None and res["write_count"]:
            confirm = input_fn(f"Type {res['phrase']} to write these changes (anything else cancels): ").strip()
        done = apply(cloud, plan, batch, confirm, backup_dir, moment, tz)
        out(f"[{done['status'].upper()}] {done['message']}")
        if done["backup"]:
            out(f"Backup: {done['backup']}")
        if done["verify"]:
            for d in done["verify"]["differences"]:
                out("DIFFERENCE: " + d)
        return 0 if done["status"] in ("applied", "nothing") and (done["verify"] is None or done["verify"]["ok"]) else 1
    except (LegacyError, CloudError) as e:
        out(f"[FAILED] {e}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
