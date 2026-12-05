# Changelog (Android)

> **Migrated 2026-11-08 to the pipeline template inside KSM_ECOSYSTEM.** Old terms: Type 1 session = WORK mode, Type 2 = DOC mode, Tier A notes = `ACTIVE_DOCS/sessions/`, Tier B docs = `ACTIVE_DOCS/`. `phases/Axx.md`, PARITY_MAP, PARITY_TABLE, SPEC_SCHEMA2 are in `ACTIVE_DOCS/reference/`. The Python code to follow is `PY/CODE` (read-only). Rules: `ACTIVE_DOCS/PROJECT_RULES.md`.

**Last updated:** 2026-11-07 20:00

Only the current phase group is kept in full. Older groups move to `the owner's PC (not in the zip): retired_changelog_phases/` with a one-line pointer left here.
**Older:** A0 to A6 (skeleton, Firebase sign-in, core Java, live Matrix, task writes, offline queue; 229 JVM tests): full text in `the owner's PC (not in the zip): retired_changelog_phases/CHANGELOG_A0_to_A6.md`. Raw notes: `the owner's PC (not in the zip): retired_session_notes/`.

## Android A7 to A20: prompts, AI, settings, sync screens, parity audit (CODED; owner build and phone checks pending)
Goal: every desktop feature on the phone, same Firebase, Python code as specification. 398 JVM tests green at A20 (229 after A6, 268 A7, 285 A8, 300 A9, 353 A13.2, 387 A18, 398 A19). Nothing from A8 on has been built with Gradle or run on a phone.

- **A7 prompt engine (pure Java).** `PromptTemplates`, `PromptAssembler`, `PromptBuilt`, `PromptContext`: the Java twin of `prompt_templates.py` and the prompt helpers of `prompt_store.py` (assemble, fill, wire check, `check_text`, `block_kind`, apply changes, build with fallback to the shipped default, token estimate). Shipped blocks come from `assets/prompt_templates.json`, made by `tools/make_prompt_fixtures.py` from the real Python; four golden default prompts and about 380 recorded cases match byte for byte. Lengths count code points as Python does.
- **A8 config listener, shared settings (read), seeding.** `ConfigListener` (one live listener on `ksm/config`, 30 s `kick()`), `ConfigSync`, `SharedSettings` (read side), `PromptStore` (read side), `KsmApp.assembledPrompt`; Debug > Prompt prints the exact prompt the phone would send (compare with the desktop Preview). Deliberate differences: no backoff timer (30 s kick), seeding skips Android-only settings.
- **A9 AI chat (Groq).** `ChatEngine` (chat pass, then the strict extraction pass on the trigger phrase), `TaskParser`, `ChatSession` (busy guard), `MatrixJson`, `GroqHttpClient`, `ChatFragment`. No phone bridge (the phone is the client). Matrix JSON field order not checked against Python `all_tasks()`.
- **A10 chat records.** `ChatSync` and `RecordKeys`: outbox, flush, Clear context marker, restart memory from the last marker; online only when "Keep chat history online" is on.
- **A11 strategy audit (Gemini).** `AuditEngine`, `AuditSession`, `GeminiHttpClient`, `StrategyFragment`; audits queued to `ksm/audits` through `RecordSync`.
- **A12 image scan.** `ScanEngine` (one retry on a transient error, as Python), `ScanSession`, `ImagePrep`/`ScanImage`, `ScanFragment`: image from gallery, camera or the share sheet; text-only record in `ksm/scans`. A phone cannot capture another app's screen.
- **A13 Settings screen.** A13.1 `ServiceTests`/`ServiceProbe` (the Test buttons, same sentences as the desktop). A13.2 `SettingsListModel` and `SettingsFragment` (groups, filter, secret reveal, restart notice, history, storage line).
- **A14 shared and per-device settings (write).** `SharedSettings` write side (queue, flush, conflict notices, persisted offline edits), `register`, retry hook with growing pause, notices banner on Settings; the phone appears under `ksm/config/devices` with kind "android".
- **A15 import, backup, restore.** `SettingsPorter`: import `.env` text, backup (non-secret values only; keys never exported) and restore. No `FIREBASE_SERVICE_ACCOUNT_PATH`, no legacy folder.
- **A16 to A18 PROMPTS.** A16 list, preview, status, set in use (`PromptStore`, `PromptsFragment`). A17 validate, save, save as new, reset, delete, new block ids, editor. A18 offline queue (several saves of one prompt go up as one version), flush, conflict detection (Keep mine / Take theirs), History and Restore, pruning by `PROMPT_VERSIONS_KEEP`.
- **A19 top bar, MOBILE SYNC, debug log.** `CloudExport` (EXPORT CLOUD DATA, keys removed), `SyncSummary` (the chip and panel answer); SYNC NOW, event log, Auto-scroll, log file name, Share log; clock, chip and notices banner in the top bar.
- **A20 parity audit and release setup.** `PARITY_TABLE.md` (no open row); sync errors scrubbed of keys; shared text opens CHAT; R8 and release signing from `keystore.properties`; version 2.0.0-a20; no extra AI backoff (Python has none).

**Differences from Python, on purpose (this group):** no mobile bridge; seeding skips Android-only settings; reconnect by a 30 s kick; export saved through a file picker; backup is compact JSON; scans from an image, not a screen capture; shared text goes to the CHAT box (not sent); a refused rule write is final.
**Open (owner):** `gradlew test` (expect 398), the first Gradle build (small compile errors likely in the Android classes of A8 to A20, `PromptsFragment` above all), `assembleRelease` and R8 behaviour, the phone checks in STATE.md.
**Folded from (retired to the owner's PC (not in the zip): retired_session_notes/):** the sixteen notes SESSION_2026-11-07_1500_A07 to _1900_A20 (A7 to A20, with A13.1, A13.2, A14.1, A14.2).
