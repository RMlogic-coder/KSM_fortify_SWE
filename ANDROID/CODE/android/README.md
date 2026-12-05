# KSM Central v2 (Android, Java)

The native Android twin of the Python desktop app. Built in small phases (A0 to A21) from the Android developer guide.
**Current state: phase A6 coded** (A1 skeleton, themes, settings engine, log; A2 Firebase connection and email sign-in; A3 core Java for tasks; A4 live tasks and the Matrix; A5 add, drag to a higher cell, delete; A6 offline queue in a file, automatic escalation saved, Warp, sync chip). No chat or AI yet.

## Open and build
1. Android Studio Hedgehog (2023.1.1) or newer, bundled JDK 17.
2. File, Open, choose this `android` folder. Let Gradle sync (it downloads libraries once).
3. Run `app` on your phone (USB debugging) or an emulator. Package id: `com.ksm.central.v2`.

## Unit tests (no phone needed)
`gradlew test` (or Android Studio: right-click `app/src/test`, Run Tests). 229 tests (35 from A1 and A2, 80 from A3, 21 from A4, 24 from A5, 69 from A6); they compare this app with the desktop:
- `SettingDefsTest`: the 23 desktop settings (keys, defaults, kinds, scopes, limits, choices, texts) are all here, plus exactly 5 phone-only Firebase values.
- `SettingValidatorTest`: replays 1,679 answers the Python validator gave.
- Repository, device id and log scrubber tests.
- `FirebaseSetupTest`: reads the right app out of `google-services.json`, reports missing values, and checks the owner id equals every owner check in `database.rules.json`.
- A6 (pure Java): `OpOverlayGoldenTest` (33 cases made by the Python `apply_op`: waiting changes shown on top of the snapshot), `FileQueueStoreTest` (the queue file: restart, damaged file kept aside, atomic save), `OfflineQueueTest` (S1, S3, S5, restart in the middle, no second copy, a refusal during replay is dropped and shown once, no waiting for a time-out while offline), `EscalationRunnerTest` (when escalation is saved: fixed keys, once per run, never while Warp is on, two devices leave one line, offline, retry, refusal), `WarpTest`, `SyncChipTest`, `SyncWorkerTest`, `OfflineScreenTest` (what the Matrix shows and allows while changes wait).
- A5 (pure Java): `TaskServiceTest` (the ADD TASK form, drag rules, delete, stale views, migration state, rules-checked fake cloud), `CloudErrorsTest` (which Firebase errors are final, value conversion for the SDK).
- A4 (pure Java): `JsonTest` (the JSON codec), `TaskStoreCoreTest` (what the Matrix shows: 6 scenarios of the Python `all_tasks` plus the chip texts of `app.js` compared task by task; layout version, banner, chip states, saved copy replaced by the first live snapshot).
- A3 (all pure Java, no phone): `TimeUtilTest`, `TaskKeysTest`, `RecordKeysTest`, `EscalationTest`, `TaskModelTest` replay answers the Python code gave; `TaskRulesTest` proves the Java copy of the task rules agrees with the real rules simulator on 76 recorded writes; `TaskOpsGoldenTest` replays a 38-step run of the Python `TaskOps` and demands the same Firebase tree; `TaskOpsTest` ports the Python scenarios S2 to S5 (two devices, offline, stale queue) and the "cloud never raises" tests.

## When the desktop settings change
Re-generate the two fixtures and the Java list from the Python project (run in this folder):

    python tools/export_settings_defs.py <KSM_PROJECT>/CODE app/src/test/resources/settings_defs_python.json
    python tools/export_validate_cases.py <KSM_PROJECT>/CODE app/src/test/resources/validate_cases_python.json
    python tools/gen_settings_defs.py app/src/test/resources/settings_defs_python.json app/src/main/java/com/ksm/central/v2/core/PythonSettingDefs.java

`PythonSettingDefs.java` is generated: never edit it by hand.

## When the desktop task code changes (A3 files)
Re-generate the golden files from the Python project (needs Node.js):

    python tools/make_task_fixtures.py <KSM_PROJECT>/CODE app/src/test/resources
    python tools/make_matrix_fixtures.py <KSM_PROJECT>/CODE app/src/test/resources
    python tools/make_overlay_fixtures.py <KSM_PROJECT>/CODE app/src/test/resources

This rewrites `time_cases.json`, `escalation_cases.json`, `key_cases.json`, `ops_golden.json`, `rules_cases.json` and (A6) `overlay_cases.json`. If a Java test then fails, the Java code differs from Python: fix the Java.

## Never put in a zip you share
`google-services.json`, any API key, the sign-in password, a keystore, the Firebase export. `google-services.json.example` shows the shape only.

## Layout
- `core/` pure Java 8 APIs (no Android imports), unit-tested on a plain JVM.
- `cloud/FirebaseCloudStore` is the real `CloudStore` (blocking calls, background thread only; it logs a give-up and any late SDK answer).
- The waiting changes live in `files/task_ops_queue.json` (A6, same shape as the desktop's queue file); `KsmApp.runHousekeeping()` sends them and saves escalation every 30 s, on reconnect, on a new snapshot and after Warp.
- `data/` Android storage (SharedPreferences, Keystore) and `TaskRepository` (live listener + saved copy `tasks_cache.json`).
- `util/` log and themes. `ui/` screens. `res/` colours, themes, icons copied from the old app.
