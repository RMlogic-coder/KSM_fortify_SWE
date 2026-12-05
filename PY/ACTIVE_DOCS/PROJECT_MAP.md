# Project map: KSM (Karauli Shankar Mahadev, Central Command)

Last updated: 2026-11-09 19:10
Built from the old docs plus a scan of every module's public API (not a line-by-line read). Large modules are mapped at API level only; see "Not mapped yet".

## Overview
Personal desktop task manager: 3x3 Eisenhower matrix (importance 1-3 x urgency 1-3). Python 3.10+, pywebview window with an HTML/CSS/JS front end.
Groq chat turns conversation into scored tasks; Gemini audits the matrix and describes screenshots. **Firebase Realtime Database is the one source of truth for tasks** (PC app = client with a local cache);
chat, audits and scan text also upload by default. Settings, prompts and shared config live in Firebase (`ksm/config`). Free Firebase plan only; offline-first; API keys never in Firebase.
Status: Phases 1-5 closed, Phase 6 narrowed to 6A-6C and closed 2026-11-02. Phase 7 built to T009 (backend T002 to T007, T011; screens T008, T009; migration tool T012); T010 check and T013 migration session remain. Web app / Android (6D-6H) deferred. `CODE/README.md` is an old user-facing readme (says 7 tabs, 145 tests, local task file): outdated, code wins.

## How to run / test
- Run: `cd CODE && python main.py`. Install: `pip install -r requirements-dev.txt` (runtime: groq, google-genai, firebase-admin, pywebview, mss, Pillow, keyring, python-dotenv).
- Python tests: `cd CODE && python -m pytest -q`. Front end (jsdom): `cd CODE/tests/ui && npm install && npm test`. Rules: `CODE/firebase/rules_tests` (`npm test` emulator, `npm run test:sim`).
- Linux sandbox after T009 (2026-11-09): pytest 991 passed, 0 failed (needs `pip install -r CODE/requirements.txt`, with `--break-system-packages`, and `--ignore-installed PyJWT` if pip cannot replace the Debian one; without the packages 7 to 11 tests fail); UI 80 passed. A test run leaves `CODE/logs/ksm.log` and `tests/ui/node_modules`: delete both before packing.
- Last known baseline (owner's Windows PC, 2026-11-02): pytest 707 passed + 4 skipped (711); UI 57 passed; rules 100/100 in the emulator (2026-11-01). NOT re-run during migration. Since T002 (2026-11-09) the rules list has 134 scenarios (simulator 134/134; emulator not run for the new ones); in the Linux sandbox 11 pytest tests fail on the untouched code too (not diagnosed).
- One-time script `CODE/migrate_v2.py` (already run; never run again).

## Directory index
| Path | Purpose | Key files / symbols |
|---|---|---|
| `CODE/main.py` | entry point | calls `app.gui.main_window.run` |
| `CODE/app/gui/` | window + JS bridge | `main_window.py` (`run`, `start_online_copy`; `run`'s `finally` calls `api.shutdown_work()` before `store.stop()` since T007); `web_api.py` (1202L; `WebAPI`, 71 public methods = everything the page can call: tasks, chat, audit, scan, settings_*, prompt_*, sync, theme; since T007 also `start_work`, `stop_work`, `answer_checkin`, `add_work_session`, `edit_work_session`, `delete_work_session`, `done_task`, `reopen_task`, `set_self_rating`, `edit_task`, `get_done_tasks`, `shutdown_work`; `get_snapshot` has `work`; private `_work`, `_ticker`, `_work_call`, `_local_ms`) |
| `CODE/app/gui/webui/` | the whole UI (9 tabs: MATRIX, DONE, AI CHAT, STRATEGY, SCREEN SCAN, MOBILE SYNC, PROMPTS, SETTINGS, DEBUG LOG; 4 themes) | `index.html` (271L), `style.css` (477L), `app.js` (2073L; since T008/T009 also the Matrix work/Done/Edit dialogs and `loadDone` / `renderDoneList` / `renderDoneDetail`) |
| `CODE/app/data_store.py` | task cache of Firebase `ksm/tasks`, live listener, migration up one step, escalation | `TaskStore` (since T003/T004 also `every_task`, `get_task`, `set_ext`, `set_done`, `reopen_task`, `edit_task`, `done_tasks`), `escalation_for`, `apply_op`, `view_task` |
| `CODE/app/cloud_tasks.py` | field-level task writes + offline queue; no public method raises | `TaskOps` (since T003: `set_ext`, `set_done(fields=)`, `add_task(ext=)`; T004: `set_fields(ext_fields=)`), `OpResult`, `push_id` |
| `CODE/app/task_ext.py` | (T003) pure helpers for `ext/<module>`: tolerant reader, validating writer, R8 test | `ext_of`, `stored_version`, `module_of`, `review_is_current`, `ext_paths`, `clean_ext`, `ExtError` |
| `CODE/app/work_sessions.py` | (T005) work-timer engine, no threads, not wired yet | `WorkSessions` (start, stop, stop_all, tick, answer_checkin, recover_orphans, add/edit/delete_session, sessions_of, total_ms), `split_by_local_day`, `length_text` |
| `CODE/app/task_review.py` | (T006) efficiency math and completion glue | `compute_math` (formula f1), `review_paths`, `format_duration_ms`, `efficiency_text`, `RATING_LABELS`, `ReviewError`; `complete`, `rate`, `refresh_math`; `TaskOps.set_done` / `TaskStore.set_done` take optional `at_ms`, `line` |
| `CODE/app/legacy_migration.py`, `CODE/migrate_legacy.py` | (T012) one-off legacy migration tool, NOT wired into the app: old deleted tasks to done `m-<old id>` copies, old active tasks done in place, `ext/legacy` v1; real clock only | `inventory`, `check_plan`, `dry_run`, `apply`, `verify`, `undo`, `load_export`, `main`; `migrate_legacy.py` is the CLI wrapper; procedure in `ACTIVE_DOCS/reference/LEGACY_MIGRATION.md` |
| `CODE/app/cloud_sync.py` | online-copy engine for chat/audits/scans: stores, outbox, key helpers | `SyncEngine`, `engine_from_config`, `FirebaseCloudStore`, `MemoryCloud`/`MemoryTreeCloud` (fakes), `utc_*`, `record_key` |
| `CODE/app/chat_sync.py`, `record_sync.py` | save chat messages / audit+scan answers online | `ChatSync`, `start_chat_sync`; `RecordSync`, `start_record_sync` |
| `CODE/app/settings_store.py` | config folder, OS keychain, winner order, validation, import/backup/history, redaction | `SettingsStore`, `SettingDef` (scope per setting), `mask_secret`, `redact_text`, `get_store` |
| `CODE/app/shared_settings.py`, `config_sync.py` | COMMON and PER-DEVICE settings in `ksm/config`; one live listener with watchdog | `SharedSettings`; `ConfigSync`, `get_hub` |
| `CODE/app/prompt_templates.py`, `prompt_store.py`, `prompt_use.py` | prompt blocks (locked vs editable), prompt library with versions, the one door for prompt text | `TASK_TRIGGER_PHRASE`, `assemble`, `fill`; `PromptStore` (1348L); `built`, `text`, `notes` |
| `CODE/app/ai_assistant.py`, `strategy_officer.py`, `screen_analyzer.py` | Groq chat + task extraction; Gemini audit; screenshot to Gemini vision | `AIAssistant` (`parse_tasks`), `StrategyOfficer`, `ScreenAnalyzer` |
| `CODE/app/firebase_bridge.py`, `firebase_app.py` | old phone bridge (`incoming_tasks`/`ai_responses`; retirement deferred with 6D-6H); the single Firebase app factory | `FirebaseBridge`, `run_bridge_safely`; `get_app` |
| `CODE/app/config.py`, `logger.py`, `single_instance.py`, `settings_tests.py`, `migration_v2.py` | settings as attributes; log with key redaction; one-copy lock (port 47653); Test buttons; one-time v2 migration | `reload()`; `setup_logging`; `acquire`; `run_test`; `migrate` |
| `CODE/prompts/*.txt` | four prompt files in block format (`@@@ block <id> <editable\|locked>`); refused if layout differs from code | `general_helper`, `task_translation_prompt`, `strategy_audit`, `screen_analyzer` |
| `CODE/firebase/` | `database.rules.json` (about 335L, deny by default, owner only, `ext` slots since T002), `DATA_LAYOUT.md` (paths, scopes, rules), `rules_tests/` | see DATA_LAYOUT "Phase 6 layout (v2)" |
| `CODE/tests/` | pytest suite, mostly `test_<module>.py`; `tests/ui/ui_smoke.test.js` (jsdom); `taskhelpers.py` (TaskStore on in-memory tree) | `conftest.py` (temp config, keyring off); fixtures in `fixtures/phase4_prompts/` are OLD prompts kept on purpose |
| `CODE/data/` | `matrix_data_pro.json`, OLD local tasks, no longer read | backup only |

## Data flow in one line
chat -> `AIAssistant` (Groq) -> reply contains trigger phrase -> strict extraction (`parse_tasks`) -> `TaskStore` -> `TaskOps` -> Firebase `ksm/tasks`; the live listener feeds `TaskStore`'s cache; UI polls `WebAPI`.

## Test map (which tests guard what)
`test_data_store`, `test_auto_escalation` (TaskStore); `test_cloud_tasks`; Phase 7: `test_task_ext` (ext layer), `test_task_done_edit` (Done/Reopen/Edit), `test_work_sessions` (timer engine), `test_task_review` (f1 and completion glue), `test_task_api` (the T007 WebAPI methods and the ticker), `test_legacy_migration` (T012 tool on the in-memory cloud, 66 tests), `test_compat_matrix` (frozen 6C-4 client replica, four-way matrix, M1 to M8; fixture `fixtures/compat_v2_tasks.json`); shared vectors in `ECOSYSTEM/CONTRACT/test_vectors/` run by `run_py.py` (`task_ext_read`, `completion_efficiency`, `compat_matrix`); `test_cloud_sync`, `test_chat_sync`, `test_record_sync`, `test_record_shape` (6C record shape); `test_settings_store`, `test_settings_tests`, `test_settings_api` (WebAPI settings);
`test_shared_settings`, `test_config_sync`, `test_config_scopes`; `test_prompt_store`, `test_prompt_templates`, `test_prompts_api`, `test_prompts_and_parser`; `test_sync_api`; `test_bridge_and_busy_guard`;
`test_migration_v2`; `test_rules_v2` (rules file structure + local simulator); `test_5f_fixes`, `test_5f3_fixes` (Phase 5F regressions); `test_integration_smoke` (cross-backend contracts).

## Hot files (shared; tasks touching these should run one at a time)
- `app/gui/web_api.py` + `app/gui/webui/app.js`: every user-visible feature crosses both.
- `app/settings_store.py` (`SettingDef` registry) + `app/config.py` + `app/shared_settings.py`: adding or changing a setting touches all three, plus `firebase/DATA_LAYOUT.md` scopes and tests.
- `firebase/database.rules.json` + `firebase/DATA_LAYOUT.md` + `rules_tests/`: change together; rules must not be published without the owner.
- `prompts/*.txt` + `app/prompt_templates.py`: block layout and the trigger phrase must stay in step.

## Conventions
- Times stored in UTC, shown local; record keys `<UTC stamp>-<deviceId>`; text ids from Firebase push keys; no arrays in Firebase; importance/urgency only go up.
- Tests use fakes (`MemoryCloud`, `MemoryTreeCloud`, `reset_*_for_tests`); never live APIs, never the real keychain or `matrix_data_pro.json`.
- Each service is its own module ("ministry"); the AI modules reach the prompt library only through `prompt_use`.
- Known cross-platform difference: `AIAssistant.reply_contains_trigger` (`app/ai_assistant.py`) tests the trigger phrase with a plain substring check; Android also accepts odd spaces (KD-001, `ECOSYSTEM/CONTRACT/KNOWN_DIVERGENCES.md`, owner decision open). Any change there needs a CHG record (PY owns the trigger phrase).

## Not mapped yet
- Internals of the largest modules (`prompt_store.py` 1348L, `settings_store.py` 967L, `web_api.py` 1202L, `cloud_sync.py` 798L, `data_store.py` 685L, `app.js` 2073L): mapped at public-API level only.
- Function-level hints per task come from PLAN/DETAIL sessions; add "Must read" symbols to cards as tasks are planned.
