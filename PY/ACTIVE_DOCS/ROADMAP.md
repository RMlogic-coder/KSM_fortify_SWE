# Roadmap

**Last updated:** 2026-11-09 18:25

> **Migrated 2026-11-08 to pipeline template v001.** Old terms: Type 1 session = WORK mode, Type 2 session = DOC mode, Tier A notes = `ACTIVE_DOCS/sessions/`, Tier B docs = `ACTIVE_DOCS/` (this file), PASSIVE_DOCS = `ARCHIVE/`, RULEBOOK = `START_HERE.md` + `ACTIVE_DOCS/PROJECT_RULES.md`. History below is unchanged and still uses the old terms.


## Completed phases
### Phase 1: Baseline, project as received COMPLETE
Imported unchanged and documented. Detail in CHANGELOG.md.

### Phase 2: Reliability and hygiene upgrade COMPLETE (automated checks; manual checks outstanding)
Data-file protection, visible Firebase errors with a message queue, clean configurable prompts, a
forgiving task parser, a calmer UI, and the first test suite. Sub-sessions 2A to 2E all done. Detail in
CHANGELOG.md.

### Phase 3: Settings tab and common key storage COMPLETE (automated checks; manual checks outstanding)
Owner goal: one common place for keys and settings that survives upgrades, editable, deletable and
testable from the GUI. Decisions taken with the owner: config folder plus OS keychain; `.env` kept as
fallback and one-time import; Firebase file copied into the config folder; keys masked in the page;
Test buttons for Groq, Gemini and Firebase. All sub-sessions done (detail in CHANGELOG.md):
- [x] 3A `settings_store.py`: folder, keychain, order of winners, history. Check: store tests pass
- [x] 3B live `config.reload()`, client refresh, log redaction. Check: 72 earlier tests still pass
- [x] 3C `WebAPI.settings_*`. Check: API tests pass, no full key in any answer
- [x] 3D SETTINGS tab. Check: UI tests pass, screenshots in four themes
- [x] 3E Test buttons. Check: fake-client tests pass
- [x] 3F documentation fold (this entry, STATE, README, CHANGELOG)
- [x] 3G fix: `WebAPI` helper attributes made private after the real window showed empty tabs (see the CHANGELOG correction)

### Phase 4: Online sync with Firebase COMPLETE (automated checks and the owner's real-window check; some manual checks outstanding)
Owner goal: the app stays the owner's personal project but its data (tasks, chat history, audits, screen
scan answers) is also kept online in the owner's own Firebase Realtime Database, so it is not lost with
the machine and can be read from anywhere later. Today the machine keeps: tasks (`data/matrix_data_pro.json`),
settings and the change log (config folder), API keys (OS keychain or owner-only file), the Firebase key file
(config folder `firebase/`), the debug log (`logs/ksm.log`, 3 x 1 MB) and the theme (page `localStorage`).
Chat, audits, screen scans and the Mobile Sync log exist in memory only and vanish when the app closes.

**Decisions already taken (change only with the owner):**
- Offline first. The local JSON file stays the working copy and the app must run fully with no internet or
  with sync switched off. Firebase is a second copy that catches up when it can; a Firebase failure never
  blocks or loses a local change.
  **Changed from Phase 6 (owner decision 2026-10-28, deferred):** Firebase becomes the one source of truth and the local file only a
  cache and backup. The app must still open and show the last known tasks with no internet.
- Single writer for tasks: only the desktop app creates, changes and deletes tasks. The phone sends
  messages in through the existing `incoming_tasks` path and reads results. This avoids two devices
  creating the same task id while offline. Two-way phone editing is parked for a later phase.
  **Superseded from Phase 6 (owner decision 2026-10-28, deferred):** several clients may write tasks directly; see Phase 6. This rule applied to Phase 4, describes the code today and stays true until 6B changes it.
- Never uploaded: API keys, the service account file, the debug log, screenshots, the time-warp offset
  (`master_offset` is a local testing tool).
- Each kind of data has its own switch in SETTINGS, so the owner decides what goes online: tasks, chat
  history, audits and scans. Chat upload is a setting (owner decision, 2026-10-27); it starts OFF and the
  owner turns it on when ready. It can be turned off again at any time and then nothing more is sent.
- The existing `incoming_tasks` and `ai_responses` paths keep working exactly as today, so the current
  phone app is not broken.
- Text sent to the cloud passes through `redact_text` first, so a key pasted into a chat is never stored.

**Cloud layout (RTDB, under one root `ksm/`, objects keyed by id, no arrays):**
`ksm/tasks/<id>` (task fields plus `updated_at_ms` and `deleted` flag so a delete reaches the cloud),
`ksm/chats/<session_id>/<msg_id>` (role, text, time), `ksm/audits/<time_key>`, `ksm/scans/<time_key>`
(question, answer text, monitor, time; no image), `ksm/meta` (schema version, last upload time).

**Security:** security rules live in a shipped file `CODE/firebase/database.rules.json` (no secrets) that
allows read and write only to the owner's Firebase Authentication user id, and denies everything else. The
desktop uses the service account (full access), so rules matter for the phone or web viewer. The owner
pastes the file into the Firebase console once.

**Known limits to tell the owner:** the free Spark plan has no automatic RTDB backups, so the local JSON
and an "Export cloud data to a file" button are the backup; the desktop app must be running for phone
messages to be processed; chat and scan text is private data stored on Google's servers.

**Sub-sessions (each fits one coding session; do not start N+1 before N's check passes):**
- [x] 4A Design lock. Add `firebase/database.rules.json`, a short data-layout doc (done as `firebase/DATA_LAYOUT.md`, README points to it), and the new
  settings (`SYNC_TASKS`, `SYNC_CHAT`, `SYNC_AUDITS_SCANS`, all `bool`, default false) in
  `settings_store.py`. Check: settings tests pass; rules file is valid JSON; no existing test changes.
- [x] 4B Sync core, no UI. New `app/cloud_sync.py`: one shared Firebase app helper (the bridge and sync must
  not both call `initialize_app`), a `CloudStore` interface with a fake for tests, an outbox file in the
  config folder for changes made offline, last-write-wins per task, delete markers. Check: fake-cloud
  tests for offline queue, reconnect flush, conflict, delete, and "cloud down never raises into the UI".
- [x] 4C Task sync and first upload. Wire `TaskStore` changes to the sync engine; pull on start; one-time
  upload of the existing tasks, idempotent, preceded by an automatic backup of `matrix_data_pro.json`
  (RULEBOOK section 7). Check: all earlier tests still pass (184 at that point; the first draft said 145); the data file is byte-identical through
  the tests; running the migration twice changes nothing.
- [x] 4D Chat history (done: last 20 messages loaded, `session_history` capped at 60 lines). Save each chat message (redacted) per session; on start, load the last N messages so
  the AI remembers across sessions; cap `session_history` (also closes an old idea below). Check: tests
  for redaction, the cap, reload order, and sync switched off means nothing is sent.
- [x] 4E Audit and screen scan history (done: `app/record_sync.py`; each finished audit and scan answer is saved with its
  question and time under `ksm/audits/` and `ksm/scans/`; never the image or the task matrix; failed runs are not saved).
  Check passed: fake-cloud tests; no image bytes are ever sent.
- [x] 4F UI (done 2026-10-28: 4F-1 to 4F-5 all ticked). Sync status chip (Synced, Pending N, Offline, Off), the three
  switches in SETTINGS, on the Mobile Sync tab: last sync time, Sync now, Export cloud data. Check passed: new UI tests;
  four themes checked in headless Chromium; `WebAPI` gained only methods, never public attributes (RULEBOOK section 7).
  4F was split on 2026-10-27 (scoping session) because one session exceeded the AI usage limit. Sub-sessions:
  - [x] 4F-1 Backend status and actions, no UI. `WebAPI.get_sync_status`, `sync_now`, `export_cloud_data` (methods only);
    `SyncEngine.export_all`; `sync_now` on chat and record sync. 19 new tests in `tests/test_sync_api.py`.
  - [x] 4F-2 Switches live, not restart-needed. The workers already read the three switches live, so the `restart=True`
    flag was wrong and was removed; one real gap fixed (turning `SYNC_TASKS` on now starts the first upload at once).
    Proof: 3 new tests fail on the old code.
  - [x] 4F-3 Sync status chip in the header, refreshed every 2 s from `get_sync_status`; theme variables only.
  - [x] 4F-4 MOBILE SYNC tab: ONLINE COPY panel with last sync time, Sync now, Export cloud data (shows the saved path) and a
    note that nothing is uploaded unless a switch is on. A failed call shows a message, never a crash.
  - [x] 4F-5 Themes and full run. Chip and panel checked in all four themes in headless Chromium; slate status colours
    darkened for contrast (one UI test added). Both suites pass: 289 Python, 32 UI.
- [x] 4G Real-world check by the owner (done 2026-10-28) and documentation fold. Result: on the owner's Windows machine the UI
  suite passed 32 of 32; the Python suite had one failure, a test-only line-ending problem (a byte comparison against `\n`
  while Windows writes `\r\n`), fixed in 4G-1 (one assertion in `tests/test_task_sync.py`, no app file touched); rerun:
  286 passed, 3 skipped on purpose, 0 failed. In the real window the header chip changed Off, Synced, Off; the MOBILE SYNC
  panel was correct and readable in the slate theme; the three switches act at once with no restart note; the Firebase
  console rules are not open test mode; tasks uploaded and are visible in the console; Sync now and Export cloud data work
  and the export file opens; no red errors in the terminal. Still not checked by hand: see STATE.md.
  - [x] 4G-1 Test fix for Windows line endings (test only).

### Phase 5: Shared configuration in Firebase: prompts and settings, desktop first COMPLETE, closed 2026-11-01 by the owner's decision (5A to 5F built; 5F3 fixes not yet retested on the PC; see 5F below). Scoped 2026-10-28, revised three times the same day
Owner goal: all configuration lives in the owner's own Firebase (every setting except the two API keys and the four settings needed to reach Firebase), so every client (the
desktop now; the web and Android apps and any API later) sees the same prompts and the same settings: one common
environment. The owner can view, edit, switch, reset or delete the prompt parts that do not affect the program, and edit
the settings, from the desktop first. The parts the program depends on stay fixed until the program is upgraded.
It must stay fast and must keep working with no internet. Today the prompts are three files in `prompts/`
(`general_helper.txt`, `task_translation_prompt.txt`, `screen_analyzer.txt`), the strategy audit prompt is hard-coded in
`strategy_officer.py` (`ANALYSIS_PROMPT`), `screen_analyzer.py` has a hard-coded `FALLBACK_PROMPT`, and all settings are
local (`settings.json` plus the keychain). The owner decided on 2026-10-28 to finish the desktop project first; the web and
Android apps (several devices writing tasks) are Phase 6, deferred.

**Owner decisions (2026-10-28, change only with the owner):**
- ALL settings go to Firebase. Two kinds cannot, and the plan keeps them out on purpose: the four settings the app needs
  before it can reach Firebase (`ENABLE_FIREBASE`, `FIREBASE_DATABASE_URL`, `FIREBASE_SERVICE_ACCOUNT_PATH`, and the new
  `SYNC_SETTINGS`, the gate for this layer, which cannot sit inside what it controls), and the two API keys (see "Open for
  the owner", item 2).
- "Keep prompts online" (`SYNC_PROMPTS`) and "Keep settings online" (`SYNC_SETTINGS`) are ON by default. With no Firebase
  configured they do nothing and raise no error (the status says "no Firebase").
- The upload switches (`SYNC_TASKS`, `SYNC_CHAT`, `SYNC_AUDITS_SCANS`, `SYNC_PROMPTS`) become COMMON: one value for every
  client, so the environment behaves the same everywhere (turning one off turns it off for all).
- Prompt versions kept per prompt: 30, as the setting `PROMPT_VERSIONS_KEEP` (whole number, 5 to 200), one value for all.
- User name and profile text go to the owner's own private Firebase (owner-only rules).

**Settings scopes (new field `scope` on every `SettingDef`; every setting has exactly one):**
| Scope | Where it is stored | Settings |
|---|---|---|
| COMMON | Firebase, one value for all clients: `ksm/config/settings/<KEY>` | `ASSISTANT_NAME`, `USER_NAME`, `USER_PROFILE`, `GROQ_MODEL_ID`, `GEMINI_MODEL_ID`, `SCREEN_MODEL_ID`, `SYNC_TASKS`, `SYNC_CHAT`, `SYNC_AUDITS_SCANS`, `SYNC_PROMPTS` (new), `PROMPT_VERSIONS_KEEP` (new) |
| PER-DEVICE | Firebase, one value per device: `ksm/config/devices/<deviceId>/settings/<KEY>` | `SCREEN_MAX_WIDTH`, `SCREEN_JPEG_QUALITY`, `SCREEN_HIDE_DELAY` (this PC's screen), `DATA_FILE_NAME`, `LOG_LEVEL`, `DEBUG_UI`, `THEME` (new; today it is only in the browser storage) |
| LOCAL ONLY | This device only; cannot be in Firebase | `ENABLE_FIREBASE`, `FIREBASE_DATABASE_URL`, `FIREBASE_SERVICE_ACCOUNT_PATH` (needed to reach Firebase), `SYNC_SETTINGS` (new, the gate), and the device id |
| SECRET | Never in Firebase (open question 2) | `GROQ_API_KEY`, `GEMINI_API_KEY` |
A secret kind is always scope SECRET. Some values only make sense for one machine (screen size, log detail); they are still
in Firebase under that device's id, so they can be seen and edited from any client, but they do not change other devices.
The Firebase rules list the keys by name for each scope, so a LOCAL ONLY or SECRET key can never be stored there, even by a
buggy client.

**How settings in Firebase work:**
- Each installation makes a random device id the first time (file `device.json` in the config folder, with a friendly name
  that defaults to the computer's name and can be changed) and registers at `ksm/config/devices/<deviceId>` with `name`,
  `kind` ("desktop") and `last_seen` (server clock, set at start-up).
- Every setting is stored as `{value, updated_at, updated_by}`.
- The order of winners stays (environment variable, saved value, old `.env`, default). The "saved value" is kept in step
  with Firebase: a change that arrives from Firebase updates it, so it is also the offline copy. An environment variable
  still wins on that device, is never uploaded, and the Settings tab says "set by environment".
- Editing a setting in the Settings tab saves it locally at once and sends it to Firebase (through the outbox when
  offline). The send is a transaction that checks the `updated_at` this device last saw; if another client changed it
  meanwhile, the other value wins and the Settings tab shows a notice.
- It applies live through `config.reload()`; only `DATA_FILE_NAME` and `DEBUG_UI` need a restart, and the app says so as today.
- First sync: values are copied up only for keys missing in Firebase (this device's own values go under its device id);
  existing Firebase values are never overwritten by a seed. When Firebase already has a value that differs from this
  device's saved one, Firebase wins; the settings backup the store already makes protects the old local value.
- The theme moves from the browser storage to the per-device setting `THEME`.
- The Settings tab shows a badge on every setting: Common, This device (in Firebase), Local only or Secret. The owner can
  also edit the values in the Firebase console.

**Prompts: lock the wire, edit the rest.** A prompt is built from a TEMPLATE in the code: an ordered list of blocks, each
LOCKED or EDITABLE.
- LOCKED (as little as possible): only words the program searches for or reads, the format the parser reads, and short
  descriptions of the data the program sends. The text ships with the program, is shown read-only, changes only with a
  program upgrade, and is NEVER stored in Firebase, so no client can edit or delete it.
- EDITABLE: everything else, such as persona, behaviour, tone, language, duplicate handling, the 1-to-3 wording in chat,
  how much to trust the owner, the importance and urgency rules, audit mission and tone. Stored in Firebase; the shipped
  text is the default.
- Placeholders filled by the program: `{USER_NAME}`, `{ASSISTANT_NAME}`, `{USER_PROFILE}` and the new `{TRIGGER_PHRASE}`
  (the code constant `TASK_TRIGGER_PHRASE`). Editable text talks about the trigger through the placeholder, so it never
  holds the literal phrase and a change of the phrase in the code reaches every prompt. `{FULL_SESSION_CONTEXT}` is left as
  written.
- The default prompt (every block at its shipped text, placeholders filled) equals today's prompt word for word, because
  the blocks keep today's order, so nothing changes for the AI until the owner edits something.
- Share of the default text that is editable (measured on today's files): chat about 70%, task extraction about 54% (the
  rest is mostly the output format), audit about 85%, screen scan 100%.
- What is locked, and why (the full block tables are in `firebase/DATA_LAYOUT.md`):
  - `chat`: the trigger rule (use the phrase only for a brand-new goal) and the confirmation line that ends with the
    phrase, because the program looks for that phrase in the reply;
  - `task_extraction`: the input-context labels the code sends, the duplicate reply (`parse_tasks` drops any text that
    contains `DUPLICATE_DETECTED`), the whole-number line, and the strict output format the parser reads;
  - `audit`: the description of the data sent;
  - `screen_scan`: nothing (its answer is shown as text and not parsed).
- Each role has an editable `extra` block (empty at first) just before the last locked block, so the locked wire text is
  read last. The owner may add own blocks there (title, text, order, on or off). A block can be switched off without
  deleting it.
- Guard rules for editable text, checked on save and again at use: it may not contain the literal trigger phrase nor, for
  `task_extraction`, `DUPLICATE_DETECTED` or the output label lines (the model could echo them: a false task, or a
  dropped one); at most 4000 characters per block and 20000 in total; no saved API key text; unknown `{TOKEN}`s are a
  warning. A block that fails is ignored and its shipped text is used, with a visible warning. A Firebase block that has
  the name of a locked block is ignored with a warning.
- Self-check of the assembled text: before use the program checks that the wire is present (`chat`: the literal trigger
  phrase; `task_extraction`: `DUPLICATE_DETECTED` and the five labels the parser reads). If not, the shipped default for
  that role is used and a warning is shown. This also protects against a template bug after a program upgrade.
- Offline order of winners per block: (1) the active prompt's block from Firebase, if valid; (2) the last good copy in the
  config folder (`prompts_cache.json`); (3) the shipped text.
- Several prompts per role are allowed (for example a strict and a casual chat prompt); `ksm/config/prompt_active/<role>`
  says which is used. The four built-in prompts cannot be deleted; "Reset block" and "Reset prompt" return the shipped
  text. A custom prompt can be deleted unless a role uses it.
- Every save makes a version (a copy of the editable blocks). The newest `PROMPT_VERSIONS_KEEP` (30) are kept; older ones
  are deleted by the client that saves. Restoring makes a new version. A save names the version it started from and is
  refused if the prompt changed meanwhile. A save made offline becomes the working copy at once and waits in the outbox;
  if the prompt changed elsewhere in the meantime it is not uploaded and the app offers "keep mine" or "take theirs".
- After a program upgrade the template may gain or change blocks. Each stored prompt records the `template_version` it was
  edited against; a new block uses its shipped text; a block that no longer exists is ignored with a warning.

**Speed and connectivity (design rules):**
1. An AI call never waits for the network. The final text per role is built once from an in-memory copy and rebuilt only
   when a block, the active choice or a placeholder value changes.
2. Start-up reads the local cache files first, so the app is ready at once; Firebase is read in a background thread and
   the UI is never blocked.
3. One live listener on `ksm/config` carries prompts, the active choice, the common settings and the device nodes together (small data). Old
   versions live in `ksm/config_versions`, which that listener does not download. One connection (the free plan allows 100).
4. Size: a prompt over about 6000 characters (about 1500 tokens) gets a soft warning, because the chat prompt is sent with
   every message; the preview shows the estimated tokens; the hard limit is 20000 characters.
5. A cloud failure never reaches the UI or blocks a local change; saves and settings changes reuse the Phase 4 outbox.
6. Automatic wire tests, run with every code change: the output-format example inside the default extraction prompt must
   give exactly one task when passed to `parse_tasks`; the default chat prompt must contain the trigger phrase. A later
   code change that alters the parser or the phrase without the template then fails a test.

**Sub-sessions (do not start N+1 before N's check passes; each fits one coding session):**
- [x] 5A Design lock (done 2026-10-29; 346 Python and 32 UI tests passed on the owner's PC). (1) Split the shipped prompts into blocks, locked or editable, WITHOUT changing the assembled
  default words (use `{TRIGGER_PHRASE}` in the shipped editable text); the split is in DATA_LAYOUT; the shipped file
  format and markers are the developer's choice. (2) Move the audit prompt out of `strategy_officer.py` into
  `prompts/strategy_audit.txt` (the old test that counts prompt files expects 3 and must become 4). (3) The templates and
  the wire checks as a small module (`app/prompt_templates.py`). (4) Add `scope` (COMMON, PER-DEVICE, LOCAL ONLY or SECRET) to every `SettingDef` as in the table, add `THEME`, the device id file and
  `SYNC_PROMPTS` (bool, default true), `SYNC_SETTINGS` (bool, default true) and `PROMPT_VERSIONS_KEEP` (int, 30, 5 to 200).
  (5) Extend `database.rules.json` for `ksm/config` and `ksm/config_versions` (shapes, size limits, the key lists for common and
  per-device settings, owner id check). Check: assembled default prompts equal the old files and the old audit constant apart from
  blank lines; the wire tests of rule 6 pass; a test that every setting has exactly one scope and that no SECRET or LOCAL ONLY
  key is in a rules list; rules file is valid JSON; existing settings and prompt tests pass.
- [x] 5B `app/prompt_store.py`, no UI (done 2026-10-30; 84 new tests; UI tests, live Firebase and the emulator not run in that session; see the notes under this list). List, read, save (version, concurrency check, guard rules), restore, reset block and
  prompt, delete, set active, seed, assemble, self-check, order of winners, config-folder cache, version pruning by
  `PROMPT_VERSIONS_KEEP`. One shared Firebase app (`firebase_app`), the `CloudStore` interface and its fake. Check:
  fake-cloud tests for: offline fallback; a block with the literal phrase is refused on save and ignored at use; a
  Firebase block named like a locked block is ignored; a prompt whose wire is missing falls back to the shipped default;
  seed never overwrites; delete refused for built-in and for an active prompt; pruning keeps exactly the set number;
  concurrent save refused; offline save kept and offered "keep mine / take theirs"; a key in the text is not uploaded;
  switch off sends and reads nothing; a new block after an upgrade uses its default; the prompt is built without any
  network call after the first load.
**What 5A and 5B built (folded 2026-10-30; the code wins over the plan text above where they differ):**
- 5A: `app/prompt_templates.py` holds the four role templates (ordered blocks, locked or editable, one insert point), the parser for
  the block files (markers `@@@ block <id> <editable|locked> [tight]` and `@@@ insert`), `assemble()`, `fill()` and `wire_problems()`.
  `TASK_TRIGGER_PHRASE` is defined there once. The audit prompt moved to `prompts/strategy_audit.txt`; the four prompt files use the
  block format and the assembled default equals the Phase 4 prompt word for word (pinned in `tests/fixtures/phase4_prompts/`), with one
  exception: the audit text sent to Gemini has two line breaks, not three, before `HERE IS MY CURRENT MATRIX DATA:`. Locked blocks:
  chat `trigger_rule`, `confirmation`; extraction `input_context`, `dedup_reply`, `categorization`, `output_format`; audit
  `data_description`; screen scan none. Plain-text prompt files are no longer accepted, so local edits to `prompts/*.txt` are replaced
  by the shipped files on upgrade. `SettingDef` has `scope` (COMMON 11, PER-DEVICE 7, LOCAL ONLY 4, SECRET 2) and `hidden`; four hidden
  settings were added (`SYNC_PROMPTS`, `SYNC_SETTINGS`, `PROMPT_VERSIONS_KEEP`, `THEME`); `device_identity()` makes `device.json`
  (id `d-` plus 8 hex digits, name defaults to the computer's name); `database.rules.json` has rules for `ksm/config` and
  `ksm/config_versions`. Nothing reads the new settings or the device id yet.
- 5B: `app/prompt_store.py` (`PromptStore`; list, read, save, save as new, restore, reset block and prompt, delete, set active,
  resolve conflict, seed, sync, build, preview, validate) and, in `cloud_sync.py`, `TransactionAbort`, `SERVER_TIME`, `transaction()` on
  both clouds and the fake `MemoryTreeCloud`. A save is a conditional write (version check inside a transaction), then a history entry,
  then pruning. Offline saves wait in the `pending` part of `prompts_cache.json`, not in the Phase 4 outbox (that outbox does plain
  writes only). Several offline saves of one prompt upload as one version. Reset writes the shipped text instead of deleting nodes.
  Seed creates a built-in prompt at version 0 and adds only missing blocks. `SYNC_PROMPTS` and `PROMPT_VERSIONS_KEEP` are read from the
  settings store directly. Nothing calls `PromptStore` yet; `apply_snapshot` is ready for the 5D listener.
- Still unproven for 5A and 5B: `FirebaseCloudStore.transaction` and the server clock inside a transaction (`{".sv": "timestamp"}`)
  were tested against fakes only (if refused, change `_wire_node` to a client time, one line); the rules file has not run against the
  emulator; `REPLACE_WITH_OWNER_UID` is still a placeholder; 7 tests failed in the 5B sandbox only because `pywebview`, `groq` and
  `google-genai` could not be installed there, so the owner should confirm a clean run on the PC (about 430 expected); the UI tests were
  not run after 5B (no file under `app/gui` changed).
**What 5C and 5D built (folded 2026-10-30; the code wins over the plan text above where they differ):**
- 5C: `app/shared_settings.py` (`SharedSettings`): paths `ksm/config/settings/<KEY>` and `ksm/config/devices/<id>/settings/<KEY>`, node
  `{value, updated_at, updated_by}`; 18 shareable keys, secret and local-only keys have no path; seed never overwrites and skips keys with a
  waiting edit or an environment override; `apply_snapshot(settings, devices)` applies valid values through `store.set` (Firebase wins when it
  differs; the store's `.bak` keeps the old value); edits queue in `shared_settings_state.json` and go up in a background thread with a
  per-key `updated_at` check, a losing edit gives a notice (`notices()`, `dismiss_notices()`); key-like values, values over 2000 characters and
  invalid values are never sent or accepted; `register()` writes name, kind, `last_seen`. `SettingsStore.value_ignoring_env()` added.
  Limits: a failed send is retried only at the next `sync()`, `flush()`, edit or start (5D's hub adds the timer); `register()` keeps the local
  device name; a setting deleted in the console is re-seeded from the local value.
- 5D: `listen` on both clouds, `TreeMirror`, `ListenHandle` in `cloud_sync.py`; `app/prompt_use.py` (`built`, `text`, `notes`) is the only way the AI
  modules reach the library, with a warning when cache or shipped text is used instead of the online one; `app/config_sync.py` (`ConfigSync`,
  `get_hub`, `start_config_sync`) owns the one listener on `ksm/config`, feeds `PromptStore.apply_snapshot` and `SharedSettings.apply_snapshot`
  only while their own switch is on, merges bursts, skips unchanged parts, retries with a growing pause, and calls `config.reload()` after a
  setting was applied. `main_window` starts it before the assistants and stops it in `finally`. `tests/conftest.py` resets the process-wide
  instances around every test. Ready for 5E and not yet shown anywhere: `ConfigSync.status()`, `prompt_use.notes()`, `SharedSettings.notices()`
  and `.overridden()`; `WebAPI` does not hold the hub, 5E decides how the page asks for it (methods only, RULEBOOK section 7).
- Still unproven for 5C and 5D: real Firebase `listen` (first event, reconnect, one connection on the free plan; if the SDK listener dies
  silently after a network loss, add a watchdog), real `transaction` with the server clock (if refused, use a client time for `updated_at` in
  `_send_one` and `seed`), the rules file against the emulator, `REPLACE_WITH_OWNER_UID`. Confirm these first in 5F or earlier.
- [x] 5C `app/shared_settings.py`, no UI (done 2026-10-30; 66 new tests, 496 Python and 32 UI passed; live Firebase and emulator not run; see the notes under this list). Connects `SettingsStore` to Firebase for COMMON and PER-DEVICE settings (device id, registry, `last_seen`): seed, live update of the
  saved value, per-key conflict check by `updated_at`, outbox, notice, environment override never uploaded. Check:
  fake-cloud tests with two devices; an offline edit that conflicts; SECRET and LOCAL ONLY keys never uploaded or read from
  Firebase even if present there; a first sync does not overwrite; switch off sends and reads nothing; settings
  tests of Phase 3 still pass (the keychain and `.env` behaviour must not change).
- [x] 5D (done 2026-10-30; 39 new tests, 535 Python and 32 UI passed; live Firebase listener and emulator not run; see the notes under this list) Wire the consumers and the live listener. `ai_assistant.chat`, `validate_and_extract`, `strategy_officer` and
  `screen_analyzer` get their text from `prompt_store`; the one listener on `ksm/config` feeds `prompt_store` and
  `shared_settings`; a change made elsewhere applies to the next AI call without a restart; a clear warning when a shipped
  or cached block is used instead of a Firebase one. Check: all earlier tests pass; an edited block and a changed shared
  setting reach the next call; a bad block from the cloud is ignored with a warning; start-up does not wait for the
  network (a test with a cloud that never answers).
- [x] 5E (done 2026-10-31; 25 new Python and 23 new UI tests, 560 and 55 passed; real window, live Firebase and emulator not run; see the notes under this list) `WebAPI.prompt_*` and settings methods (methods only, never public attributes: RULEBOOK section 7) and the screens.
  PROMPTS tab: for each prompt the blocks in order, locked ones grey with a lock and read-only, editable ones with a text
  box, an on/off switch and "reset block"; add your own block; live guard check; a preview of the final text with the
  placeholders filled in and the estimated tokens (uses no tokens from the AI); Save, Save as new, history with Restore,
  Reset or Delete, Set in use. SETTINGS tab: the badge (Common, This device, Local only, Secret) on every setting,
  the values of this device, the theme and the new switches. Check: API
  tests; jsdom UI tests; the four themes in headless Chromium; a failed call never shows a crash.
**What 5E built (folded 2026-10-31; the code wins over the plan text above where they differ):**
- `WebAPI` (methods only): `prompts_get`, `prompt_get`, `prompt_validate`, `prompt_preview`, `prompt_save(prompt_id, changes, base_version, note)`,
  `prompt_save_as_new`, `prompt_restore`, `prompt_history`, `prompt_reset_block`, `prompt_reset`, `prompt_delete`, `prompt_set_active`,
  `prompt_resolve_conflict(prompt_id, "mine"|"theirs")`, `prompt_new_block_id`, `config_status`, `config_dismiss_notices`, `get_theme`. The
  block changes travel as a JSON string `{block id: {text?, enabled?, title?, order?} | null}`. The prompt library, shared settings and hub are
  private optional constructor parts (default: the process-wide instances, looked up at call time). `settings_get` returns a `shared` block.
- Screens: PROMPTS tab and the SETTINGS additions as listed in CHANGELOG. `THEME` is the only setting still hidden; `SYNC_PROMPTS`,
  `SYNC_SETTINGS` and `PROMPT_VERSIONS_KEEP` are shown. "The values of this device" is the THIS DEVICE badge plus the device name and id line, not
  a separate list. No header chip for the shared configuration (status is on the PROMPTS tab and in the SHARED SETTINGS box). The PROMPTS status
  refreshes every 3 s only while the tab is open.
- Still open after 5E: the real window (pywebview, WebView2) has not shown these screens; real Firebase `listen` and `transaction`, the rules
  emulator and `REPLACE_WITH_OWNER_UID` as in the 5C and 5D note above. Left from 4F-5 and now fixed: slate `--text2` contrast.
- [x] 5F Real-world check by the owner and documentation fold (closed 2026-11-01). Owner ran the steps on the Windows PC (prompts and settings in the
  console, persona change, locked-phrase refusal, model name changed in the console, Wi-Fi off then on, Reset). Defects D-1 to D-6 found; 5F1 fixed
  D-1, D-2, D-5, D-6 (retested OK on the PC in 5F2); 5F3 fixed D-3 and D-4 (X ends the process, second copy refused, dead listener replaced, visible
  "Reconnecting"). **Carried forward, not done:** retest of 5F3 on the PC; Firebase rules emulator; `REPLACE_WITH_OWNER_UID`; UI test for the 2 s settings
  refresh. Details: CHANGELOG Phase 5 "5F" and STATE.md.

**Open for the owner:**
1. Review the refined locked/editable split in `firebase/DATA_LAYOUT.md` (the plan now locks much less than before).
2. API keys. The plan does NOT put the two API keys in Firebase: a rules mistake, or access to the owner's Google account or
   the Firebase console, would expose them (the keys exposed before Phase 1 are the reason for caution). If the owner wants
   them there anyway, the plan would add a separate SECRET-in-Firebase option with its own switch, default off, and a
   warning. Today each device keeps its keys in its own keychain, typed once per device.
3. Device names default to the computer's name. Is that fine?

### Phase 6 (narrowed scope 6A to 6C): Firebase as the one truth for the desktop app COMPLETE, closed 2026-11-02
Scoped 2026-10-28, started 2026-11-01, narrowed by the owner to 6A to 6C (a stable Python desktop app). Built and confirmed on the owner's PC with live Firebase:
- 6A design lock, rules and emulator tests (100 of 100 cases in the real Firebase emulator, 2026-11-01).
- 6B-1 task operation layer and offline queue; 6B-2 `TaskStore` as a cache of `ksm/tasks` fed by a live listener (text ids, history map, old whole-record upload deleted);
  6B-3 one-time migration run on the owner's Firebase (16 task nodes, schema 2; do NOT run it again); 6B-4 automatic escalation by rule 6 with `auto-24h`/`auto-1w` keys, Warp never writes.
- 6C-1 record shape (UTC `time` and `device`, key `<UTC stamp>-<deviceId>`); 6C-2 "Keep tasks online" removed; 6C-3 chat and audit/scan uploads default to on; 6C-4 owner check on the PC: all passed (707 Python passed and 4 skipped, 57 UI passed; chat, clear marker, audit, scan and restart checked in the console).
- Correction 2026-11-09: the line below saying the new rules are not published is out of date. The owner's live console rules equal the shipped v2 file (D018), so the v2 rules ARE live.
- Detail and results: CHANGELOG "Phase 6". The sub-session checklist below is ticked. Not proven: Wi-Fi drop tests, `auto-1w` live, the real emulator for the 6B and 6C writes; the new rules are not published in the console.
- Parked small items from this phase are in "Ideas / not yet scheduled" at the end. 6D to 6H stay DEFERRED until the owner reopens them.

## In progress / up next
### Phase 7: Done tab, work sessions, efficiency, editing (PY desktop only) PLANNED 2026-11-09; T002 to T009, T011 and T012 BUILT the same day (L2, screens proven by the jsdom suite only); T010 check and T013 migration session next
Owner request 2026-11-09 (all recommendations accepted): a separate DONE tab with every detail of a completed task (how and when created, the cell it was in at completion, days and hours worked, efficiency, history); a start/stop work timer per task (one task at a time); efficiency stored two ways (calculated, and the owner's own 5-step rating); editing of active tasks; and a Firebase design that can grow (new fields, later models) without a rules change and without breaking older apps.
Full design, data shapes, formulas and rules: `ACTIVE_DOCS/reference/PHASE7_DESIGN.md` (read the section a task names, not the whole file).
Key decisions: D014 (extension slots `tasks/<id>/ext/<module>`), D019 (compatibility contract, user-level `ksm/ext`), D015 (work-session rules), D016 (efficiency f1 and self rating), D017 (what is editable); ecosystem ED012.
Tasks (QUEUE has the order and waves): T002 rules (task `ext` and user-level `ksm/ext`) + contract + CHG-001; T003 generic ext layer; T004 Done/Reopen/Edit in TaskStore; T005 work-session engine; T006 efficiency math + completion glue; T007 WebAPI + shutdown hook; T011 compatibility proof (frozen old client, four-way matrix); T012 legacy migration tool; T008 Matrix tab UI; T009 DONE tab UI; T010 phase check and owner checklist; T013 legacy migration session with the owner (after T010).
Legacy migration (plan 2026-11-09, D020): old deleted tasks can be brought into the DONE tab by hand. The owner edits a plan file (which tasks, completed date with its source, cell, history, rating, note); a tool with dry run, backup, typed confirmation, verify and undo writes them as new done tasks `m-<old id>` (deleted ones; old nodes stay) or marks old active ones done in place. Export of 2026-11-09: 28 tasks, 19 deleted (11 real, 6 tests, 2 stubs), 9 active (3 old). Plan and procedure: `reference/LEGACY_MIGRATION.md`; pre-filled draft `reference/legacy_plan_draft.json`.
Compatibility (final plan 2026-11-09, ED013, D019): Firebase always holds the newest data and old clients keep working. Additive only; old attributes stay true and keep being written; new data in `tasks/<id>/ext/<module>` and user-level models in `ksm/ext/<module>`, both opened by ONE rules publish; rules only grow; derived data carries a copy of the legacy attribute it depends on (review vs `done_at`); whole-task rewrites keep unknown keys. Policy `ECOSYSTEM/CONTRACT/COMPATIBILITY.md`; design section 1b of PHASE7_DESIGN.
Open owner items: (1) DONE 2026-11-09: live console rules compared and equal to the shipped v2 file (see D018); T002 is built and its new rules file (`DELIVERABLES/T002_extension-slots/`) is waiting for the owner to publish it once, ideally after the real emulator test on the PC (never run for the `ext` scenarios); (2) the test baseline (707 passed, 4 skipped; UI 57) is from 2026-11-02 and has not been re-run in the pipeline; T003 records fresh counts.
Build status (2026-11-09, folded from the T003 to T005 notes): T003 generic ext layer (`app/task_ext.py`, `TaskOps.set_ext`, TaskStore views) done; T004 Done/Reopen/Edit/done_tasks in TaskStore done; T005 work-session engine `app/work_sessions.py` done (not wired). All L2. Next: T006 (efficiency math f1 and completion glue), then T007 and T011 (W5), T012 and T008 (W6). Open design point: manual work sessions are allowed on a done task (D022); the T006/T007 glue must refresh `review/math` after such an edit.
Build status (2026-11-09, folded from the T006, T007, T011 notes): T006 efficiency math f1 and the completion glue (`app/task_review.py`, vector `completion_efficiency.json`) done; T007 WebAPI methods (71 public now), 30 s ticker and `shutdown_work` hook before `store.stop()` done; T011 compatibility proof (frozen 6C-4 client replica, four-way matrix, vector `compat_matrix.json`, no bug found) done. All L2; the ticker, the shutdown hook and every new method are proven by tests only, not in a real window. Remaining: W6 T012 (legacy migration tool) and T008 (Matrix tab UI, both full cards), W7 T009 (stub: DETAIL it before the last W6 task ends, `validate.py` demands a full card for the lowest unfinished wave), W8 T010 (stub), W9 T013 (stub). The Phase 7 desktop is not usable before T008/T009 and the owner publishing the new rules once.
Build status (2026-11-09, folded from the T012, T008, T009 notes): T012 legacy migration tool (`migrate_legacy.py`, `app/legacy_migration.py`, 66 tests, in-memory cloud only), T008 Matrix tab screens (Start/Stop, Done + rating, Edit, Working bar, check-in, Estimate; UI 70) and T009 DONE tab (list, detail, rating, Reopen, session add/edit/delete, migrated label; UI 80) done; pytest 991 passed, 0 failed. All L2: no screen has been seen in a real window, the tool has never touched Firebase, the new rules are still unpublished. Remaining: W8 T010 (FULL card: automatic checks, FEATURES levels, owner checklist) and W9 T013 (stub: the migration run with the owner, after T010 and fresh rules/export).
Not in this phase (see Ideas): stats panel, filters/search on DONE, CSV export, completed history into the strategy audit, timers on several devices, Android and Web screens (each needs a SYNC plan after CHG-001).
Android impact: none expected (Android ignores unknown fields on read, writes partial updates, and its drag transaction copies the stored record so `ext` survives: code reading 2026-11-09, proven for Python by T011, for the phone by the T010 checklist; CHG-001 says so). Android can adopt the modules later through its own SYNC session.

### Phase 6 (continued): Multi-writer Firebase, web app and Android app (SCOPED 2026-10-28; STARTED 2026-11-01; 6A to 6C DONE and CLOSED 2026-11-02; 6D to 6H DEFERRED by the owner, nothing in progress)
**Owner decisions of 2026-11-01 (recorded in the 6A session note, folded here; they override the text below where they differ):**
- **Scope for now: 6A, 6B-1 to 6B-4 and 6C only** = a stable Python desktop app with Firebase as the one source of truth. The web app (6D to 6F),
  the Android app (6G), the final real-device check (6H) and retiring the old phone bridge are deferred. S1 and S6 (a second device) cannot be proven
  by the desktop alone; S2, S3, S4, S5 and S7 can.
- **Finishing a task adds a `done` state** (task is kept, shown greyed, can be reopened; fields `done`, `done_at`). A real delete stays a delete marker on
  every device. Assumed, not asked: a done task does not auto-escalate.
- **Chat history, audits and screen scans (text only, never the image) upload by default.** A switch the owner already set keeps its value; only
  switches never set become on. This changes Phase 4's "all off by default"; the code change was built in 6C-3 and confirmed on the owner's PC on 2026-11-02 (both switches were on and SAVED; the Firebase did not hold `false`). Original wording, kept visible: "the code change belongs to 6C and is NOT done yet."
- **Stored time is UTC, shown in local time.** This REPLACES design rule 8 below (India Standard Time). The 14 existing tasks hold India time (owner
  confirmed) and are converted once in 6B-3. Assumed, not asked: a stored time without `Z` is read as India time.
- The owner's user id is in `firebase/database.rules.json`. Publishing the rules may block the old phone app: accepted. The rules are NOT published
  in the Firebase console yet, and nothing needs it until the web or Android work.

**Owner decision (2026-10-28), replaces the earlier scope of this phase (apps sending commands to the desktop).** Firebase Realtime Database is the ONE source of
truth. The desktop app, the website and the Android app are equal clients: each reads and writes tasks directly. The
earlier plan (apps send commands to `ksm/commands`, the desktop applies them) is dropped, because with the PC off the
phone could only queue work, which is the access problem this phase exists to fix. The Phase 4 rule "single writer for
tasks" no longer holds from Phase 6 on (see the labeled note under Phase 4 decisions).

**Decisions (change only with the owner):**
- Sign-in with the owner's Google account (Firebase Authentication). Rules allow only the owner's user id. The Firebase
  web configuration (project id, web API key) is public by design; the rules are the protection. The web API key is
  restricted to the hosting domain in the Google Cloud console.
- Stay on the free Spark plan. No Cloud Functions, no server of our own.
- AI keys (Groq, Gemini) are held on each device and entered there once: OS keychain on the desktop, device storage in
  the Android app, browser storage on the website. They are NEVER stored in Firebase and NEVER shipped inside the
  hosted web files. AI chat and strategy audit run on the device that asks, so they work with the PC off. Their results
  are written to Firebase like any other record. Screen Scan stays desktop-only (it captures that PC's screen).
  Owner accepts that anyone with access to a device or browser profile could read the key stored there.
- One codebase for web and Android: an installable web app (PWA) on Firebase Hosting, wrapped as an APK (Capacitor)
  for personal use. Neither `CODE/web/` nor `CODE/android/` may contain keys or the service account file.
- The desktop keeps the service account (firebase-admin, bypasses rules). The web and Android clients use the
  Firebase client SDK signed in as the owner, so the rules apply to them.
- The local task file `data/matrix_data_pro.json` stays, but only as a cache and a backup. After migration it is never
  uploaded as a whole again (this prevents a stale desktop from bringing back a task deleted on the phone).
- Prompts and all settings except the API keys are already in Firebase by then (Phase 5, `ksm/config`), so every client behaves the same.

**How tasks stay correct with several writers (design rules, details in `firebase/DATA_LAYOUT.md`, "Phase 6 layout"):**
1. New task ids are Firebase push keys (unique even offline). The 14 existing tasks keep their numbers as text keys
   ("101" to "114"). The task `id` becomes text everywhere in the code, UI and tests.
2. A change writes only the fields it changes, never the whole task, so two devices editing different things both win.
3. `imp` and `urg` only go up (today's rule: a task can only move to a higher cell). A move is a transaction that
   stores the higher of the two values, and the rules file rejects any lower value. Concurrent moves therefore agree.
4. History is a map of entries, not an array. Each entry is `{at_ms, line}`; sort by `at_ms`. Automatic entries use a
   fixed key (`auto-24h`, `auto-1w`) so two devices writing it at once leave one line.
5. A delete is a marker (`deleted: true`), so it reaches every device and is never undone by an old copy.
6. Auto-escalation is computed by every client from `expected_at` and the real time, and saved with rule 3. While the
   desktop "Warp" (time-warp) tool is not zero, nothing is written to Firebase from the escalation.
7. `updated_at` comes from Firebase's server clock (`{".sv":"timestamp"}`), never from a device clock.
8. **Replaced 2026-11-01 (owner decision):** all stored date-times are UTC (ISO text ending in `Z`) and each device shows them in its own local
   time. The original rule, kept visible: "All stored date-times are the owner's wall-clock time (India Standard Time, Asia/Kolkata), read as such
   on every device whatever its own timezone." The 14 existing tasks hold India time and are converted once in 6B-3.
9. Offline: every client keeps a small queue of changes in the same operation format (add, move, delete, history,
   chat, audit, scan) and replays it when online. Replay is safe because operations are field-level and only go up.

**Acceptance scenarios for the whole phase (an end-to-end script the owner runs on real devices in 6H):**
- S1 PC off: phone adds a task; when the PC is switched on it appears without any action.
- S2 Phone and website change different tasks at the same moment: both changes are kept.
- S3 Phone offline adds a task; after reconnecting it arrives exactly once.
- S4 Two devices move the same task: the higher cell wins, never a downgrade.
- S5 Task deleted on the phone while the PC was off: after the PC starts it stays deleted.
- S6 AI chat and audit from the phone with the PC off: the answer is saved and visible on the other devices.
- S7 A signed-in user who is not the owner is denied everything; an unsigned client is denied everything.

**Sub-sessions (do not start N+1 before N's check passes; each fits one coding session):**
- [x] 6A Design lock, rules and emulator tests. DONE 2026-11-01 (built 14:00; real emulator run passed on the owner's PC the same day, see CHANGELOG).
  Write the v2 layout into `firebase/DATA_LAYOUT.md` as built (the planned
  layout is already described there), extend `database.rules.json` (new task shape, only-up `imp`/`urg`, `device` field on chat, audit and scan records, owner id check), add a Firebase emulator rules test.
  Check: emulator tests show owner allowed, other user denied, unsigned denied, a lower `urg` rejected, a malformed
  task rejected. Result: 100 of 100 cases pass in the real Firebase Database emulator (v4.11.2). The question of where the old phone app's source is
  became moot: the old phone app is out of scope.
- [x] 6B Desktop core, split because it is the biggest part. DONE 2026-11-02 (all four sub-sessions built and confirmed on the owner's PC and live Firebase):
  - [x] 6B-1 Operation layer `app/cloud_tasks.py` (add, move by transaction, delete, append history, field set) against
    the existing `CloudStore` interface, `MemoryCloud` fake extended with transactions, and the operation queue.
    Check: tests with two fake clients writing at once (S2, S4), queue replay (S3), cloud down never raises into the UI.
  - [x] 6B-2 `TaskStore` becomes a cache fed by a live listener on `ksm/tasks`; text ids; history map; GUI, `web_api`
    and `app.js` updated; the old whole-record upload is removed. Check: earlier tests updated and passing, UI tests
    pass, S5 (stale cache never resurrects a deleted task) proven by a test.
  - [x] 6B-3 One-time migration of the local tasks and of the Phase 4 cloud records (`updated_at_ms`, history array)
    to v2, after an automatic backup of `matrix_data_pro.json` (RULEBOOK section 7); `ksm/meta.schema` set to 2 last;
    legacy history keys fixed (`L000`, `L001`, ...) so running it twice changes nothing. Check: 14 tasks and every
    history line preserved; second run changes nothing.
  - [x] 6B-4 Auto-escalation computed and saved by rule 6; Warp never writes. Check: tests incl. two clients bumping
    at once leave one history line.
- [x] 6C Shared records (prompts and settings were done in Phase 5). DONE 2026-11-02 (6C-1 to 6C-3 built, 6C-4 owner check passed on the PC). **Split on 2026-11-02 into 6C-1 to 6C-3 (coding) and 6C-4 (owner check), because one coding session was too long.**
  Original 6C text, kept visible: "Shared records (prompts and settings were done in Phase 5); chat sessions are per device (`<time>-<device>`); audit and scan records carry `device`. The "Keep tasks online" switch is removed (tasks are always online); the chat and audit/scan switches stay. Check: tests with the fake cloud."
  Why this order: 6C-1 fixes the record shape first, so nothing goes online with the old shape; 6C-3 (default on) comes last for the same reason. The layout and the rules are already locked in `firebase/DATA_LAYOUT.md` ("Phase 6 layout") and `firebase/database.rules.json` (6A); 6C builds the code that matches them. Do NOT edit the rules file in any 6C step.
  - [x] 6C-1 Record shape: UTC times and the `device` field.
    Files: `app/cloud_sync.py` (new helpers for the UTC stamp key and UTC ISO time; `fetch_recent_chat` reads the new session keys), `app/chat_sync.py`, `app/record_sync.py`; tests `tests/test_chat_sync.py`, `tests/test_record_sync.py`, `tests/test_cloud_sync.py`, plus one test that passes every new record through the local copy of the Phase 6 rules (`RulesCloud`, the same way `tests/test_auto_escalation.py` does).
    Build: chat session key `<UTC yyyymmddThhmmssZ>-<deviceId>` (device id from `settings_store.device_identity()`); message ids `m000000`...; every chat message, audit and scan carries `device` and `time` as UTC text ending in `Z`; audit and scan keys are `<UTC stamp>-<deviceId>`. Two sessions or records in the same second must stay distinct and in order WITHOUT a `-01` suffix (the rules allow only stamp + device): move the stamp forward by one second. Old-format records (`2026-10-..._..`) stay readable and sort before the new ones. Switch defaults do NOT change in this step.
    Check: every chat, audit and scan record written passes the local rules copy; two different device ids give different session keys; same-second clears are distinct and ordered; the "context cleared" marker still stops the history load; history loads across old and new keys; earlier tests updated and passing; UI tests pass; both suites run.
  - [x] 6C-2 Remove the "Keep tasks online" switch (`SYNC_TASKS`).
    Files: `app/settings_store.py` (the definition), `app/config.py` (the `SYNC_TASKS` line), `app/cloud_sync.py` (comment only if needed); tests `tests/test_settings_store.py`, `tests/test_settings_api.py`, `tests/test_config_scopes.py`, `tests/test_shared_settings.py`.
    Build: the switch is gone from the code and the SETTINGS tab (which is built from `describe()`, so no web file should need a change; say so if one does). A `SYNC_TASKS` value already saved in the config folder or in Firebase is ignored without an error and without a crash at start. The name stays in `database.rules.json` and `DATA_LAYOUT.md` on purpose (leftover for 6H).
    Check: no `SYNC_TASKS` left in `app/` except comments; SETTINGS shows only the chat and the audit/scan switches in the cloud group; an old saved value does not break the start (test); earlier tests updated and passing; UI tests pass; both suites run.
  - [x] 6C-3 Chat and audit/scan uploads default to on.
    Files: `app/settings_store.py` (defaults of `SYNC_CHAT` and `SYNC_AUDITS_SCANS`, help texts), `app/shared_settings.py` (how the seed treats a switch that was never set), `app/chat_sync.py` and `app/record_sync.py` (docstrings only), `app/config.py` if needed; tests for settings and sync.
    Build: a switch never set is on; a switch already set (true or false, on this PC or in Firebase) keeps its value. Firebase wins over a default (Phase 5 seed rule: never overwrite). Check first whether the Phase 5 seed already wrote `false` for these two keys into the owner's Firebase; if it did, say so plainly in the note: those switches stay off until the owner turns them on once. Do not overwrite silently.
    Check: tests for never set = on, set false = off, set true = on, Firebase value wins over the default; a fresh install has the online copy enabled (`engine_from_config`); both suites run.
  - [x] 6C-4 Owner check on the PC (no code). Run both suites; `python main.py`; send a chat message and see `ksm/chats/<UTC stamp>-<d-id>/m000000` in the console with `role, text, time` (ending in `Z`) and `device`; press Clear context and see the marker; run an audit and see `ksm/audits/<UTC stamp>-<d-id>`; run a screen scan and see `ksm/scans/<UTC stamp>-<d-id>` (text only, no image); open SETTINGS and confirm "Keep tasks online" is gone and the other two switches are on; restart and confirm the chat memory loads. Optional: Wi-Fi off, chat, Wi-Fi on, one copy arrives. Anything that fails goes back as a Type 1 fix.
  - 6C-4 RESULT (owner, 2026-11-02): both suites passed (707 passed, 4 skipped, 711 in all; UI 57 passed); SETTINGS has no tasks switch and both upload switches are on and SAVED; chat, clear marker, audit and scan records appeared in Firebase in the Phase 6 shape (scan text only); the restart loaded the post-clear chat and the assistant remembered it. Not run: the optional Wi-Fi drop.
  - After 6C-4 (DONE 2026-11-02): the Type 2 session folded the 6B-1 to 6B-4 and 6C-1 to 6C-3 notes into ROADMAP, CHANGELOG and README, ticked 6A, 6B-1 to 6B-4 and 6C, fixed the "not built yet" lines in `DATA_LAYOUT.md` and closed the narrowed Phase 6 (6A to 6C).
- DEFERRED by the owner (2026-11-01), 6D to 6H below: not to be started until the owner reopens them after 6C.
- [ ] 6D Web app skeleton: `CODE/web/`, Google sign-in and sign-out, read-only views (3x3 matrix, chat history, audits,
  scans, sync status), phone and desktop layouts, the four themes. Includes a short spike that a browser can call Groq
  and Gemini directly (cross-origin access); the result is written in the session note and decides 6E. Check: jsdom
  UI tests; screenshots at phone and desktop widths.
- [ ] 6E Web writes and AI: add, move, delete tasks with the offline queue (IndexedDB) and a cached last view for
  offline reading; key entry screen (keys stay on the device); AI chat and audit in the browser using the shared
  prompts; AI-created tasks go through the same add operation. Check: tests for the queue and the AI task parser
  (shared fixtures with the Python parser so both give the same result); S2, S3, S4 run against the emulator.
- [ ] 6F Installable app and hosting: PWA manifest and offline shell, deploy to Firebase Hosting, authorized domains
  limited to the hosting address, API key restricted by referrer, strict content-security policy, no third-party
  scripts (browser storage holds the keys). Check: owner installs it from the Hosting address on the phone.
- [ ] 6G Android package: Capacitor wrap, secure key storage, native Google sign-in (sign-in inside a web view is
  often blocked, so this has real risk and gets its own check), private APK. Check: owner installs the APK, signs in
  and completes S1 and S6.
- [ ] 6H Owner check on real devices (S1 to S7), then retire `incoming_tasks`, `ai_responses` and the mobile bridge
  (after the old phone app is no longer used), update the rules file, and fold the documentation.

**Known limits to tell the owner:** the Spark plan has no automatic database backups, so the desktop's daily local
backup and the Export button stay important, and the web app gets an Export too; the website loses queued changes only
if its tab is closed while offline, the Android app keeps them; free-plan limits (1 GB stored, 10 GB a month download,
100 simultaneous connections) are far above one person's use; the desktop's firebase-admin bypasses the rules, so
client-side checks and tests must protect the data from a desktop bug; the old keys exposed before Phase 1 must still
be rotated.

**Open for the owner:** (questions 1 to 4 answered 2026-11-01; the original wording is kept)
1. ANSWERED: the old phone app is out of scope for now (its source is not needed). Original: where is the source of the existing phone app? Reuse or rebuild?
2. ANSWERED: yes, add a `done` state (kept, greyed, can be reopened). Original: today "finishing" a task means deleting it.
3. ANSWERED: yes, chat history and audits/scans default to on (a switch already set keeps its value; code change in 6C).
4. ANSWERED: stored time is UTC, shown in local time (replaces the India Standard Time rule).
5. Private APK or Google Play; `*.web.app` address or a custom domain (still open; only matters when 6D to 6H are reopened).

## Ideas / not yet scheduled
- From the Phase 7 plan (2026-11-09), deferred: a stats panel on DONE (week and month totals, on-time rate, average active time per cell); filters and search on DONE (date range, cell, on time or late); CSV export of completed tasks; feed completed history and work time into the strategy audit; a settings key for the check-in intervals; timers that run on several devices at once; a "completion note" field; Android and Web versions of Done, timer and review (after CHG-001 and a SYNC plan)
- From the close of Phase 6 (6A to 6C): decide whether `engine_from_config` should also require Firebase to be configured (default-on uploads with no Firebase queue records and each send fails); a pre-read window of a few seconds at start where a PC whose Firebase says `false` still has `true`; a separate "rejected by the rules" path in `TaskOps` (today a refused write looks like a network error and is retried); a "done" button in the GUI (done tasks are only hidden today; now planned as Phase 7, T004 to T009); an optional Wi-Fi drop test with a waiting escalation and an `auto-1w` live check; a timing flake seen once in `tests/test_5f_fixes.py`; run the real emulator (`firebase/rules_tests`, `npm test`) once more if the rules file is ever changed
- Turning "Keep chat history online" on while the app runs does not load earlier chat history into the running session (only at start); new messages are saved at once
- An "Open folder" button for the `exports/` folder (Settings already has one for the config folder)
- Slate theme: `--text2` (#6b7280) on `--bg-panel2` is 4.23:1, slightly under 4.5:1 (grey "Off" chip, small grey notes); change only if the owner finds it hard to read
- `get_sync_status` shows one "last sync" time for all kinds (taken from the shared engine), not one per kind
- Chat records have no timed retry (tasks retry after 60 s, doubling to 10 min): chat waiting in the outbox goes out at the next start or next message
- Decide whether the Mobile Sync log should also be kept online (memory only today; not part of 4D or 4E)
- Pull on start runs in the background, so on an empty machine the first seconds show the local list before a restore from the cloud is applied
- (Now part of Phase 5, 5A) Move the strategy audit prompt out of `strategy_officer.py` into `prompts/`
- Remove unused UI colour constants from `config.py`
- Give the chat input focus again after a reply (it is disabled while the AI is busy)
- `send_chat` reads the busy flag outside the lock (small race with mobile messages)
- Delete, migrate and auto-escalation keep their in-memory change if a save fails (error is raised and logged)
- Run both test suites automatically (e.g. GitHub Actions) on every push
- Confirm with the real phone app that the `ai_responses` reply format is what it expects
- Settings: when no OS keychain exists, encrypt the fallback file with a key derived from a passphrase (today it is a plain file readable only by you)
- Settings: let mobile sync start or stop without restarting the app
- Settings: a "rotate this key" reminder (age of each saved key) and a one-click "open the provider's key page"
- Settings: per-profile settings (for example work and personal) selected at start-up

## Next options (old STATE wording, migrated 2026-11-08)
Nothing is scheduled. The owner chooses one of:
1. Reopen the deferred Phase 6 steps (6D web app skeleton to 6H real-device check; ROADMAP "Phase 6 (continued)"; open question 5 there: private APK or Google Play, `*.web.app` or a custom domain). Use STARTER_PROMPTS D to scope and then B for each sub-session.
2. Small Type 1 items from ROADMAP "Ideas / not yet scheduled": whether default-on uploads with no Firebase set up should be stopped (`engine_from_config`); a "done" button in the GUI; a separate "rejected by the rules" path in `TaskOps`; a UI test for the 2 s SETTINGS refresh (D-6); a `pull_tasks`-style guard is moot (old task code was removed in 6B-3).
3. Optional owner checks later (STARTER_PROMPTS B2): Wi-Fi off, chat, Wi-Fi on, one copy arrives; Wi-Fi drop with an escalation waiting; `auto-1w` live; Phase 5 retest below.

**Current wording (2026-11-09):** STARTER_PROMPTS no longer exists; a session is started with the master `PROMPT.txt` plus `scope: py` and `goal: ...` (or `mode: audit`). Two more options now exist: (4) decide KD-001 (Python tolerates odd spaces in the trigger phrase, as Android does): the owner decides in `ECOSYSTEM/STATE.md`, then a `scope: py` session implements it and writes CHG-001 with Reference android; (5) `mode: audit` of the Phase 5/6 "done" claims (never run in the new pipeline).

## Known open issues (migrated from old STATE, 2026-11-08; exact old wording)
- 5F3 is proven only by fakes, a local fake SSE server and the sandbox suites, not by a real network drop. Parked Phase 5 retest (owner): close with X and a second copy is refused; Wi-Fi off 5 minutes or more and "Reconnecting" clears; a console edit while the listener is dead arrives. Back up Firebase export before big changes; end any old stuck `python.exe` first.
- The SDK registration's `_thread` attribute (used by the watchdog) is private; a `firebase-admin` upgrade that renames it turns the watchdog off silently.
- Small follow-ups from 6C (none blocks): default-on uploads with NO Firebase set up queue records in `sync_state.json` (cap 5000) and each send fails; for a few seconds at start a PC whose Firebase says `false` still has `true` locally; records waiting in an old `sync_state.json` keep their old shape; one timing flake seen once in `tests/test_5f_fixes.py` (real threads); a write refused by the real rules looks like a network error in `TaskOps` and is retried; no "done" button in the GUI.
- O-01 (audit text has two line breaks, not three, before the matrix data) and O-04 (old task ids kept as text keys) were left as they are on purpose.
- Phase 5 owner questions still open (ROADMAP Phase 5 "Open for the owner"): review of the locked/editable split; whether API keys stay out of Firebase (plan: yes); whether device names default to the computer's name (plan: yes).
- NOT yet checked by hand (older phases): Phase 2 (mouse drag in the real window, a Groq chat that adds a task, a Gemini audit, a real phone app); Phase 3 (save and Test a Groq key and a Gemini key, import the old `.env`, import a Firebase file with the picker, Open folder, the keychain); Phase 4D/4E (the Wi-Fi-off chat and audit cases; 6C-4 now covered chat, audit, scan and restart online); 4G (whether the console rules are the shipped file; the owner saw they are locked, not open test mode).
- Phase 4 uploads personal data (chat, scans) to Google servers; since 6C-3 this is ON by default (owner decision); each switch can be turned off in SETTINGS. The scan text describes whatever was on screen.
- Old keys exposed before Phase 1 must be rotated at the providers (not done by any phase).
- CHANGELOG still holds Phase 4 in full next to Phases 5 and 6 (RULEBOOK section 5 asks for only the current and previous phase); moving Phase 4 to `PASSIVE_DOCS/retired_changelog_phases/` is a task for the owner or the next Type 2 session.
  **Done 2026-11-09** (DOC session): Phase 4 moved verbatim to `ARCHIVE/retired_changelog_phases/PHASE_4_online_sync.md`; CHANGELOG now holds Phases 5 and 6 in full.

## Owner manual checks (from old STARTER_PROMPTS B2)
Run `python main.py` and report, one line each: drag a card to a higher cell; add and delete a task;
chat a new goal and see it added; run a strategy audit; scan the screen; (if Firebase is on) send a phone
message and see the reply. Anything that fails goes to the AI as a Type 1 task with the debug-log lines.
