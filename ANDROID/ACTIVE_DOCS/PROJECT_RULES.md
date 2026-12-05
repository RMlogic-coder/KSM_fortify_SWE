# Project rules (KSM Android): read every session, right after STATE.md

Last updated: 2026-11-08 20:30
Ported from the old rulebook section 7, its token rules and the old STATE. Owner-set; break one only if the user says so in the current message.

## Platform layer (what is different from a Python project)
**Verification levels.** Every "done" claim names the level it reached (same words as `ECOSYSTEM/FEATURES.md`):
- L1 coded: the code exists, nothing proved.
- L2 automated: JVM tests pass (`sh CODE/android/tools/run_jvm_tests.sh`; setup once per sandbox: `apt-get update && apt-get install -y openjdk-21-jdk-headless junit4 libandroid-json-org-java`; one class: `sh CODE/android/tools/run_jvm_tests.sh TaskOpsTest`). Covers `core/` only. Shared vectors count here once an Android runner exists.
- Compiled: the owner's Gradle build (`gradlew test`, `assembleDebug`) passed. The sandbox has no Android SDK, so Android classes (`cloud/`, `data/`, `ui/`, `util/`, layouts, manifest) are never compiled by an AI session.
- L3 owner-verified: the owner ran it on a phone. Never write L3 yourself.
Never claim the code works until the owner built and ran it. Say in the note what was verified (JVM tests) and what was not (Gradle, phone).

**Android-only gotchas** (JVM tests cannot catch them): Android regex rejects `UNICODE_CHARACTER_CLASS` (use `core/RegexFlags`); dialogs leak on rotation (`MainActivity` handles `configChanges`, `SettingsFragment` closes dialogs in `onDestroyView`); R8 can strip classes reached by name in the release build (add a keep rule starting with the class in the crash line); debug builds are not minified; `core/` uses Java 8 APIs only and no Android imports.

## Code rules
1. **Python is read-only here.** The desktop code is `PY/CODE` (never edit it, never run `migrate_v2.py`, never edit `database.rules.json`: the write boundary blocks it). Truth order: contract and shared vectors, then the reference implementation of that feature (`ECOSYSTEM/FEATURES.md` Ref), then docs. Where Python and a plan disagree on a PY-reference feature, follow Python and `PY/CODE/firebase/DATA_LAYOUT.md` and say so in the note.
2. **Ecosystem duty.** A task that changes behavior another platform must match writes a CHG (master START_HERE, "CHG procedure"). A difference on purpose gets a `KD-###` row. A card with a `CHG:` line implements another platform's change: when done, set your `SYNC.md` cell to `done@T###`.
3. No secrets in any file: no Groq or Gemini key, service account, Firebase export, keystore, `google-services.json` (use the `.example`). Firebase values come in at run time from the file picker (D007).
4. All stored times are UTC with `Z`; `updated_at` is the server clock; write only changed fields; `imp` and `urg` never go down; delete is a marker.
5. Pure logic goes in `core/` with JUnit tests and, where the desktop has the same logic, golden files made by a Python script from the real Python code: `python3 CODE/android/tools/make_<x>_fixtures.py PY/CODE <output>` (see each script's header for its arguments). A bug fix needs a test that fails on the old code. Android classes stay thin.
6. One feature per session, no "while I am here" changes. Library versions stay pinned.
7. **Size check first:** if a task reads more than about 1,300 Python lines or writes more than about 800 Java lines, say so and split it before coding. Extract Python slices with `python3 tools/make_pack_slice.py <spec> PY/CODE <out>` (master root).
8. Run `python3 tools/make_code_map.py` (from `ANDROID/`) at the end of a coding session so `ACTIVE_DOCS/CODE_MAP.md` stays true.

## Token rules (the point of this structure)
- Read `CODE_MAP.md` (generated, one line per class), not directories. Open a Java file only if the task edits or calls it; use `grep -n` / `sed -n a,bp` for a part of a big file (`TaskOps.java` is 35 KB: never `cat` it).
- Never `cat` or `view` test resource JSON (400 KB) or `tests/*.java` unless the task changes that test. Run them.
- Never read a whole Python file. Use a slice. Do not re-read a file you wrote this session; do not echo big files back.
- Big docs: read only the section a card names: `reference/PARITY_TABLE.md` (7 KB), `reference/PARITY_MAP.md`, `reference/SPEC_SCHEMA2_AND_DECISIONS.md`, `reference/phases/Axx.md` (one phase each), ROADMAP "Known open issues".

## Standing guardrails
- Do NOT run `migrate_v2.py`; do NOT edit `database.rules.json` or anything under `PY/` from this scope.
- The OLD Android app no longer works (accepted). Rules were published for schema 2; the Firebase project and owner id are in "Setup facts" below.
- Never claim a Groq/Gemini/Firebase network check without a real run.

## Documentation rules (DOC mode)
- Every doc in `ACTIVE_DOCS/` starts with `Last updated: YYYY-MM-DD HH:MM` (or `**Last updated:**`).
- CHANGELOG keeps the current phase group in full; older groups go to `ARCHIVE/retired_changelog_phases/` (the A0 to A6 full text is on the owner's PC only, not in the zip).
- Folded session notes move to `ARCHIVE/retired_sessions/`. No secrets in the zip.
- Old phase ids (A7 ... A20) stay as labels in history. New work uses task ids T### in QUEUE; name the phase in ROADMAP.

## Setup facts (not secrets; migrated from old STATE)
Firebase project `task-manager-d89cf`; one Email/Password owner user id `xrjnpc7fcCNxCKzqwdwXze94ds02`; new rules published; schema 2; 14 migrated tasks ("101" to "114"); the OLD Android app no longer works (accepted). Python spec: `SPEC_PYTHON/CODE` = `KSM_PROJECT_after_6C4` (707 tests pass on the owner's PC; its docs and personal data are left out).

## Superseded
Old rulebook section 6 (one zip via `tools/make_upload_zip.py`, `README_FIRST.txt`, `STARTER_PROMPTS.md`, `PASSIVE_DOCS` on the owner's PC) is replaced by the master one-zip rule: every session ends with one `KSM_ECOSYSTEM_v###.zip`. The old files are in `ARCHIVE/outdated_do_not_use/`. `SPEC_PYTHON/` and the per-phase Python packs are gone from the live tree (packs in `ARCHIVE/retired_packs/`); use `PY/CODE` and `tools/make_pack_slice.py`.
