# Phase 7 design (FINAL): Done tab, work sessions, efficiency, editing, compatibility (PY desktop only)

Last updated: 2026-11-09 13:00
Owner decisions of 2026-11-09 (all recommendations accepted). Scope: PY desktop only; Android and Web follow later through CHG records.
Everything here is a PLAN. Nothing is built until the task cards say so. Verification levels: L1 coded, L2 automated tests, L3 owner-verified.

## 0. Goal in one paragraph
Mark a task completed and keep a DONE tab that shows everything about it: how and when it was created, the cell it was in when finished, the days and hours
it was actively worked on (start/stop timer, one task at a time), how efficiently it was done (a calculated value and the owner's own rating), and its full history.
Tasks can be edited while active. The data model must be able to grow (new fields, new models, later psychological models) without a Firebase rules change and without breaking older apps. Firebase always holds the newest data and old app versions keep working on it: the policy is `ECOSYSTEM/CONTRACT/COMPATIBILITY.md` (CC1 to CC10, ED013) and section 1b below.

## 1. Extension slots (forward-compatible task schema) [contract, task T002]
Problem found 2026-11-09: `database.rules.json` ends the task node with `"$other": {".validate": false}`. Any new top-level task field is rejected for every client
that obeys the rules (Android signs in as the owner). The desktop uses a service account and bypasses the rules. Reading is already tolerant: Python `view_task` and Android
`TaskModel` take only the keys they know.
Fix: ONE new rules publish adds an open container, `tasks/<id>/ext/<module>/...`. After that, new features add modules and need no rules change.
- Module name: `^[a-z][a-z0-9_]{0,29}$`. Every module has `v` (whole number, 1 or more). Inside a module the rules check nothing else.
- Top-level task fields stay exactly as in schema 2. Never add a top-level field again. `meta.schema` is NOT bumped for additive work (only for a breaking change).
- Rules change (exact): inside `ksm/tasks/$id` add a child `ext` with `.validate` "newData.hasChildren()" and a child `$module` with `.validate`
  "$module.matches(/^[a-z][a-z0-9_]{0,29}$/) && newData.child('v').isNumber() && newData.child('v').val() % 1 === 0 && newData.child('v').val() >= 1"; keep `$other` false at task level.
  The new file accepts everything the old file accepted (superset), so older Android keeps working after the publish.
- Client rules (go into DATA_LAYOUT "Extension slots" and CHG-001):
  R1 Ignore any module or field you do not know. R2 A module whose `v` is higher than the version you implement is ignored whole (a bump means "meaning changed";
  adding a field inside a module does not bump `v`). R3 Write only your own module's changed paths with one multi-path update (plus `updated_at` and a history entry); never
  rewrite a whole task or another module. R4 A missing module means defaults; the feature keeps working. R5 Never remove a module you do not own. R6 Values: text up to 20000
  characters, no arrays (use keyed maps), no `null` stored.
- User-level slot (same publish, same envelope): `ksm/ext/<module>/...` for models that belong to the owner, not to one task (for example a future psychological model). Rules: inside `ksm` add a child `ext` with `.write` = the owner uid rule, `.validate` "newData.hasChildren()", and a child `$module` with the same `.validate` as the task module. Nothing else is added to the rules.
  More client rules: R7 a whole-task rewrite (today only the `move` transaction, on Python and on Android) copies the stored record and changes only its own keys, so unknown fields and modules survive; a new whole-task operation must do the same and have a test. R8 a stored result that depends on a legacy attribute carries a copy of it and is ignored when they differ (`review/math.done_ms` must equal `done_at`). R9 never write a module whose stored `v` is higher than the version you implement.
- What the rules cannot check inside `ext` is checked by the client (`app/task_ext.py`) and its tests.
- LIVE RULES CONFIRMED 2026-11-09: the owner pasted the live console rules; compared as JSON they are IDENTICAL to the shipped `database.rules.json` (v2, task block ends with `$other` false, no `ext`).
  So the base for T002 is known: old Android works today, and the new file is a strict superset of what is live.
- Checks of this design against the live rules (reading only, nothing run): (1) the task `.write` rule needs `updated_at === now` and the five required fields in the task AFTER the write, so every Android or Web write into `ext` must be a multi-path update that also sets `updated_at` to the server time (R3 already says so; the service-account desktop bypasses rules but must write the same shape);
  (2) `done: true` needs `done_at` as a number in the same update (T004 writes both in ONE update); (3) `ksm/.read` covers `ext`, so no read rule is needed; (4) a deleted task is write-closed by the `.write` rule, so `ext` writes on it fail without a new rule (a T002 scenario);
  Correction (T002, 2026-11-09, D021): check (4) was wrong. Run in the simulator, an `ext` write on a deleted task is ACCEPTED while the `deleted` marker is kept (like a history line, scenario M23); only a whole-task overwrite without the marker is rejected (M24). Kept as is: it lets a client stop a running session on a task deleted elsewhere.
  (5) history keys keep the existing `h<13 digits>-<4 chars>` shape.
- Owner steps (Claude never publishes): (a) DONE: live rules compared and confirmed equal to the shipped v2 file; (b) publish the new file once, after T002 is built and tested (Firebase console, Realtime Database, Rules, paste, Publish); (c) then use the new desktop version.
  If the rules are never published, the desktop still works (service account) but nothing is guarded and Android cannot use `ext`.

## 1b. Compatibility (old and new clients on one Firebase) [policy: CONTRACT/COMPATIBILITY.md; proof: tasks T003 and T011]
Facts found by reading code 2026-11-09 (not run): the live rules equal the shipped v2 file (D018). Android and Python write an existing task with one multi-path `update` of only the touched fields, EXCEPT the `move` (drag) operation, which is a whole-task transaction on both platforms. In that transaction both copy the stored record and change `imp`, `urg`, `updated_at` and `history`, so unknown keys such as `ext` survive. This is the behavior R7 turns into a contract and T003/T011 test. Android reads known keys only (`TaskModel`).
New clients keep the OLD attributes true (CC2): deadline edit writes `expected_at`, title edit `title`, Done writes `done` and `done_at` AND the review; new data (estimate, sessions, review, later models) is written in addition, in `ext`.
Mixed-version cases and what each client does:
- M1 old client marks a task done (no `ext/review`): the DONE tab lists it ("completed on another device"), shows created, completed, cell, history, no work time and no efficiency; nothing is written until the owner rates it (then `review/math` is written with `done_ms` = `done_at`).
- M2 old client reopens and completes again: `review/math.done_ms` differs from `done_at`, so the review is stale (R8) and is shown as missing; the next completion on a new client replaces it.
- M3 old client drags a task to a higher cell (whole-task transaction): `ext` survives untouched (R7). A done or running task keeps its sessions.
- M4 old client deletes a task: `deleted: true`; `ext` stays; new clients hide it, and a running session on it is stopped at the next sync.
- M5 old client creates a task: no `ext`; new clients show defaults (no estimate, no sessions).
- M6 a client with `work` v1 meets a task whose `work` has `v` 2 (written by a newer client): it ignores the module whole (R2) and does NOT start or edit sessions there (R9); the button says "update the app".
- M8 old tasks migrated from deleted ones (`m-<old id>` copies with `ext/legacy`): normal done tasks for every client; Android hides them; the DONE tab labels them "Migrated task" and shows no work time or efficiency (no `review/math`, R4).
- M7 a new client meets data with a module it does not know (a future model): ignores it, keeps it (R1, R5, R7).
Rollout order (CC9): 1 publish the new rules file in the console (owner), 2 install the new desktop, 3 other clients later through their own SYNC plans. Publishing the rules first is safe for old clients because the file is a superset.
Proof plan: T003 tolerant reader and unknown-survival tests; T011 frozen "old client" replica (the 6C-4 `view_task` and `move` transaction, copied into a test file) against new data, new code against old data, and the four-way matrix as a shared vector `compat_matrix.json`; T010 owner checklist item: old Android still signs in, shows tasks and drags one with an `ext` present.

## 2. Module shapes, version 1 [contract, written into DATA_LAYOUT by T002; code by T003 onward]
`ext/plan` (v1): `estimate_min` whole number 1 to 14400 (optional); `note` text up to 2000 (optional).
`ext/work` (v1): `sessions/<key>` where key = `s` + 13-digit start ms + `-` + 4 chars of a-z0-9; each session: `start_ms` (UTC ms), `stop_ms` (UTC ms; ABSENT while running),
`src` = `timer` | `manual` | `edited` | `auto`, `imp` and `urg` (the cell at start), `dev` (device id `d-xxxxxxxx`). A running session = one without `stop_ms`.
`ext/legacy` (v1, set only by the migration tool, see `LEGACY_MIGRATION.md`): `from_id`, `batch`, `mode` (`copy` | `inplace`), `done_src` (`owner` | `deleted_at` | `due` | `guess`), `cell_src` (`last_known` | `owner`), `migrated_ms`, `note` (optional, up to 500).
`ext/review` (v1): `math` = {`f`: "f1", `at_ms`, `imp`, `urg` (cell at completion), `created_ms`, `due_ms` (optional), `done_ms`, `active_ms`, `calendar_ms`, `estimate_min` (optional), `eff_pct` (optional), `margin_pct` (optional), `on_time` (optional, true/false)};
`self` = {`rating` 1 to 5, `note` (optional, up to 500), `at_ms`}.
History: every change adds a normal `h...` history line (existing key shape, no rules change), for example "Work session started", "Work session stopped (1h 05m)",
"Work session added by hand (2026-11-08 18:00 to 19:00)", "Work session edited", "Estimate set to 90 min", "Edited: title, deadline", "Marked done.", "Reopened.", "Rated 4 of 5 by owner".

## 3. Work sessions [task T005 engine, T007 wiring]
- One running task at a time. Starting B stops A at the same millisecond (A's `src` stays `timer`).
- Raw UTC start/stop are stored; days are split at LOCAL midnight only when displayed (`split_by_local_day`).
- Closing the app stops any running session at that moment (`shutdown_work()` runs before `store.stop()` in `main_window.run`; if offline the stop waits in the operation queue file).
- Crash or power loss: a local file `work_beat.json` in the config folder (task id, session key, last beat) is touched every 30 s. At the next start, a session still open on THIS
  device is closed at the last beat (`src` = `auto`, history says so). A session open on another device is left alone.
- Check-in "Still working on <title>?": first after 15 minutes, then each next interval is 15 minutes longer, capped at 60 (check-ins at 15, 45, 90, 150, 210 ... minutes into
  the session). Buttons: Keep going / Stop now. No answer within 2 minutes: the session stops at the moment the prompt appeared (`src` = `auto`). Constants live in `work_sessions.py`, not in
  settings (no SettingDef, no contract churn).
- Manual add / edit / delete of a session after the fact: allowed, also on a done task. Checks: start earlier than stop, stop not in the future, at most 24 h, no overlap with ANY
  session of any task (running included). Editing marks `src` = `edited`. Every change leaves a history line. Editing a done task's sessions refreshes its `review/math`.
- If the running task is deleted or completed by another device (listener update), its session stops at that moment (`src` = `auto`, history says why). If another client wrote a higher `work` version on a task, no session is started or edited there (R9).
- Start is refused while the desktop Time Warp is not zero (the timer must use the real clock). A done or deleted task cannot be started.

## 4. Efficiency, two ways [task T006]
Calculated (formula `f1`, frozen at completion, stored with its version so a later formula never rewrites old results):
- `active_ms` = sum of the task's session lengths (the running session of this task is stopped first when Done is pressed).
- `calendar_ms` = `done_ms` - `created_ms`.
- `eff_pct` (only with an estimate and `active_ms` of at least 60 000): floor(100 x estimate_ms / active_ms + 0.5). 100 = on plan, above 100 = faster than planned, below = slower. Shown capped at 999.
- `margin_pct` (only with a deadline later than `created_ms`): floor(100 x (due_ms - done_ms) / (due_ms - created_ms) + 0.5). Negative = finished late. `on_time` = done_ms <= due_ms.
Rounding is half up (floor(x + 0.5)) on every platform, never the language's default rounding. Owner's own rating: 1 Lowest, 2 Below average, 3 Average, 4 Good, 5 My best, optional note. Asked when pressing Done (Skip allowed), editable later in the DONE tab.
The two are stored side by side (`review/math`, `review/self`) and never merged into one number.

## 5. Done and Reopen [task T004]
- Done (while the task is not done and not deleted): stop its running session, compute `review/math`, then ONE update writes `done: true`, `done_at`, the review paths, `updated_at`, one history line.
  The task keeps the cell it had (done tasks are not escalated or moved). Reopen writes `done: false`; sessions, history and review stay; the next completion replaces `review/math` (the old one is named in the history).
- A review is valid only while `review/math.done_ms` equals `done_at` (R8). Tasks completed by an old client have no review (M1) and are still listed.
- `all_tasks()` keeps hiding done tasks (matrix). `done_tasks()` returns them, newest completion first.

## 6. Editing an active task [task T004]
Title, deadline (or clear it), estimate, note. Not editable: importance and urgency (they only go up, by drag, because rules and auto-escalation depend on it). A later deadline does not
lower an urgency that already escalated. Done and deleted tasks are not editable (Reopen first). One history line lists what changed.

## 7. Screens [tasks T008, T009]
Matrix tab detail panel: Done, Start/Stop, Edit buttons; the running task's chip is highlighted and the top bar shows "Working: <title> 00:12:30"; add form gets an optional Estimate (minutes);
check-in dialog; rating dialog on Done.
DONE tab (new, after MATRIX; a migrated task shows a "Migrated task" label with the source of its completed date, its last known cell, and no work time or efficiency): list newest completion first (title, completed date, cell, active time, eff %, rating). Click opens the detail: created (when and how, from the first history line),
completed, cell at completion, deadline and margin, calendar time, active time, sessions grouped by local day with day totals, calculated efficiency, own rating (editable), full history, Reopen,
add/edit/delete session.

## 8. Not in Phase 7 (ROADMAP "Ideas")
Stats panel (week/month totals, on-time rate, average per cell), filters and search on DONE, CSV export, feeding completed history into the strategy audit, running timers on several devices,
Android and Web screens (each needs its own SYNC plan after CHG-001); the first psychological model itself (it only needs a new module name under `ksm/ext` or `tasks/<id>/ext`, no rules publish); a minimum-client-version warning (possible later as `ksm/ext/app`).

## 8b. Legacy migration [plan: reference/LEGACY_MIGRATION.md; tasks T012 tool, T013 owner session]
Old deleted tasks can be brought into the DONE tab by hand: the owner chooses which tasks, the completion date (with its source), cell, history, rating and note in a plan file; a tool with dry run, backup, typed confirmation, verify and undo writes them as new done tasks (deleted ones) or marks old active ones done in place. Nothing here is automatic. Needs T002 (`ext/legacy` shape), T003, T004 and the published rules.

## 9. Verification plan
Python: new test files per task, then the full suite (`python -m pytest -q`; baseline 707 passed + 4 skipped on the owner's PC 2026-11-02, not re-run by any session yet). Rules: `npm run test:sim`
(Node), emulator `npm test` only if Java exists. UI: `tests/ui` (jsdom). Shared vectors: `python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py`. Compatibility: T011 (frozen old-client replica, four-way matrix, shared vector `compat_matrix.json`). L3 only from the owner's checklist (T010).
