# Roadmap (Android)

> **Migrated 2026-11-08 to the pipeline template inside KSM_ECOSYSTEM.** Old terms: Type 1 session = WORK mode, Type 2 = DOC mode, Tier A notes = `ACTIVE_DOCS/sessions/`, Tier B docs = `ACTIVE_DOCS/`. `phases/Axx.md`, PARITY_MAP, PARITY_TABLE, SPEC_SCHEMA2 are in `ACTIVE_DOCS/reference/`. The Python code to follow is `PY/CODE` (read-only). Rules: `ACTIVE_DOCS/PROJECT_RULES.md`.

**Last updated:** 2026-11-07 20:00

One phase = one chat = one feature = one owner check. Never start N+1 before N's check passes. Phase detail (build, upload, owner check, done-when) lives in `phases/Axx.md`, one file per phase, so a coding session reads only its own. Controls and their phases: `PARITY_MAP.md`. Schema 2 facts and locked decisions D1 to D8: `SPEC_SCHEMA2_AND_DECISIONS.md`.

## Completed phases (coded; owner builds and phone checks as listed in STATE.md)
- A0 Owner setup: DONE by the owner. A1 to A3 (skeleton, sign-in, core Java): DONE and run on the owner's PC and phone.
- A4 to A6 (Matrix, task writes, offline queue, escalation, Warp, chip): coded; A5 installed on the phone; A6 owner check pending.
- A7 to A20: coded, JVM-tested (398 tests), NOT yet built with Gradle or run on a phone: A7 prompt engine, A8 config listener and shared settings read, A9 chat, A10 chat records, A11 audit, A12 scan, A13 Settings screen, A14 shared settings write, A15 import/backup/restore, A16 to A18 PROMPTS (view, editor, versions and conflicts), A19 top bar, MOBILE SYNC and debug log, A20 parity table and release setup. Detail: CHANGELOG.md, `phases/Axx.md`, `PARITY_TABLE.md`.

## Up next
- [ ] Owner's first Gradle build: `gradlew test` (398), `assembleDebug`, fix compile errors in a fix session (send the error text), `assembleRelease` with your keystore.
- [ ] A21 Real-device acceptance and parity sign-off | `phases/A21.md` | S1 to S7 on real devices, every "done*" row of `PARITY_TABLE.md`; failures become fix sessions, not new phases. A Type 2 session folds the notes at the end.

Rule for every phase: if it would read more than about 1,300 Python lines or write more than about 800 Java lines, split it as `N.1` before coding (the prompt engine A7/A8/A16 to A18 is the biggest port: `prompt_store.py` is 1,348 lines).

## Acceptance scenarios (S1 to S7; the phase that proves each)
S1 PC off, phone adds a task, it appears when the PC starts (A6). S2 two devices change different tasks: both kept (A5). S3 offline add arrives exactly once (A6). S4 two devices move one task: higher cell wins (A5). S5 a delete on the phone stays deleted (A6). S6 chat and audit from the phone with the PC off (A9 to A12). S7 non-owner and unsigned clients are denied (A2). Extra: a prompt saved on phone and desktop at once gives the conflict choice (A18).

## Risks not proven
No Android build runs in the AI sandbox (every Android class relies on the owner's build). The SDK's offline write/transaction behaviour is not yet recorded on a real phone (A6 owner check step 7). A Java operation sequence outside the recorded traces is covered only by the emulator run on the owner's PC and phone checks. Phone limits that stay: no capture of other apps' screens (Scan takes an image); sync only while the app is open; no background push (Spark plan); secrets on the phone are Keystore-encrypted but revealable by anyone who unlocks the phone, as on the desktop.

## Ideas / not yet scheduled
- Done/Reopen screen (when the desktop gets one). 

## Known open issues (migrated from old STATE)
Full text of the old STATE section, 2026-11-07/08, unchanged:

- Phone chat (2026-11-08): the model wrote "task addtion initiated" but no validation ran. Likely cause: a non-breaking/odd space inside the phrase (Python tests plain `phrase in reply.lower()`, so the desktop can miss it too). Android `ChatEngine.replyContainsTrigger` now treats any run of Unicode spaces as one space (deliberate difference from Python; test `triggerIsFoundEvenWithOddSpaces`; 399 tests). Not confirmed as the cause; if validation still does not run, send the chat screenshot. Related, same on desktop and phone: the one-time trigger rule means a follow-up like "Within 3 days" often gives no task; a concrete reply ("by tomorrow 8 pm") works.
- First phone run (2026-11-08): app runs, signs in, connects ("Synced"). Bug found: Android regex rejects `UNICODE_CHARACTER_CLASS`, so the shipped prompt templates failed to load (`PromptTemplates`, also `TaskParser`). Fixed with `core/RegexFlags` (flag used on the JVM, left out on Android, which is already Unicode-aware). Lesson: JVM tests cannot catch Android-only API limits; watch the Event log / Debug log for ERROR lines after each build.
- Phone log 2026-11-08 (first install): no crash. `WindowLeaked` from `SettingsFragment.edit` when the phone was rotated with the edit dialog open. Fixed: `MainActivity` now handles rotation itself (`configChanges` in the manifest, so dialogs and typed text survive) and `SettingsFragment` closes its dialogs in `onDestroyView`. Also noted, harmless: add `android:enableOnBackInvokedCallback="true"` later if back-gesture animation is wanted.
- A20 not built: `app/build.gradle` (R8 on, signing block), `proguard-rules.pro`, `AndroidManifest.xml` (text share), `MainActivity`, `ChatFragment`, `KsmApp`. R8 could remove or rename something the app reaches by name: if the release APK crashes where debug does not, add a keep rule (start with the class in the crash line). Debug builds are not minified.
- A19 not built or phone-tested; `SyncFragment`, `DebugFragment`, `MainActivity`, `KsmApp` changes and the layouts `fragment_sync.xml`, `fragment_debug.xml`, `activity_main.xml` could not be compiled in the sandbox: expect possible small compile errors on the first Gradle build. The toolbar chip/clock layout may need a size tweak on a real phone.
- A18 not built or phone-tested (conflict, offline queue, History); `PromptsFragment` has never been compiled (no Android SDK in the sandbox): expect possible small compile errors on the first Gradle build (A16 to A18 changes).
- A17 not built or phone-tested; `PromptsFragment` could not be compiled in the sandbox (no Android SDK): expect possible small compile errors on the first Gradle build.
- A16 not built or phone-tested (PROMPTS tab; Set in use reaching the desktop).
- A15 not built or phone-tested (Import .env dialog, Backup file save, Restore file pick).
- A14.1 and A14.2 not built or phone-tested (also: the notice banner, and a device entry with kind "android" in the console under `ksm/config/devices`): change the assistant name on the phone and check the desktop shows it; go offline, edit, reconnect, check it goes up; no key or LOCAL ONLY value in the console under `ksm/config`.
- Owner checks pending: `gradlew test` (expect 342), A10 phone check S6 part 1, A11 phone check S6 part 2 (audit on the phone with the PC off; desktop and console show it) (PC off, chat on the phone, desktop shows the session; Clear context, restart: memory resumes after the marker), A8 phone check (Debug > Prompt equals the desktop Preview), A9 phone check (see the A9 note), A12 phone check (scan a gallery image and a camera photo; the share sheet opens the tab; console `ksm/scans` record has text only), build and run; phone checks of A4, A5, A6 (checklists are in the owner's PC (not in the zip): retired_session_notes/SESSION_*_A4, A5, A6; ask the owner to paste the one needed). A6 step 7 (Debug log lines "Queue"/"CloudStore" after an offline add) is how the SDK's offline behaviour gets recorded: still open.
- Sync chip covers tasks only (`ChatSync.state()` and `RecordSync.state()` are ready (scans too); chat, audit, config join in A9 to A19; the config listener's state is only in the log for now). `ENABLE_FIREBASE` does not yet switch task sync off (A14). Done/Reopen buttons not built (the desktop has none). A forced send try while offline can block the background thread up to 15 s every 2 minutes.
- Do NOT run `migrate_v2.py`; do NOT edit `database.rules.json` or anything in SPEC_PYTHON from an Android session.

## Next options (old wording, migrated from old STATE)
1. **Documentation fold: DONE** (2026-11-07 20:00).
2. **Owner builds**: `gradlew test` (expect 398), `assembleDebug`, fix the small compile errors (send the error text to a Type 1 "fix a build error" session), then `assembleRelease` with your keystore (`keystore.properties`, see `app/build.gradle`).
3. **A21 acceptance on real devices** (S1 to S7, ROADMAP): walk every "done*" row of `PARITY_TABLE.md` and the pending phone checks below. Failures become fix sessions, not new phases.
**Owner attaches:** only the project zip. Return ONE zip via `tools/make_upload_zip.py`.
