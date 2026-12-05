# Project rules (KSM): read every session, right after STATE.md

Last updated: 2026-11-09 10:05
Ported from the old rulebook (sections 4 to 7) and the old STATE "Facts to rely on". Owner-set; break one only if the user says so in the current message.

## Run and test
- Run: `cd CODE && python main.py` (pywebview desktop window; live Groq / Gemini / Firebase calls).
- Before finishing any coding task run BOTH suites: `cd CODE && python -m pytest -q` and `cd CODE/tests/ui && npm install && npm test` (needs Node.js).
- Only if `firebase/database.rules.json` changes: `cd CODE/firebase/rules_tests && npm install && npm test` (real emulator) or `npm run test:sim`.
- Without a desktop or API keys you can verify backend modules and parsers by tests only. Say so in the session note.
  Never claim GUI, live-API, Firebase-console or phone checks you did not run.

## Code rules
1. Never create or commit `CODE/.env` or `serviceAccountKey.json`. Only `CODE/.env.example` ships.
2. Keys and settings live in the per-user config folder and OS keychain (`app/settings_store.py`), not in the project. Tests must never touch them:
   `tests/conftest.py` sets `KSM_CONFIG_DIR` to a temp folder and `KSM_DISABLE_KEYRING=1` BEFORE `app` is imported. Keep that for every new test file.
3. A key must never appear in a log line, error text, UI answer or session note. Send secrets to the page only as the masked values from `SettingsStore.describe()`.
4. `TASK_TRIGGER_PHRASE = "task addtion initiated"` is misspelled on purpose. It is defined once in `app/prompt_templates.py` and must match the prompt files exactly. Never "fix" it in one place only.
5. `WebAPI` (`app/gui/web_api.py`) must have only public METHODS. pywebview exposes every public attribute of the `js_api` object, so a public `settings` or `store` once exposed hundreds of
   functions (including keychain access) and left every tab empty. Keep helper objects private (leading underscore). `test_only_the_api_methods_are_exposed_to_the_page` enforces it,
   but tests that call `WebAPI` directly cannot see this class of problem, so the owner's real-window check still matters.
6. `CODE/data/matrix_data_pro.json` is the owner's real OLD task data. Original rule: back it up before touching `data_store.py` and never put test data in it (tests use a temp file).
   Correction (since 6B-2): the app no longer reads or writes it; tasks live in Firebase. Keep it and `data/backups/matrix_data_pro.pre-6B3-*.json` as backups.

## Standing guardrails (from the old STATE of 2026-11-02; owner decisions; re-verify if old)
- `ksm/meta.schema` is 2 in the owner's Firebase. **Do NOT run `migrate_v2.py` again** (it prints `[ALREADY]`).
- **Do NOT publish the new rules in the Firebase console** and do not edit `database.rules.json` unless a task says so (not needed until web or Android work; may block the old phone app, accepted).
- Owner rule 2026-11-02: this is development, losing old local data is fine; Firebase is the one truth and the PC app is a client (no local-file mode).
- Unzip into a NEW empty folder every session (an overlay on an old folder once left a deleted test file and made 28 tests fail).
- Owner's SETTINGS: chat history and audits/scans uploads are ON and SAVED; "Keep tasks online" is gone.
- Chat, audit and scan TEXT (never the image) is uploaded to the owner's Firebase by default; scan text describes whatever was on screen. Each switch can be turned off in SETTINGS.
- Old keys exposed before Phase 1 must still be rotated at the providers (not done by any phase).

## Documentation rules (DOC mode)
- Every doc in `ACTIVE_DOCS/` starts with `Last updated: YYYY-MM-DD HH:MM`.
- CHANGELOG keeps only the current and previous phase in full; older phases move to `ARCHIVE/retired_changelog_phases/` (create the folder). Phase 4 was archived 2026-11-09; Phases 5 and 6 are the ones kept in full now.
- Folded session notes move to `ARCHIVE/retired_sessions/`. No secrets or company-only material in the zip.
- Old phase ids (6C-3, 5F3) stay as labels in history. New work uses task ids T### in QUEUE; name the phase in ROADMAP.

## Reading the big docs (token saver; never read these whole)
ROADMAP.md (~500 lines), CHANGELOG.md (~310), README.md (~210), `CODE/firebase/DATA_LAYOUT.md` (~280). Run `grep -n '^#' <file>` and read only the section you need:
- PLAN: ROADMAP "In progress / up next" and "Ideas / not yet scheduled"; README "Current architecture".
- WORK: the task card. DATA_LAYOUT "Phase 6 layout (v2)" only when touching Firebase paths, fields or rules.
- DOC: the newest CHANGELOG phase plus the notes. Skip Phases 1 to 4 in every doc unless a task names them.

## Superseded
Old rulebook section 6 (hand-over of three files: full zip, handoff zip, handoff note after each phase) is replaced by the single-zip pipeline: every session ends with one new zip (since 2026-11-08 the master `KSM_ECOSYSTEM_v###.zip`). See DECISIONS D010, D011.

## Ecosystem rules (PY lives under the KSM_ECOSYSTEM master since 2026-11-08)
- You are in scope `py`: write only inside `PY/` plus the shared control files named in the master START_HERE. Never edit `ANDROID/` or `WEB/`.
- **PY owns these contract artifacts** (`ECOSYSTEM/CONTRACT/INDEX.md`): `CODE/firebase/DATA_LAYOUT.md`, `CODE/firebase/database.rules.json`, `CODE/prompts/` and `app/prompt_templates.py` (incl. the trigger phrase), setting definitions in `app/settings_store.py`, task operation and escalation rules. Changing any of them, or any behavior another platform must match, REQUIRES a CHG record (`ECOSYSTEM/CHANGES/`) in the same session; the session note says `Contract impact: CHG-###` or `none`.
- PY is the reference platform for most features today (`ECOSYSTEM/FEATURES.md`, column Ref), not forever: if a feature's Ref is another platform, its slice of code is not authoritative for that feature.
- Tests of shared behavior: `python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py` (from the master root) must still pass or fail only with a known divergence.
- Old pipeline paths: `tools/validate.py`, `tools/pack.py`, `START_HERE.md`, `PROMPT.txt` are now at the master root, not in `PY/`. The secret-scan allowlist is `PY/validate_allow.txt`.
