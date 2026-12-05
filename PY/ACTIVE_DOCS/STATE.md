# Project state

**Project:** KSM (Karauli Shankar Mahadev, Central Command)
**Last updated:** 2026-11-09 14:00
**Version:** 24
**Status:** INTERRUPTED
<!-- Status: READY | IN PROGRESS | INTERRUPTED -->
**Docs current through:** T009 (2026-11-09; T012, T008, T009 folded into CHANGELOG "Phase 7 build: T012, T008, T009"; code unchanged by this DOC session)
**Code at:** 6C-4 + T003 to T009, T011 adds tests only (T009: DONE tab in webui index.html/app.js/style.css), T012 adds `app/legacy_migration.py` + `migrate_legacy.py` (not wired into the app) (T008: Matrix tab screens in webui app.js/index.html/style.css: Start/Stop, Done + rating, Edit, running highlight, Working bar, check-in dialog, Estimate; T007: WebAPI work-timer/Done/edit/done-list methods, ticker, `shutdown_work` hook, `work` in get_snapshot; T006: `app/task_review.py`; T005: `app/work_sessions.py`; T004: Done/Reopen/Edit; T003: ext layer; no screen yet)
**Doc lag:** 3
<!-- Doc lag = number of unfolded notes below. 3+ -> DOC mode forced. 6+ -> coding refused unless user types `force`. -->
**Audit due:** no

## Goal
Phase 7 (PY desktop only): a DONE tab with all details of completed tasks, a start/stop work timer (one task at a time), efficiency stored two ways (calculated f1 and the owner's 1-5 rating), editing of active tasks, and a forward-compatible Firebase layout (`ext` modules). Design: `ACTIVE_DOCS/reference/PHASE7_DESIGN.md`.

## Current phase
Phases 1 to 5 closed; Phase 6 narrowed to 6A-6C CLOSED (owner check 6C-4 passed 2026-11-02); 6D to 6H DEFERRED. **Phase 7 (Done tab, work sessions, efficiency, editing) is PLANNED, nothing built:** tasks T002 to T013 in QUEUE (T002 to T007, T011, T012 full cards; T008 to T010 and T013 stubs); compatibility contract in `ECOSYSTEM/CONTRACT/COMPATIBILITY.md`.

## Last completed work
2026-11-09 14:00 (docs): `DELIVERABLES/OWNER_RUN/OWNER_GUIDE.md` (40 owner steps) and `OWNER_PROGRESS.md` (status table, T013 gate). No code.
Earlier: 2026-11-09 13:30 (WORK T013): INTERRUPTED before any step: owner did not confirm rules published or DONE tab opening in the real window. No code, no Firebase. See Resume point.
Earlier: 2026-11-09 12:33 (WORK T010): Phase 7 check, no code: pytest 991 passed, UI 80 passed, rules simulator 134 of 134, vectors PASS (3 KNOWN, KD-001); real emulator NOT run (jar download blocked). `DELIVERABLES/T010_phase7-check/OWNER_CHECKLIST.md` (25 owner steps). FEATURES py L2 for F019, F020, F021, F022, F025. Contract impact: none. Phase 7 code is built; owner checks and T013 remain.
Earlier: 2026-11-09 19:10 (DOC): folded the T012, T008, T009 notes into one CHANGELOG entry "Phase 7 build: T012, T008, T009", ROADMAP Phase 7 build status, README status, PROJECT_MAP (9 tabs, new files, line counts, sandbox baseline 991 passed, 0 failed), D025, D026; T010 card: stale `ECOSYSTEM/` paths now `../ECOSYSTEM/`, the archived T008 note replaced by the T008 deliverable README (which now carries the 7-step owner check); hints added to T010 and T013; notes moved to `ARCHIVE/retired_sessions/`. No Scope escapes in the folded notes (no card Writes to correct). Reads added: T010 and T013 cards (to edit them, DOC step 3), `T008_matrix-ui/README.md`, `DELIVERABLES/INDEX.md` tail, `ECOSYSTEM/USAGE_LOG.md` tail, `tools/validate.py` (path rule), line counts by `wc`. Code untouched.
Earlier (all folded, details in CHANGELOG): T009 DONE tab UI; T012 legacy migration tool; T008 Matrix tab screens; T011 compatibility proof; T006/T007 efficiency math and WebAPI; T003 to T005 ext layer, Done/Edit, work sessions; T002 extension slots (CHG-001); Phase 7 planning; pipeline migration.

## Resume point
T013 stopped at Acceptance 1: owner has not confirmed the new rules are published (checklist step 2) nor that the DONE tab opens in the real window. Nothing was run or migrated. Next py session: the prompt must state those confirmations (and give the fresh export / `inventory` output), then follow `DELIVERABLES/T013_legacy-migration/RESULT.md` and LEGACY_MIGRATION section 5. Owner checklist and guide: `DELIVERABLES/OWNER_RUN/` (report your results with the prompt; Claude updates OWNER_PROGRESS.md). Doc lag 3 means DOC mode runs first.

## Unfolded session notes
<!-- one per line: - SESSION_YYYY-MM-DD_HHMM_T001.md: one-line summary -->
- SESSION_2026-11-09_1233_T010.md: Phase 7 check, owner checklist, FEATURES py L2 (no code)
- SESSION_2026-11-09_1330_T013.md: T013 interrupted, owner preconditions not confirmed (no code)
- SESSION_2026-11-09_1400_T013.md: owner guide + progress checklist (OWNER_RUN), docs only

## Next task
T013 (W9, card is now FULL; needs the owner: checklist steps 1, 2 and 24 first). A DOC session can run first (doc lag 1). Doc lag is 1 (the T010 note). Owner steps, any time: the 25 steps in `DELIVERABLES/T010_phase7-check/OWNER_CHECKLIST.md` (publish the new rules once, real-window checks, old phone), and before T013 a fresh Firebase console export.

## Known issues (full list: ROADMAP "Known open issues (migrated from old STATE)")
- T010 (2026-11-09): Phase 7 is proven at L2 only. The real Firebase emulator test for the rules has still never been run (sandbox cannot download the jar); the new rules are still unpublished; no Matrix, DONE tab, timer, kill-recovery or old-phone step has been checked by the owner (`OWNER_CHECKLIST.md`). `pytest` is not listed in `requirements.txt`.
- T012 (migration tool) is proven only on the in-memory cloud: the real `FirebaseCloudStore.transaction` with a server-time value in the new node, and the live run, are untested (T013). The desktop Time Warp cannot be seen from the command line, so the tool uses the real clock only.
- Live Firebase console rules CONFIRMED 2026-11-09: equal to the shipped v2 file (D018); old Android works with them. Still open: the NEW rules (with `ext`, built in T002) must be published once by the owner.
- The rules file rejects any unknown task field (`$other` false); Phase 7 T002 opens `ext` slots.
- The matrix hides done tasks; the DONE tab (T009) shows them. The T008 Matrix screens and the T009 DONE tab are proven only by the jsdom UI suite (80 passed), not in a real window. T003 added `TaskStore.every_task()` / `get_task()`; no screen uses them yet.
- 5F3 proven only by fakes and sandbox suites, not a real network drop; Phase 5 retest parked.
- Watchdog uses the SDK registration's private `_thread`; a `firebase-admin` upgrade could disable it silently.
- Small 6C follow-ups (default-on uploads with no Firebase queue records; a refused write looks like a network error; one timing flake in `test_5f_fixes.py`; no "done" button).
- Older phases not hand-checked (Phase 2 mouse drag / live chat / audit; Phase 3 key tests and imports; 4D/4E Wi-Fi-off cases).
- Exposed pre-Phase-1 keys still need rotating. Owner questions on Phase 5 still open.
- No audit of Phase 5/6 "done" claims against the code has been run in the new pipeline (`mode: audit` when wanted).
- Test baseline: sandbox after T009 pytest 991 passed, 0 failed (dependencies installed), UI 80 passed; owner's PC baseline 707 passed + 4 skipped, UI 57 (2026-11-02), not re-run there. The older "11 sandbox failures" were missing packages. Real Firebase emulator test for rules: never run yet.