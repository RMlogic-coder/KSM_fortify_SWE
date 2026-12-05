# KSM Android Documentation & Upgrade Rulebook

**Entry point. Any developer or AI assistant reads this FIRST, before code or any other doc.**

Purpose: keep every session small, cheap, and context-efficient by strictly separating "what to read" from "what to ignore", and by using a fixed procedure for new work. (Same system as the Python project `KSM_PROJECT`; Section 7 adds the Android-specific rules.)

## 1. Folder structure (do not deviate)
```
KSM_ANDROID_PROJECT/
├── README_FIRST.txt             <- the one-line prompt and the one-zip rule
├── RULEBOOK_DEVELOPER_GUIDE.md   <- this file
├── STARTER_PROMPTS.md            <- prompts for other jobs (fold, fix, split, audit)
├── CODE/android/                 <- the Android project (code wins over any doc)
├── SPEC_PYTHON/CODE/             <- the desktop (Python) code, READ-ONLY specification, always in the zip
├── PACKS/                        <- verbatim Python slices per phase (A07.spec + A07_PYTHON_PACK.md)
├── tools/                        <- make_python_pack.py, make_code_map.py, make_upload_zip.py
├── ACTIVE_DOCS/                  <- handed to every dev / AI session
│   ├── STATE.md                  <- current status, READ SECOND (max ~1 page)
│   ├── TIER_A_session_notes/     <- one short file per work session (unfolded only)
│   └── TIER_B_structural/        <- README, CHANGELOG, ROADMAP, CODE_MAP, phases/Axx.md, reference files
└── PASSIVE_DOCS/                 <- owner only, NEVER shared or uploaded
    ├── ARCHIVE_OUTDATED_DO_NOT_USE/   <- old guides and handoffs
    ├── retired_session_notes/         <- Tier A notes after being folded
    └── retired_changelog_phases/
```
**Hard rule:** PASSIVE_DOCS is never zipped, uploaded, or pasted into an AI session. If it appears in your context, do not read it and tell the user.

## 2. Naming convention
Session notes: `SESSION_<YYYY-MM-DD>_<HHMM>_<PHASE>.md` (e.g. `SESSION_2026-11-08_1015_A07.md`). STATE.md and every Tier B doc start with `Last updated: YYYY-MM-DD HH:MM`.

## 3. Two session types: pick one before starting

### TYPE 1: Coding session
Reads ONLY: `STATE.md`, then the files STATE.md lists under "Read for the next phase" (normally: `phases/Axx.md`, `CODE_MAP.md`, the phase's Python pack, and the few Java files the phase touches).
Must NOT read: old Tier A notes, the full CHANGELOG, `PARITY_MAP.md` or `SPEC_SCHEMA2_AND_DECISIONS.md` (unless STATE.md names them), test resource JSON, anything in PASSIVE_DOCS.
Produces, in order:
1. The code change, tested (JVM tests for `core/`; the owner's build for Android classes)
2. One new Tier A note (use TEMPLATE_SESSION_NOTE.md)
3. One new line in STATE.md's "Tier A notes not yet folded" list, and STATE.md's "Next planned work" and test counts updated
4. `python tools/make_code_map.py` (CODE_MAP stays true)
STOP. A coding session never edits README / CHANGELOG / ROADMAP. There is NO separate handoff file: STATE.md is the handoff.

### TYPE 2: Documentation session
Use when STATE.md lists un-folded Tier A notes (do it every 3 to 4 phases).
Reads ONLY: `STATE.md`, the listed un-folded notes, the Tier B docs being updated. Never reads code.
Produces:
1. Updated README / CHANGELOG / ROADMAP in consolidated prose (not copy-paste)
2. Each folded note moved to `PASSIVE_DOCS/retired_session_notes/` (give the owner the list of moves)
3. STATE.md updated: folded list cleared, timestamp bumped
Never writes or edits code.

## 4. Upgrade procedure: starting a new phase or feature
1. Scope it in ROADMAP.md first (named phase entry before any code); the detail goes in `phases/Axx.md`.
2. Size check (Section 7, rule 8) BEFORE coding; split first if over the target.
3. Update STATE.md: name the phase, list the files to read.
4. Run Type 1 sessions in order. Do not start N+1 until N's owner check passes.
5. Run a Type 2 session in batches.
6. If an earlier "done" claim was wrong: never silently rewrite it. Add a labeled correction note and keep the original claim visible.

## 5. Maintenance checklist (start of any Documentation session)
- [ ] STATE.md "not yet folded" list matches the real contents of TIER_A_session_notes/
- [ ] STATE.md still ~1 page; detail goes to Tier B with a pointer
- [ ] CHANGELOG holds only the current phase group in full; older entries move to retired_changelog_phases
- [ ] No secrets in the zip (keys, passwords, `google-services.json`, keystore, Firebase export)
- [ ] Hand over with `python tools/make_upload_zip.py` (never PASSIVE_DOCS)

## 6. What gets handed over: ONE zip, ONE line
The owner attaches ONE zip and pastes the one-line prompt from README_FIRST.txt. The zip holds everything the work needs: README_FIRST, RULEBOOK, STARTER_PROMPTS, CODE/android, SPEC_PYTHON, ACTIVE_DOCS, PACKS, tools. Never PASSIVE_DOCS (it stays on the owner's PC). No second file is ever needed.
The AI answers with ONE updated zip made by `python tools/make_upload_zip.py KSM_ANDROID_after_<PHASE>.zip`, which is the same set. That zip is the next chat's attachment.
AI assistant's first three actions, in order: (1) read this rulebook, (2) read STATE.md, (3) pick Type 1 or 2 (the one-line prompt means Type 1, the phase named in STATE.md) and follow only that section. Do not read every file "just to be safe".
**Using SPEC_PYTHON:** it is the specification; the Python code wins over every plan. Read-only: never edit it, never run `migrate_v2.py`. Never read a whole Python file: read the phase's pack (`PACKS/Axx_PYTHON_PACK.md`); if the pack is missing, make it first from the slices listed in the phase file (`python tools/make_python_pack.py PACKS/Axx.spec SPEC_PYTHON/CODE PACKS/Axx_PYTHON_PACK.md`) or use `grep -n` and `sed -n a,bp`. If the desktop code changes, the owner replaces SPEC_PYTHON/CODE and STATE.md says so.

## 7. Android-specific rules (from the Android guide, section 10, plus token rules)
1. The Python code (SPEC_PYTHON/CODE) wins over any plan. If they disagree, follow Python and `SPEC_PYTHON/CODE/firebase/DATA_LAYOUT.md`, and say so in the note. The Android session never edits SPEC_PYTHON.
2. Never edit `database.rules.json`, never run `migrate_v2.py`, never change a file in SPEC_PYTHON.
3. No secrets in any shared file: no Groq or Gemini key, service account, Firebase export, keystore, `google-services.json` (use the `.example`).
4. All stored times are UTC with `Z`; `updated_at` is the server clock; write only changed fields; `imp` and `urg` never go down; delete is a marker.
5. Pure logic goes in `core/` (Java 8 APIs only, no Android imports) with JUnit tests and, where the desktop has the same logic, golden files made by a Python script from the real Python code. A bug fix needs a test that fails on the old code. Android classes stay thin.
6. One feature per session, no "while I am here" changes. Library versions stay pinned.
7. Never claim the code works until the owner built and ran it. The note says what was verified (JVM tests) and what was not (Gradle, phone).
8. **Size check first:** if the phase reads more than about 1,300 Python lines or writes more than about 800 Java lines, say so and propose a split before coding.
9. **Test run (no Gradle in the sandbox):** once per sandbox `apt-get update && apt-get install -y openjdk-21-jdk-headless junit4 libandroid-json-org-java`, then `sh CODE/android/tools/run_jvm_tests.sh` (all) or `... TaskOpsTest` (one class). Do not rebuild a test runner or JUnit stand-ins.
10. **Token rules (the point of this structure):**
    - Read `CODE_MAP.md`, not directories. Open a Java file only if the phase edits it or calls it; use `grep -n` / `sed -n a,bp` for a part of a big file (`TaskOps.java` is 35 KB: never `cat` it).
    - Never `cat` or `view` test resource JSON (400 KB) or `tests/*.java` unless the phase changes that test. Run them.
    - Never read a whole Python file (SPEC_PYTHON is big: 1.3 MB). Use the phase pack. Write the NEXT phase's `PACKS/Axx.spec` and build its pack at the END of a phase, so the next chat starts with it ready. The spec lists exact slices (find them with `grep -n "def \|class "` on the Python file).
    - Do not re-read a file you already wrote this session; do not echo big files back.
    - One phase per chat. If room runs low, stop at a clean point, write the Tier A note and STATE.md, and say what is left.
