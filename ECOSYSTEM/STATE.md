# Ecosystem state

**Last updated:** 2026-11-09 14:00
**Version:** 23
**Status:** INTERRUPTED
<!-- Status: READY | IN PROGRESS | INTERRUPTED -->
**Next scope:** py (owner works `PY/DELIVERABLES/OWNER_RUN/OWNER_GUIDE.md`, reports results; DOC first, doc lag 3; then T013)

## What exists
Master zip `KSM_ECOSYSTEM_v###.zip` = `PY/` (desktop, pipeline template), `ANDROID/` (migrated to the pipeline template this session), `WEB/` (placeholder, nothing planned), `ECOSYSTEM/` (this master), `tools/` (validate, pack, scope, make_pack_slice).
Baseline: PY at 6C-4 and ANDROID at A20 are treated as in sync. No CHG records yet; the first behavior change will be CHG-001. FEATURES.md levels are first estimates (see its note).

## Last session
2026-11-09 py docs: `PY/DELIVERABLES/OWNER_RUN/` owner guide (40 steps) and progress checklist; T013 still INTERRUPTED. No code, no CHG. Doc lag 3.
Before that: 2026-11-09 py WORK T013: INTERRUPTED at Acceptance 1 (no owner confirmation of published rules / DONE tab in the real window); nothing run, no code, no CHG. `PY/DELIVERABLES/T013_legacy-migration/RESULT.md` has the resume point. Doc lag 2.
Before that: 2026-11-09 py WORK T010: Phase 7 check, no code: pytest 991 passed, UI 80, rules simulator 134 of 134, vectors PASS (3 KNOWN, KD-001); real emulator NOT run (jar download blocked); `PY/DELIVERABLES/T010_phase7-check/OWNER_CHECKLIST.md` (25 owner steps); FEATURES py L2 for F019, F020, F021, F022, F025. No CHG (contract impact none). Doc lag 1.
Before that: 2026-11-09 py DOC: folded the T012, T008, T009 notes into CHANGELOG / ROADMAP / README / PROJECT_MAP, D025, D026; T010 card paths fixed and the T008 owner checklist kept in its deliverable README; notes archived. Doc lag 0. Docs only, no CHG, no code.
Before that: 2026-11-09 py WORK T009: DONE tab UI (`webui/` index.html, app.js, style.css): list, detail, rating, Reopen, session add/edit/delete, migrated-task label; UI suite 80 passed (70 + 10 new, fail-before shown), pytest 991 passed, 0 failed; L2, real window NOT run (owner checklist in `PY/DELIVERABLES/T009_done-tab/README.md`). No CHG (contract impact none). Doc lag 3.
Before that: 2026-11-09 py WORK T012 + DETAIL T009: legacy migration tool `PY/CODE/migrate_legacy.py` + `app/legacy_migration.py` (inventory, dry run, apply with backup and typed phrase, verify, undo), 66 tests on the in-memory cloud; pytest 977 passed with the same 7 sandbox failures as without the new file (deps installed this time), UI 70 passed; L2, NOT run against Firebase; T009 card made full (planning gap closed). No CHG (contract impact none, CHG-001 holds the `legacy` shape). Doc lag 2.
Before that: 2026-11-09 py WORK T008: Matrix tab UI for Phase 7 (Start/Stop work, Done with rating dialog, Edit, running-chip highlight, "Working:" top bar, check-in dialog, Estimate in the add form) in `webui/` only; UI suite 70 passed (57 + 13 new); pytest 906 passed, same 11 sandbox failures; L2, real window NOT run. No CHG (contract impact none). Doc lag 1.
Before that: 2026-11-09 py DOC: folded the T006, T007, T011 notes into CHANGELOG / ROADMAP / README / PROJECT_MAP (WebAPI now 71 public methods), D023, D024; hints added to cards T008, T009, T010, T012; Correction on T006 card; notes archived. Doc lag 0. Docs only, no CHG, no code. Planning gap recorded: the last W6 task must detail the T009 stub before CLOSE.
Before that: 2026-11-09 py WORK T011: compatibility proof: `tests/test_compat_matrix.py` (frozen 6C-4 client replica, four-way matrix, M1 to M8; 35 tests), shared vector `compat_matrix.json` (16 cases, run_py PASS), F024 py L2; no app code changed, no bug found, no new CHG. pytest 906 passed (same 11 sandbox failures), UI 57 passed. Android has not run the vector (its own SYNC plan). Doc lag is now 3.
Before that: 2026-11-09 py WORK T007: WebAPI methods for work timer, Done/Reopen/rating, edit, done list, `shutdown_work` before `store.stop()`, 30 s ticker; 19 tests; L2; UI suite and real window not run. No new CHG. Rules still NOT published.
Before that: 2026-11-09 py WORK T006: `app/task_review.py` (efficiency math f1, `complete`, `rate`, `refresh_math`), vector `completion_efficiency.json` (16 cases, run_py PASS), 29 tests, L2; UI suite not run. No new CHG (CHG-001 covers f1). Rules still NOT published.
Before that: 2026-11-09 py DOC: folded the T003, T004, T005 notes into CHANGELOG / ROADMAP / README / PROJECT_MAP, D022, learned Reads added to cards T006, T007, T011, notes archived (doc lag 0). Docs only, no CHG.
Before that: 2026-11-09 py WORK T005: work-session engine `app/work_sessions.py` (32 tests, L2, not wired, no screen). No new CHG. Rules still NOT published. Doc lag is now 3, so DOC mode runs next.
Before that: 2026-11-09 py WORK T004: Done, Reopen, Edit and the completed list in TaskStore (17 tests, L2, no screen). No new CHG. Rules still NOT published.
Before that: 2026-11-09 py WORK T003: generic ext layer in code (`app/task_ext.py`, `TaskOps.set_ext`, `TaskStore` views and methods), 65 new tests, read-tolerance vector `task_ext_read.json` (14 cases, run_py PASS). L2; rules still NOT published, real emulator NOT run, no screen uses it yet. No new CHG (CHG-001 covers it).
Before that: 2026-11-09 py DOC: folded the Phase 7 planning notes and T002 into CHANGELOG / ROADMAP / README (doc lag 0); card hints for T003, T011, T012 improved. Docs only.
Before that: 2026-11-09 py WORK T002: extension slots built (rules file with `ext` per task and per owner, 34 new rules scenarios, DATA_LAYOUT "Extension slots"), CHG-001 (android/web n/a), F023 py L2. Rules NOT published, real emulator NOT run.
Before that: 2026-11-09 py PLAN (migration): legacy migration of old deleted tasks into the DONE tab planned from the owner's export (PY `LEGACY_MIGRATION.md`, tasks T012 and T013, D020, F025). Docs only.
Before that: 2026-11-09 py PLAN (final): compatibility contract `CONTRACT/COMPATIBILITY.md` (ED013, CC1 to CC10), FEATURES F024, Phase 7 plan upgraded (user-level `ksm/ext`, R7 to R9, task T011). Docs only.
Before that: 2026-11-09 py PLAN (finalize): live Firebase rules compared with the shipped v2 file: identical (PY D018). Phase 7 design checked against them; no code, rules or CHG changed.
Before that: 2026-11-09 py PLAN: Phase 7 planned (Done tab, work sessions, efficiency, editing; extension-slot schema, ED012). Tasks T002 to T010 in PY QUEUE; FEATURES F019 to F023 (L0). No code, rules or CHG yet (CHG-001 comes with T002). Earlier: 2026-11-09 py DOC (lag 0), 2026-11-08 E001.

## Open questions for the owner
0. **Live Firebase rules: CONFIRMED 2026-11-09** equal to the v2 file. T002 is built: publish the NEW rules once (`PY/DELIVERABLES/T002_extension-slots/OWNER_STEPS.md`); run the real emulator test on the PC first if you can (`npm test` in `PY/CODE/firebase/rules_tests`, needs Java).
1. **KD-001 trigger phrase spaces.** Android accepts the trigger phrase even when the model writes odd spaces (non-breaking space, line break); Python does not. Verified 2026-11-08 by `CONTRACT/test_vectors/run_py.py`. Decide: Python adopts it (then a PY session writes CHG-001 with Reference android) or the difference stays deliberate.
2. Accept the starting FEATURES.md levels, or correct them (only you can say what you saw working: L3).
3. Python D010 (one zip per session) is now ED006 for the whole ecosystem: confirm.

## Next options (pick one and add `scope:` to the prompt)
- `scope: android` Owner builds first (`gradlew test`, `assembleDebug`); paste any Gradle error text with the prompt (task T002).
- `scope: py` DOC mode (forced, doc lag 3), then T012 or T008; or `mode: audit` of the Phase 5/6 claims.
- `scope: ecosystem` plan a new cross-platform feature, set up WEB, or turn Android's golden fixtures into shared vectors.
