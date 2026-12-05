# Project map: KSM Android

Last updated: 2026-11-08 20:30
Built from the old README, ROADMAP and the generated CODE_MAP. The per-class list is `ACTIVE_DOCS/CODE_MAP.md` (regenerate with `python3 tools/make_code_map.py` from `ANDROID/`; read it instead of directories).

## Overview
Native Android (Java 8 APIs in `core/`, classic Views, package `com.ksm.central.v2`, one Gradle module `app`) twin of the KSM desktop app: Eisenhower matrix of tasks, AI chat (Groq), strategy audit and image scan (Gemini), prompts editor, settings, MOBILE SYNC, debug log, all against the same Firebase Realtime Database, signed in as the owner (email and password). Phases A0 to A20 coded; A21 (device acceptance) pending. The desktop code it copies is `PY/CODE` (read-only; symbol correspondence in `ECOSYSTEM/SYMBOL_MAP.md`).

## How to run / test
- Sandbox, no Gradle: `sh CODE/android/tools/run_jvm_tests.sh` (all) or `... TaskOpsTest` (one class). Setup once per sandbox: see PROJECT_RULES. Last known: 398 to 399 tests OK.
- Owner's PC: open `CODE/android` in Android Studio; `gradlew test`, `assembleDebug`, `assembleRelease` (keystore from `keystore.properties`). First time: import the Firebase values in Settings (never into the code). Details `CODE/android/README.md` (old text, says phase A6; code wins).
- Golden files from Python: `CODE/android/tools/make_*_fixtures.py PY/CODE <output>`; `app/src/main/assets/prompt_templates.json` is generated and must equal the test copy (`run_jvm_tests.sh` checks).

## Directory index
| Path | Purpose | Key files / symbols |
|---|---|---|
| `CODE/android/app/src/main/java/com/ksm/central/v2/core/` | pure Java 8 logic, JVM-tested; one class per Python concern | `TaskOps`, `TaskService`, `OpOverlay`, `QueueStore`, `Escalation`, `ChatEngine`, `AuditEngine`, `ScanEngine`, `SettingsRepository`, `SharedSettings`, `ConfigSync`, `PromptStore`, `PromptAssembler`, `RegexFlags` |
| `.../cloud/` | Firebase and HTTP | `CloudClient`, `AuthManager`, `FirebaseCloudStore`, `ConfigListener`, `GroqHttpClient`, `GeminiHttpClient` |
| `.../data/` | Android storage | `TaskRepository`, `TaskCacheFile`, `PrefsKeyValueStore`, `KeystoreSecretCodec` |
| `.../ui/` | fragments: Matrix, Chat, Strategy, Scan, Sync, Prompts, Settings, Debug | `MatrixFragment`, `ChatFragment`, `PromptsFragment`, `SettingsFragment` |
| `.../util/`, root | `KLog`, `Themes`; `KsmApp`, `MainActivity` (top bar: clock, chip, banner) | |
| `CODE/android/app/src/test/` | JUnit tests + golden JSON from Python (400 KB, never read) | `core/*Test.java` named after the class |
| `CODE/android/tools/` | fixture makers, `run_jvm_tests.sh`, settings export scripts | `make_task_fixtures.py`, `make_prompt_fixtures.py`, `make_chat_fixtures.py` |
| `ACTIVE_DOCS/reference/` | PARITY_TABLE (desktop tests vs Android twins), PARITY_MAP (every desktop control), SPEC_SCHEMA2_AND_DECISIONS, phases/A07-A21 | read only the part a card names |

## Hot files
`core/TaskOps.java` (35 KB, never cat), `core/PromptStore.java`, `core/ChatEngine.java`, `ui/MainActivity.java`, `KsmApp.java`, `app/build.gradle`, `AndroidManifest.xml`, `app/src/main/assets/prompt_templates.json` (generated).

## Conventions
- `core/` has no Android imports and uses Java 8 APIs only; Android classes stay thin and call `core/`.
- A Python twin wins on PY-reference features; differences on purpose are `KD-###` rows in `ECOSYSTEM/CONTRACT/KNOWN_DIVERGENCES.md`.
- One feature per session; JVM tests for every `core/` change; the owner's build and phone check the rest.
- Times UTC with `Z`; `updated_at` server clock; write only changed fields; `imp`/`urg` never go down.

## Not mapped yet
This map is a pointer to CODE_MAP; no method-level hints. PLAN/DETAIL/SYNC sessions add function-level hints to their cards.
