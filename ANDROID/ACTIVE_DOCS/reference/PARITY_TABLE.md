Last updated: 2026-11-07 19:00

# Parity table (A20): desktop tests against the Android twin

Status words: **done** = built, logic JVM-tested; **done*** = built, but the part that shows it is an Android class never built or run (the owner check closes it); **phone-way** = same result by a different, phone-fitting route; **desktop-machinery** = exists only because the desktop is a desktop (nothing to build); **gap** = a real difference (none left open, see the end).
Walked: every `test(` in `tests/ui/ui_smoke.test.js` and every `tests/test_*.py` file (names read, not code). Python wins over this table.

## 1. ui_smoke.test.js (grouped, in file order)
| Desktop tests (lines) | Android twin | Status | Phase and evidence |
|---|---|---|---|
| Add form: default deadline = LOCAL date (212) | Add form uses the phone's zone | done* | A5, `TaskServiceTest`, `TimeUtilTest` |
| Tasks in the right cells; no rebuild on unchanged data (218-225) | `MatrixFragment` draws from `MatrixCard`; the listener only fires on a changed snapshot | done* | A4, `TaskStoreCoreTest` |
| Drag a card, drop calls migrate (235-249) | long-press drag to a higher cell, one step rule | done* | A5/A6, `TaskServiceTest` |
| Detail panel not rebuilt every second; delete clears it; push-key ids; "no deadline" (258-278) | `MatrixCard`, `TaskService.delete` (marker) | done* | A4-A6, `TaskModelTest` |
| "Migration needed" warning in the banner (292) | chip says Offline + `MIGRATION_TEXT` in the banner | done | A19, `SyncChipTest`, `SyncSummaryTest` |
| Countdown updates on the minute (302) | 1-second tick in the Matrix | done* | A4 |
| Data-file warning banner (312) | the top-bar banner (notices, offline error) | phone-way | A19 (the desktop's data file is a PC file) |
| Settings groups, secrets masked, never in the page (333) | `SettingsFragment`, `SettingValidator.mask`, secrets via Keystore | done* | A13.2, `SettingValidatorTest`, `SettingsListModelTest` |
| Edit secret, rejected value keeps editor open, delete needs 2nd click, switch saves at once (344-393) | edit dialog, validation text, confirm, switch row | done* | A13.2, `SettingValidatorTest`, `SettingsRepositoryTest` |
| Test connection with unsaved override (380) | Test buttons use the typed text | done* | A13.1, `ServiceTestsTest` |
| Old `.env` offer, Import now (402) | Import .env dialog (paste or file); there is no old desktop `.env` on a phone | phone-way | A15, `SettingsPorterTest` |
| Filter box; history panel (413-423) | filter + history in Settings | done* | A13.2, `SettingsListModelTest` |
| Sync chip Off / Synced / Pending N / Offline, odd answers, text only, theme vars, contrast (437-498) | `SyncChip` + `SyncSummary`, plain TextView (no HTML), theme attributes | done* | A4/A19, `SyncChipTest`, `SyncSummaryTest`; contrast = owner check in 4 themes |
| Mobile tab: last sync, nothing-uploaded note, SYNC NOW (+ all switches off message, failing sync) (498-530) | MOBILE SYNC panel | done* | A19, `SyncSummaryTest` (lines); button = owner check |
| Export cloud data: path and counts, failure shown as text (545-557) | export through the file picker, counts in the message | phone-way | A19, `CloudExportTest` |
| Sync panel CSS / contrast (574-582) | theme attributes only | done* | A19; owner check |
| PROMPTS: roles, in-use mark, locked blocks, trigger-phrase live error, Save sends only the changed block, switch, Preview, Add block, Save as new, Set in use / Reset / Delete, Reset block, History + Restore, Keep mine / Take theirs, warnings, role switch (615-790) | `PromptsFragment` over `PromptStore` | done* | A16-A18, `PromptRulesTest`, `PromptEditTest`, `PromptQueueTest`, `PromptsScreenTest`, `PromptGoldenTest` |
| PROMPTS: failing calls, missing method, HTML inert (801-835) | no JS bridge; errors are `OpResult` texts, text in TextViews | phone-way | A16-A18 |
| Scope badges, env-variable setting, lost-edit notice, failed shared status hides box (848-874) | scope badge rows; no env variables on a phone; notices banner | done* / phone-way | A14, `SharedSettingsWriteTest` |
| Theme click saves per-device THEME (883) | theme picker, `Themes`, `recreate()` | done* | A1/A19 |
| Prompts and badge CSS: theme vars, contrast (895-903) | theme attributes | done* | A16; owner check in 4 themes |
| No JavaScript errors reach the Python log (926) | no JavaScript; crash handler logs to KLog | desktop-machinery | A1 `installCrashLogger` |

## 2. Python test files
| File (tests) | Android twin | Status |
|---|---|---|
| test_auto_escalation (25) | `EscalationTest`, `EscalationRunnerTest`, `WarpTest` | done |
| test_chat_sync (30) | `ChatSyncTest`, `ChatTest` | done |
| test_cloud_sync (19), test_record_sync (21), test_record_shape (18) | `ChatSyncTest`, `RecordKeysTest`, `ScanTest`, `AuditTest` | done |
| test_cloud_tasks (39), test_data_store (25) | `TaskOpsTest`, `TaskOpsGoldenTest`, `OfflineQueueTest`, `FileQueueStoreTest`, `OpOverlayGoldenTest`, `TaskStoreCoreTest`, `OfflineScreenTest` | done |
| test_config_scopes (20), test_config_sync (39), test_shared_settings (72) | `ConfigSyncTest`, `SharedSettingsWriteTest`, `SettingDefsTest` | done |
| test_prompt_store (72), test_prompt_templates (27), test_prompts_and_parser (20), test_prompts_api (25) | `Prompt*Test`, `ChatTest` (parser) | done |
| test_settings_store (42), test_settings_api (24), test_settings_tests (8) | `SettingsRepositoryTest`, `SettingValidatorTest`, `SettingsPorterTest`, `ServiceTestsTest` | done |
| test_sync_api (19) | `SyncSummaryTest`, `CloudExportTest`, `SyncChipTest`, `SyncWorkerTest` | done; "status never shows a saved key" was a gap, closed in A20 (`KsmApp.scrub`) |
| test_integration_smoke (15) | `AuditTest`, `ScanTest` (retry once on transient error), `TaskServiceTest`, `EscalationTest`; log buffer = `KLog` | done / phone-way |
| test_rules_v2 (12) | `TaskRulesTest` + `RulesCloud` (the same rules in a local simulator); the real rules file is never edited from Android | done |
| test_migration_v2 (24) | not built: the migration runs once on the PC (the 14 tasks are migrated; Android only shows "migration needed") | desktop-machinery |
| test_bridge_and_busy_guard (13) | the old phone bridge is retired; the busy guard is in `ChatSession`/`ScanSession` (tests in `ChatTest`, `ScanTest`) | desktop-machinery / done |
| test_5f3_fixes (14) | listener watchdog, single-instance window, force exit: desktop threads. On the phone the Firebase SDK reconnects itself and `ConfigListener.kick` runs every 30 s | phone-way; owner check S6 |
| test_5f_fixes (6) | list-shaped history, own-echo no notice, retry pause grows | done (`SharedSettingsWriteTest`, `TaskOpsTest`) |

## 3. Section 6 controls
`PARITY_MAP.md` lists every control with its phase; each phase's controls are built (A4 to A19). Not built on purpose: Done/Reopen buttons (the desktop has none), "hide this window" and Display choice for scans (a phone cannot capture another app's screen), old phone bridge.

## 4. Backoff for failed AI calls
Python has NO backoff for chat or audit and ONE retry after 1.5 s for scans on 503 / UNAVAILABLE / 500 / timeout (`screen_analyzer.py` 194-197). Android `ScanEngine` has the same single retry; chat and audit fail with the same plain messages. Python wins, so nothing is added.

## 5. Open rows
None. Everything marked done* is closed only by the owner's build and phone check (listed in STATE.md); that is a check, not a gap.
