# KSM Android

> **Migrated 2026-11-08 to the pipeline template inside KSM_ECOSYSTEM.** Old terms: Type 1 session = WORK mode, Type 2 = DOC mode, Tier A notes = `ACTIVE_DOCS/sessions/`, Tier B docs = `ACTIVE_DOCS/`. `phases/Axx.md`, PARITY_MAP, PARITY_TABLE, SPEC_SCHEMA2 are in `ACTIVE_DOCS/reference/`. The Python code to follow is `PY/CODE` (read-only). Rules: `ACTIVE_DOCS/PROJECT_RULES.md`.

**Last updated:** 2026-11-07 20:00

## What this project does
A native Android (Java, classic Views) twin of the KSM Central Command desktop app: Eisenhower matrix of tasks, AI chat (Groq), strategy audit and image scan (Gemini), prompts editor, settings, all against the same Firebase Realtime Database as the desktop, signed in as the owner with email and password. The Python project `KSM_PROJECT_after_6C4` is the specification; its CODE folder is inside this project as `PY/CODE` (read-only).

## Current status
A0 to A20 done in code: Matrix, AI chat, strategy audit, image scan, Settings, PROMPTS editor, MOBILE SYNC, debug log, parity table, release setup. 398 JVM tests green; the Android classes from A8 on are not yet built with Gradle or tried on a phone. Next: the owner's first build, then A21 (real-device acceptance). See STATE.md, ROADMAP.md, CHANGELOG.md, PARITY_TABLE.md.

## Current architecture (high level)
Package `com.ksm.central.v2`, one module `app`. Each package mirrors a Python concern. Per-class list: `CODE_MAP.md` (generated; read it instead of the directories).
- `core/`: pure Java 8 APIs, no Android imports, JVM tested (time, keys, task operations, queue, overlay, escalation, Warp, chip, settings engine, JSON, prompt engine, chat/audit/scan engines, online-copy sync, settings and prompt stores, export).
- `cloud/`: Firebase (`CloudClient`, `AuthManager`, `FirebaseCloudStore`, `ConnectionTest`). `data/`: Android storage (settings store, Keystore codec, task cache, `TaskRepository`). `ui/`: fragments (Matrix, Chat, Strategy, Scan, Sync, Prompts, Settings, Debug). `util/`: `KLog`, `Themes`. The top bar (clock, chip, banner) is in `MainActivity`.
- Tests and golden files from Python: `CODE/android/app/src/test`, made by `CODE/android/tools/make_*_fixtures.py`.

## Setup / running
- Sandbox tests (no Gradle): `sh CODE/android/tools/run_jvm_tests.sh` (setup line in the script and in PROJECT_RULES).
- On the owner's PC: open `CODE/android` in Android Studio, `gradlew test`, Run. First time: put `google-services.json` values in via Settings > Import (never into the code). Details: `CODE/android/README.md`.
- Hand over: ONE master zip per session (`python3 tools/pack.py . --scope android` from the master root; never PASSIVE_DOCS, no secrets). The one-line prompt is in the master `PROMPT.txt`.
- Python slices: `python3 tools/make_pack_slice.py <spec> PY/CODE <out.md>` (master root); old per-phase packs are in `ARCHIVE/retired_packs/`.

## Where things live
- `CODE/android/`: source of truth (code wins over docs). `PY/CODE/`: the desktop code, read-only specification. `PACKS/`: verbatim Python slices per phase.
- `ACTIVE_DOCS/STATE.md`: read first (it is also the handoff). `ACTIVE_DOCS/TIER_A_session_notes/`: raw notes not yet folded.
- `ACTIVE_DOCS/`: README, CHANGELOG, ROADMAP, CODE_MAP, `phases/Axx.md`, `PARITY_MAP.md` (every desktop control and its phase), `PARITY_TABLE.md` (desktop tests against Android twins), `SPEC_SCHEMA2_AND_DECISIONS.md` (schema 2 facts, locked decisions D1 to D8).

## Contributing
See the master `START_HERE.md` and `ACTIVE_DOCS/PROJECT_RULES.md` before any change.
