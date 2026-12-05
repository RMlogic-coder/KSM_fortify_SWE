"""
migration_v2.py
---------------
Phase 6B-3: the ONE-TIME move of the tasks to the v2 layout (`firebase/DATA_LAYOUT.md`, "Migration"). Until it has run, `ksm/meta.schema`
is 1 or missing and the app (6B-2 `TaskStore`) shows the "migration needed" banner and no tasks.

Run it from the CODE folder (Firebase must be set up in the app's Settings):

    python migrate_v2.py --dry-run      # shows what would happen, changes nothing
    python migrate_v2.py                # choice A: migrate the local tasks (and any old Phase 4 cloud records)
    python migrate_v2.py --fresh        # choice B: write schema 2 with no tasks (the old data is NOT moved)

What it does (choice A), in this order:
 1. Reads `ksm/meta.schema`. 2 or more: nothing to do, nothing is changed (running it twice changes nothing, it never lowers the schema).
 2. Backs up `data/matrix_data_pro.json` into `data/backups/` (RULEBOOK section 7). Nothing is written online before the backup exists.
 3. Converts every local task and every old Phase 4 cloud record (`updated_at_ms`, history list, local-text times) to v2:
    * times without `Z` are India time (UTC+05:30, owner decision 2026-11-01) and are stored as UTC text with `Z`;
    * each history line `[YYYY-MM-DD HH:MM:SS] text` becomes `{at_ms, line}` under the fixed key `L000`, `L001`, ... in the old order
      (a line without a readable stamp keeps its whole text and takes the task's `created_at` as `at_ms`);
    * ids stay as they are (as text); `updated_at` is the server clock.
 4. Writes each task node. A task that is ALREADY in v2 shape in Firebase is never overwritten (a second run, or a run that stopped
    halfway, must not undo edits made since).
 5. Reads everything back and checks it. Only if the check passes: `meta.schema = 2`, `migrated_at`, `migrated_by` are written LAST.
    A half-finished run therefore leaves schema below 2 and can simply be run again.

When a task exists both locally and as an old cloud record, the cloud record is the base; `imp` and `urg` take the higher value (v2 never
lowers them), and local history lines the cloud record lacks are added after its lines. Old cloud delete markers (no title) become a hidden
`deleted: true` task with the title "(deleted task)" so the id stays deleted; a LOCAL task with the same id is still migrated (you chose
to keep your local tasks) and the report says so.

Nothing here touches API keys, chats, audits or scans (those older records keep their text, read as India time).
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Optional

from app import config
from app.cloud_sync import META_PATH, SERVER_TIME, TASK_ROOT, CloudError, redact_values
from app.cloud_tasks import IST, LINE_MAX, TITLE_MAX, utc_text
from app.logger import get_logger

log = get_logger(__name__)

SCHEMA = 2
_ID = re.compile(r"^[A-Za-z0-9_\-]{1,40}$")
_STAMP = re.compile(r"^\[(\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}:\d{2})\]\s*(.*)$", re.DOTALL)
DELETED_TITLE = "(deleted task)"


@dataclass
class MigrationReport:
    status: str = ""                 # migrated | already | dry_run | failed
    message: str = ""
    backup: str = ""
    written: list = field(default_factory=list)       # ids written now
    kept: list = field(default_factory=list)          # ids already in v2 shape, left untouched
    history_lines: int = 0
    warnings: list = field(default_factory=list)
    fresh: bool = False

    @property
    def ok(self) -> bool:
        return self.status in ("migrated", "already", "dry_run")


# ----------------------------------------------------------------------------
# Conversion (pure functions, no network)
# ----------------------------------------------------------------------------

def stamp_ms(text: str) -> Optional[int]:
    """`2026-03-16 17:32:12` (India time) as UTC milliseconds, or None if unreadable."""
    try:
        dt = datetime.strptime(text.replace("T", " ")[:19], "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST)
        return int(dt.astimezone(timezone.utc).timestamp() * 1000)
    except (ValueError, TypeError):
        return None


def utc_ms(text: str) -> int:
    return int(datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc).timestamp() * 1000)


def convert_history(lines: Any, created_at: str, warnings: list, tid: str) -> dict:
    """Old history (list of `[stamp] text` lines) as `{L000: {at_ms, line}, ...}` in the old order."""
    if isinstance(lines, dict):             # Firebase returns a dict when a list has gaps
        lines = [v for _, v in sorted(lines.items(), key=lambda kv: int(kv[0]) if str(kv[0]).isdigit() else 0)]
    out: dict = {}
    fallback = utc_ms(created_at)
    for i, raw in enumerate(lines or []):
        text = redact_values(str(raw)).strip()
        if not text:
            continue
        m = _STAMP.match(text)
        at, line = (stamp_ms(m.group(1)), m.group(2).strip()) if m else (None, text)
        if at is None:
            at, line = fallback, text
        if not line:
            line = "(empty)"
        if len(line) > LINE_MAX:
            line = line[:LINE_MAX - 1] + "…"
            warnings.append(f"task {tid}: a history line was cut to {LINE_MAX} characters")
        out[f"L{i:03d}"] = {"at_ms": at, "line": line}
    return out


def _level(value: Any, what: str, tid: str, warnings: list) -> int:
    try:
        n = int(value)
    except (TypeError, ValueError):
        n = 0
    if 1 <= n <= 3:
        return n
    fixed = min(3, max(1, n or 1))
    warnings.append(f"task {tid}: {what} {value!r} is outside 1 to 3 and was stored as {fixed}")
    return fixed


def convert_task(raw: dict, now_utc: str, warnings: list) -> Optional[dict]:
    """One old task (local file or old cloud record) as a v2 record WITHOUT `updated_at`, or None if it cannot be used.
    Returns a dict with the v2 fields; `history` is the converted map."""
    try:
        tid = str(raw["id"]).strip()
    except (KeyError, TypeError):
        warnings.append("a task without an id was skipped")
        return None
    if not _ID.match(tid):
        warnings.append(f"task {tid!r}: the id is not allowed in the v2 layout and the task was skipped")
        return None
    title = redact_values(str(raw.get("title") or "")).strip()
    if not title:
        warnings.append(f"task {tid}: no title, skipped")
        return None
    if len(title) > TITLE_MAX:
        title = title[:TITLE_MAX - 1] + "…"
        warnings.append(f"task {tid}: the title was cut to {TITLE_MAX} characters")
    history_lines = raw.get("history")
    created = utc_text(raw.get("created_at")) if raw.get("created_at") not in (None, "") else None
    if created is None:
        first = next((m.group(1) for m in (_STAMP.match(str(x)) for x in (history_lines or [])) if m), None) if isinstance(history_lines, list) else None
        created = utc_text(first) if first else None
        if created is None:
            created = now_utc
        warnings.append(f"task {tid}: created_at could not be read; {created} was used")
    rec: dict = {"id": tid, "title": title, "imp": _level(raw.get("imp"), "importance", tid, warnings),
                 "urg": _level(raw.get("urg"), "urgency", tid, warnings), "created_at": created}
    if raw.get("expected_at") not in (None, ""):
        due = utc_text(raw.get("expected_at"))
        if due is None:
            warnings.append(f"task {tid}: the deadline {raw.get('expected_at')!r} could not be read and was left out")
        else:
            rec["expected_at"] = due
    if raw.get("deleted") is True:
        rec["deleted"] = True
    rec["history"] = convert_history(history_lines, created, warnings, tid)
    return rec


def is_v2_record(rec: Any) -> bool:
    """A node the 6B-2 store and the rules already understand: server-clock `updated_at`, history as a map, UTC times."""
    if not isinstance(rec, dict) or not isinstance(rec.get("history"), dict) or "title" not in rec:
        return False
    if isinstance(rec.get("updated_at"), bool) or not isinstance(rec.get("updated_at"), (int, float)):
        return False
    return str(rec.get("created_at", "")).endswith("Z")


def _tombstone(tid: str, raw: dict, now_utc: str) -> dict:
    ms = raw.get("updated_at_ms")
    when = utc_text(datetime.fromtimestamp(int(ms) / 1000, timezone.utc)) if isinstance(ms, (int, float)) and ms > 0 else now_utc
    return {"id": tid, "title": DELETED_TITLE, "imp": 1, "urg": 1, "created_at": when or now_utc, "deleted": True,
            "history": {"L000": {"at_ms": utc_ms(when or now_utc), "line": "Deleted before the 6B-3 migration."}}}


def merge(cloud_rec: dict, local_rec: dict) -> dict:
    """Cloud record as the base; imp/urg take the higher value; local history lines the cloud lacks follow its own lines."""
    out = json.loads(json.dumps(cloud_rec))
    out["imp"] = max(out["imp"], local_rec["imp"])
    out["urg"] = max(out["urg"], local_rec["urg"])
    if "expected_at" not in out and "expected_at" in local_rec:
        out["expected_at"] = local_rec["expected_at"]
    have = {(h["at_ms"], h["line"]) for h in out["history"].values()}
    n = len(out["history"])
    for key in sorted(local_rec["history"]):
        h = local_rec["history"][key]
        if (h["at_ms"], h["line"]) not in have:
            out["history"][f"L{n:03d}"] = h
            have.add((h["at_ms"], h["line"]))
            n += 1
    return out


# ----------------------------------------------------------------------------
# The migration
# ----------------------------------------------------------------------------

def read_local_tasks(path: Path) -> list:
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    if isinstance(data, dict):
        data = data.get("tasks", [])
    if not isinstance(data, list):
        raise ValueError("the local task file is not a list of tasks")
    return [t for t in data if isinstance(t, dict)]


def backup_local(path: Path, now: Optional[datetime] = None) -> Path:
    path = Path(path)
    folder = path.parent / "backups"
    folder.mkdir(parents=True, exist_ok=True)
    stamp = (now or datetime.now()).strftime("%Y%m%d-%H%M%S")
    target = folder / f"{path.stem}.pre-6B3-{stamp}{path.suffix}"
    n = 1
    while target.exists():
        n += 1
        target = folder / f"{path.stem}.pre-6B3-{stamp}-{n}{path.suffix}"
    shutil.copy2(path, target)
    if target.read_bytes() != path.read_bytes():
        raise OSError("the backup does not match the original")
    return target


def _cloud_tasks(cloud) -> dict:
    raw = cloud.get(TASK_ROOT)
    if isinstance(raw, list):               # dense integer keys come back as a list
        raw = {str(i): v for i, v in enumerate(raw) if v is not None}
    return {str(k): v for k, v in raw.items() if isinstance(v, dict)} if isinstance(raw, dict) else {}


def migrate(cloud, local_path: Optional[Path] = None, device_id: str = "", fresh: bool = False, dry_run: bool = False,
            now: Optional[datetime] = None) -> MigrationReport:
    """Runs the migration against `cloud` (a `CloudStore`). Never raises for expected problems: the report says what happened.
    `fresh=True` is choice B (schema 2, no tasks, nothing read from the local file)."""
    rep = MigrationReport(fresh=fresh)
    moment = now or datetime.now(timezone.utc)
    now_utc = moment.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    try:
        current = cloud.get(f"{META_PATH}/schema")
    except CloudError as e:
        rep.status, rep.message = "failed", f"Could not read Firebase: {e}"
        return rep
    if isinstance(current, (int, float)) and not isinstance(current, bool) and current >= SCHEMA:
        rep.status, rep.message = "already", f"Firebase is already on layout {current}. Nothing was changed."
        return rep

    try:
        # -- gather and convert everything BEFORE any write ------------------------------------------------
        planned: dict = {}
        if not fresh:
            if local_path is None or not Path(local_path).exists():
                rep.status, rep.message = "failed", "The local task file was not found. Nothing was changed. (Use --fresh to start without old tasks.)"
                return rep
            local_raw = read_local_tasks(Path(local_path))
            if not dry_run:
                rep.backup = str(backup_local(Path(local_path)))
            locals_: dict = {}
            for raw in local_raw:
                rec = convert_task(raw, now_utc, rep.warnings)
                if rec is not None:
                    if rec["id"] in locals_:
                        rep.warnings.append(f"task {rec['id']}: the id appears twice in the local file; the later one was used")
                    locals_[rec["id"]] = rec
            remote = _cloud_tasks(cloud)
            for tid, raw in remote.items():
                if is_v2_record(raw):
                    rep.kept.append(tid)
                    continue
                if "title" not in raw:       # an old delete marker
                    old = _tombstone(tid, raw, now_utc)
                    if tid in locals_:
                        rep.warnings.append(f"task {tid}: Firebase held an old delete marker, but the local task was migrated anyway")
                    else:
                        planned[tid] = old
                    continue
                conv = convert_task({**raw, "id": tid}, now_utc, rep.warnings)
                if conv is not None:
                    planned[tid] = merge(conv, locals_[tid]) if tid in locals_ else conv
            for tid, rec in locals_.items():
                if tid not in planned and tid not in rep.kept:
                    planned[tid] = rec
        else:
            remote = _cloud_tasks(cloud)
            rep.kept = [t for t, r in remote.items() if is_v2_record(r)]
            if any(not is_v2_record(r) for r in remote.values()):
                rep.warnings.append("Firebase holds old-format task records; they were left alone (choice B does not convert them)")

        rep.written = sorted(planned, key=lambda t: (len(t), t))
        rep.history_lines = sum(len(r["history"]) for r in planned.values())
        if dry_run:
            rep.status = "dry_run"
            rep.message = (f"Would write {len(planned)} task(s) with {rep.history_lines} history line(s), keep {len(rep.kept)} already in v2, "
                           f"then set schema {SCHEMA}.")
            return rep

        # -- write the tasks (each node in one write), then verify, then the schema LAST -------------------
        for tid in rep.written:
            rec = {k: v for k, v in planned[tid].items() if k != "id"}
            rec["updated_at"] = SERVER_TIME
            cloud.set(f"{TASK_ROOT}/{tid}", rec)

        back = _cloud_tasks(cloud)
        for tid in rep.written:
            got, want = back.get(tid), planned[tid]
            if not is_v2_record(got) or got.get("title") != want["title"] or len(got.get("history", {})) < len(want["history"]) \
                    or got.get("imp", 0) < want["imp"] or got.get("urg", 0) < want["urg"]:
                rep.status = "failed"
                rep.message = f"Task {tid} did not read back correctly. The schema was NOT changed; run the migration again."
                return rep
        cloud.update(META_PATH, {"schema": SCHEMA, "migrated_at": now_utc,
                                 "migrated_by": device_id or "unknown"})
        rep.status = "migrated"
        rep.message = (f"{len(rep.written)} task(s) and {rep.history_lines} history line(s) written; layout {SCHEMA} is now active."
                       if not fresh else f"Layout {SCHEMA} is now active with no migrated tasks.")
        return rep
    except CloudError as e:
        rep.status, rep.message = "failed", f"Firebase could not be reached: {e}. The schema was NOT changed; run the migration again."
        return rep
    except (OSError, ValueError, json.JSONDecodeError) as e:
        rep.status, rep.message = "failed", f"{type(e).__name__}: {e}. The schema was NOT changed."
        return rep


# ----------------------------------------------------------------------------
# Command line
# ----------------------------------------------------------------------------

def default_local_path() -> Path:
    return Path(config.__file__).resolve().parent.parent / "data" / "matrix_data_pro.json"


def main(argv: Optional[list] = None, cloud=None) -> int:
    ap = argparse.ArgumentParser(description="One-time move of the KSM tasks to the Firebase v2 layout (Phase 6B-3).")
    ap.add_argument("--fresh", action="store_true", help="choice B: write schema 2 with no tasks (the old local tasks are not moved)")
    ap.add_argument("--dry-run", action="store_true", help="show what would happen and change nothing")
    ap.add_argument("--local", type=Path, default=None, help="path of matrix_data_pro.json (default: data/matrix_data_pro.json)")
    args = ap.parse_args(argv)
    if cloud is None:
        from app import settings_store
        from app.cloud_sync import FirebaseCloudStore
        cloud = FirebaseCloudStore()
        device = settings_store.device_identity()["device_id"]
    else:
        device = "d-cli"
    rep = migrate(cloud, args.local or default_local_path(), device_id=device, fresh=args.fresh, dry_run=args.dry_run)
    print(f"[{rep.status.upper()}] {rep.message}")
    if rep.backup:
        print(f"Backup of your task file: {rep.backup}")
    if rep.written:
        print("Tasks: " + ", ".join(rep.written))
    if rep.kept:
        print("Already in the new layout (left alone): " + ", ".join(rep.kept))
    for w in rep.warnings:
        print("Note: " + w)
    return 0 if rep.ok else 1


if __name__ == "__main__":
    sys.exit(main())
