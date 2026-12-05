# Legacy task migration: old deleted tasks into the DONE tab (owner-chosen)

Last updated: 2026-11-09 13:00
Owner request 2026-11-09: before the DONE feature existed, finished tasks were deleted. Some of them should now appear as completed tasks, chosen by hand, with details the owner decides. This is a PLAN and a procedure; nothing is built or migrated yet. Tasks T012 (tool) and T013 (the migration session itself). Decision D020.

## 1. What the export shows (file the Firebase export file uploaded 2026-11-09 (a console export of the realtime database), read 2026-11-09)
- 28 tasks under `ksm/tasks`, schema 2 (`ksm/meta`: migrated 2026-11-02, schema 2). 19 are soft-deleted (`deleted: true`), 9 are active. No task has `done` or `done_at` (the feature did not exist).
- The 19 deleted ones, by kind: 11 real tasks (candidates), 6 test tasks (`varad`, `varade`, two `ESC TEST`, `test 1`, `Test 2`), 2 empty stubs (`(deleted task)`, title lost before the 6B-3 migration).
- The 9 active ones: 6 recent tasks in use, and 3 old tasks that are still active but overdue since March (ids 107, 108, 109).
- **Completion dates are mostly lost.** Tasks deleted before the 2026-11-02 migration have `updated_at` = the migration time (07:29 to 07:36 UTC), not the real deletion. Six real ones were deleted after the migration, so their `updated_at` is the real deletion time (approx. completion). No task has work sessions or an estimate.
- **The cell is not reliable.** Almost every task shows 3,3 because the app raised urgency by rule 6 and the owner dragged cards up; for a deleted task this is only the last known cell.
- History lines exist (`L000`... for old tasks, `h<ms>-xxxx` for new) and are worth keeping.
- A pre-filled plan with these findings is `reference/legacy_plan_draft.json` (28 rows, my recommendations, edit it freely).

## 2. What is migrated and how
Two modes, chosen by the task's state:
- **copy** (task is deleted): a NEW task node `ksm/tasks/m-<old id>` is created (create-if-absent, so running twice never makes a second copy). The old deleted node is not touched. Why not undelete: the rules let a rules-obeying client write a deleted task only with `deleted: true`, so an undelete would work only through the service account and would be a one-off exception; a copy is rules-clean, easy to undo (remove the copy) and cannot hurt a phone that still shows the old state. Android hides done tasks (`TaskStoreCore`), so the phone shows nothing new.
- **inplace** (task is still active but old, ids 107 to 109 if the owner says they were done): ONE update on the same node: `done: true`, `done_at`, `updated_at`, one history line, `ext/legacy`, optional `ext/review/self`.

Fields (each can be switched off per task in the plan):
- Always: `title`, `created_at`, importance and urgency (the cell: `last_known` by default, or an `[imp, urg]` the owner types).
- `expected_at` (the deadline): copied by default.
- `done_at`: chosen by the owner per task (section 3). Stored as UTC ms; the plan accepts local text `YYYY-MM-DD HH:MM` or UTC text.
- History: the old lines are copied with their keys (`L000`... match the rules) by default (`copy_history`), plus ONE new line: "Migrated from deleted task 101 on 2026-11-09 (batch lm-...); completed date from <source>."
- Owner rating and note (optional): written as `ext/review/self` (`rating` 1 to 5, `note`, `at_ms`).
- NOT written: `review/math` (no sessions, no estimate, so no honest efficiency number; the DONE tab shows what it can compute from created, deadline and done date), work sessions, estimate.

`ext/legacy` v1 (new module, contract text in DATA_LAYOUT by T002, CHG-001): `from_id` (old task id), `batch` (text like `lm-20261109-1300`), `mode` (`copy` or `inplace`), `done_src` (`owner` | `deleted_at` | `due` | `guess`), `cell_src` (`last_known` | `owner`), `migrated_ms`, `note` (optional, up to 500). The DONE tab uses it to show "Migrated task: completed date from <source>, last known cell, no work time" so an approximate date is never shown as fact. Old clients ignore it (R1) and still see a normal done task.

## 3. Choosing the completion date (per task; the plan file has `done_at` and `done_src`)
| Source | When it is used | Honesty label |
|---|---|---|
| `owner` | the owner remembers the date | exact (owner's word) |
| `deleted_at` | task deleted after 2026-11-02: `updated_at` | approximate |
| `due` | deleted before 2026-11-02, date not remembered: the deadline | assumed |
| `guess` | the owner types a date but is not sure | assumed |
Rules checked by the tool: done not before `created_at`, not in the future, not before the deadline minus 30 days (warning only), local text converted with the PC's time zone.

## 4. Plan file (`legacy_plan.json`, made by the tool from Firebase or an export; edited by the owner)
Same shape as `reference/legacy_plan_draft.json`. Per task: `id`, `title_hint` (display only), `state` (`deleted` or `active`, checked again at apply), `created` (checked again at apply: a stale plan is refused), `action`, `done_at`, `done_src`, `rating`, `note`, `copy_history`, `cell`.
Actions: `migrate` (do it), `skip` (leave as is), `drop` (leave as is, listed as ignored: stubs), `leave` (active task, not part of this), `decide` (owner has not decided: apply refuses until changed).

## 5. Procedure (owner and Claude; T013 runs it; every step is repeatable)
- **P0 Before anything:** Phase 7 T010 is finished and the new rules are published once (D018, T002); the new desktop runs and the DONE tab opens. Take a fresh console export and keep it (the file uploaded 2026-11-09 is the baseline).
- **P1 Inventory:** `python migrate_legacy.py inventory [--from-export FILE]` prints every task (state, kind, last cell, dates) and writes `legacy_plan.json` with recommendations. Reads only.
- **P2 Owner edits the plan:** open the file, set `action` for each row, dates, ratings, notes. Claude can help read it in chat; Claude does not decide what was done.
- **P3 Dry run:** `python migrate_legacy.py dry-run --plan legacy_plan.json` checks every rule (section 3, ids free, plan not stale, ratings valid, `decide` rows) and prints EXACTLY what each task would get. Writes nothing. Repeat P2 and P3 until the owner is happy.
- **P4 Apply:** `python migrate_legacy.py apply --plan legacy_plan.json --batch lm-<date>` first saves a backup of every touched node to the config folder (`migrations/<batch>/before.json`), asks the owner to type `MIGRATE <n> TASKS`, then writes one task at a time (create-if-absent or one update), stops at the first error, writes `migrations/<batch>/log.json`.
- **P5 Verify:** the tool reads every written node back and compares it with the plan; then the owner opens the DONE tab and checks a few tasks (title, dates, label "Migrated task", history), and checks the phone still shows its usual tasks. A new console export is the proof for later.
- **P6 Undo (if needed):** `python migrate_legacy.py undo --batch lm-<date>` removes the copies of that batch and restores in-place tasks from `before.json`. Only touches nodes whose `ext/legacy.batch` equals the batch.
- **P7 Later, not now:** remove the old deleted nodes for good (a separate decision; nothing in this plan deletes anything).
Safety rules of the tool: dry run is the default; refuses when `ksm/meta/schema` is not 2, when Firebase is not configured, when the desktop Time Warp is on, or when a plan row says `decide`; never writes secrets; tests use the in-memory cloud and never the real Firebase; the real run is done by the owner on the PC (Claude has no access to the live database and cannot run P4 or P5 itself).

## 6. Decisions with my recommendations (answer "yes to your recommendations" or change any)
1. Copy deleted tasks into new done nodes and leave the old ones: YES (rules-clean, undoable).
2. The 11 real deleted tasks are migrated; the 6 tests and 2 stubs are not: YES.
3. The 3 old active tasks (gym session, Matrix project review, research paper discussion): YOUR CALL. If you did them: migrate in place with the date you remember. If not: delete them normally (or leave them). The draft marks them `decide`.
4. Done date default: real deletion time where known (6 tasks), the deadline where lost (5 tasks), replace with the date you remember: YES.
5. Keep the old history lines: YES. Ratings: leave empty now and rate later in the DONE tab: YES (no honest memory of effort).
6. Run it only after Phase 7 is built and checked (T013 after T010), never before: YES.

## 7. Risks and how the plan handles them
- Wrong dates shown as fact: every migrated task carries `done_src` and the DONE tab shows the label.
- Wrong cell: labelled `last known`; the owner can type a cell.
- Double run: copy is create-if-absent; the batch id and `from_id` are recorded; apply refuses a row whose copy already exists unless it belongs to the same batch (then it reports ALREADY).
- Phone: Android reads known keys only and hides done tasks; the old deleted nodes stay as they are.
- Rules: copy nodes are valid new tasks (history keys `L000` match, `done_at` is a number, imp and urg 1 to 3); the service account bypasses the rules but the shape is the same one the rules accept.
- Personal data: the plan file has titles; it lives on the owner's PC and in this zip only as `legacy_plan_draft.json` (titles shortened); shared test vectors never contain real task text.
