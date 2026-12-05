# Changelog

**Last updated:** 2026-11-09 19:10

> **Migrated 2026-11-08 to pipeline template v001.** Old terms: Type 1 = WORK mode, Type 2 = DOC mode, Tier A notes = `ACTIVE_DOCS/sessions/`, PASSIVE_DOCS = `ARCHIVE/`. History below is unchanged and still uses the old terms. The migration itself is folded below ("Pipeline migration and ecosystem").


Only the current phase and the previous phase are kept in full. Older phases move to
`ARCHIVE/retired_changelog_phases/` (create it; formerly PASSIVE_DOCS) with a one-line pointer left here.

## Planning notes (no code changed)
2026-10-29 07:07, documentation session (Type 2). Phase 5 (shared configuration in Firebase: prompts with locked and editable blocks, and
ALL settings except the two API keys and four settings needed to reach Firebase, desktop only) and Phase 6 (several devices
write tasks directly; web and Android app; AI keys held on each device) were scoped in ROADMAP.md with owner decisions;
Phase 6 is deferred. Owner decisions recorded: both new sync switches are on by default, 30 prompt versions kept (a setting),
all settings stored in Firebase (common ones once, per-device ones under the device id), upload switches become common, the
locked part of the prompts reduced to the wire the program reads. README.md gained a "Planned architecture" section;
`firebase/DATA_LAYOUT.md` gained the planned shared configuration layout and the planned Phase 6 layout. **Correction:**
`firebase/DATA_LAYOUT.md` said audits and scans store a field `text`; the code and the rules file use `answer`. The doc was
wrong and was fixed; the code was right.

**Correction (2026-11-09):** the three "Retired to `PASSIVE_DOCS/retired_changelog_phases/...`" pointers for Phases 1 to 3 above point to files that are NOT in this zip (the old zip carried no PASSIVE_DOCS; see the migration entry below). The one-line summaries here are all that remains. Phase 4 was archived properly under `ARCHIVE/retired_changelog_phases/` and the older "retired to PASSIVE_DOCS/retired_session_notes/" fold lines are labels only.

## Phase 1: Baseline, project as received (COMPLETE)
Retired to `PASSIVE_DOCS/retired_changelog_phases/PHASE_1_baseline.md`. One line: the project arrived as one unified six-tab app with no tests; secrets had been moved to `.env`.


## Phase 2: Reliability and hygiene upgrade (COMPLETE: automated checks done, manual checks outstanding)
Retired to `PASSIVE_DOCS/retired_changelog_phases/PHASE_2_reliability_hygiene.md`. One line: data-file protection, visible Firebase errors with a message queue, clean prompts, a forgiving parser, a calmer UI and the first test suite (72 Python, 10 UI tests).


## Phase 3: Settings tab and common key storage (COMPLETE: automated checks done, manual checks outstanding)
Retired to `PASSIVE_DOCS/retired_changelog_phases/PHASE_3_settings_tab.md`. One line: the SETTINGS tab and one upgrade-proof place for keys and settings (settings store, live config, `WebAPI.settings_*`, test buttons); a real-window failure found later (public `WebAPI` attributes exposed 744 functions) was fixed in 3G and is pinned by a test (145 Python, 19 UI tests).


## Phase 4: Online sync with Firebase (COMPLETE: automated checks and the owner's real-window check done; some manual checks outstanding)
Retired to `ARCHIVE/retired_changelog_phases/PHASE_4_online_sync.md` (verbatim, 2026-11-09). One line: optional online copy of tasks, chat history, audits and screen scan answers in the owner's own Firebase (tasks and chat also restored from it), switches that act at once, a header sync chip and a MOBILE SYNC panel with Sync now / Export cloud data; task upload, Sync now, Export and the status display were proven on the owner's real machine (4G), chat/audit/scan upload only against a fake cloud at that time (later covered live in 6C-4).


## Phase 5: Shared configuration in Firebase (CLOSED 2026-11-01 by the owner's decision: 5A to 5F built; the 5F3 fixes and several checks are NOT yet proven on the owner's PC, see the last paragraph)
Goal: prompts and all settings except the two API keys and four settings needed to reach Firebase live in the owner's Firebase, so
every client sees the same environment; the parts the program reads stay locked and ship with the program. Scope and decisions: ROADMAP.md.

- **5A, design lock (2026-10-29).** The three prompt files and the audit prompt (moved out of `strategy_officer.py` into
  `prompts/strategy_audit.txt`) were split into locked and editable blocks without changing the assembled words; the templates, the
  block-file parser, assembly, placeholder filling and the wire checks are in the new `app/prompt_templates.py`. `ai_assistant`,
  `strategy_officer` and `screen_analyzer` read their default prompt through it (no Firebase, no overrides yet). Every setting got a
  scope, four hidden settings and the device id file were added, and the Firebase rules gained `ksm/config` and `ksm/config_versions`
  (key lists and locked block ids generated from the code; old rules unchanged). Result: 346 Python and 32 UI tests passed (289 before;
  2 come from the fourth prompt file in existing tests, 55 are new). Seven deliberate breakages were each caught by the new tests.
  One known difference from Phase 4: the audit text has two line breaks, not three, before the matrix data. Old plain-text prompt files
  are refused. Not run: the Firebase emulator (no Java or blocked hosts), any live call.
- **5B, prompt library (2026-10-30).** New `app/prompt_store.py` (`PromptStore`, no UI, not yet called by anything): read, save with
  version and concurrency check, guard rules (literal phrase, parser words, 4000 and 20000 characters, key text), restore, reset,
  delete, active choice, seed, assemble, self-check, cache `prompts_cache.json`, pruning to `PROMPT_VERSIONS_KEEP`; building a prompt
  uses memory only. `cloud_sync.py` gained `transaction()` on both clouds and the fake `MemoryTreeCloud`. 84 new tests; about 430
  expected on the owner's PC. Thirteen deliberate breakages of the store: 11 caught at once, 2 first missed (both redundant defences),
  and a test was added for each. Two bugs found and fixed while testing (a stale error blocking a later send; reset holding a lock
  during a network call).
**Correction (documentation, 2026-10-30):** `firebase/DATA_LAYOUT.md` rule 4 said a save is "one transaction" and rule 6 said reset
deletes the changed blocks. The code (5B) makes the version check and block write one transaction and writes the history entry just
after it (a failed history write stays pending and is retried), and reset writes the shipped text. The doc was changed to match;
the code was as designed. `README.md` also said the audit prompt is inline in `strategy_officer.py`; fixed.
**Not verified yet:** real Firebase behaviour of `transaction` and the server clock inside it; the rules file against the emulator;
the owner's clean test run after 5B; nothing in Phase 5 is visible in the app yet (that starts with 5D and 5E).
  (Superseded in part by the 5C and 5D entries below: the consumers now read the library; there is still no screen.)
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-10-30:** SESSION_2026-10-29_1843_5A.md, SESSION_2026-10-30_1041_5B.md
- **5C, settings in Firebase (2026-10-30).** New `app/shared_settings.py` (`SharedSettings`, no UI). COMMON settings live at
  `ksm/config/settings/<KEY>` and PER-DEVICE settings at `ksm/config/devices/<deviceId>/settings/<KEY>`, each node
  `{value, updated_at (server clock), updated_by}`; 18 keys are shareable, SECRET and LOCAL ONLY keys have no path at all. Seed
  writes a missing node only (never overwrites; first computer fills the console with all 18 keys, a second computer's differing
  saved values then lose to Firebase, its store backup keeps them). `apply_snapshot` applies valid COMMON values and this device's own
  values through `store.set`, so `config.reload()` runs; other devices' nodes, wrong places, bad shapes, key-like or invalid values are
  ignored with a warning. Local edits are queued in `shared_settings_state.json` and sent by a background thread; a per-key
  transaction aborts when `updated_at` is not the base, then the other value wins and a notice is kept. A setting an environment
  variable overrides is never queued, seeded or uploaded. `register()` writes name, kind and `last_seen` per device. `status()`:
  off, no_firebase, starting, synced, pending, offline. `SettingsStore.value_ignoring_env(key)` was added (no other change). 66 new
  tests (496 Python, 32 UI); a new test found one bug (an edit made while the first send of the same key finished kept the old base
  and lost to the owner's own first write; fixed). Of 17 deliberate breakages 16 were caught at once; the echo-guard one was first
  missed and got a test. Not run: real Firebase, the emulator, the window.
- **5D, consumers and live listener (2026-10-30).** `cloud_sync.py` gained `TreeMirror`, `ListenHandle` and `listen(path, on_tree)` on
  both clouds (one SDK listener; the consumer gets the whole subtree after each event; a consumer that raises never kills the
  connection). New `app/prompt_use.py`: the one door through which the AI modules get prompt text (`built`, `text`, `notes`); a
  broken library never reaches the AI call (the shipped text is used and the fault is logged), and a warning says so when online
  prompts are on but the text in use is the cache or the shipped file. New `app/config_sync.py` (`ConfigSync`): `start()` returns at
  once, one listener on `ksm/config` (never two, closed when both layers go off), runs `PromptStore.sync()` and
  `SharedSettings.sync()`, merges event bursts into the newest tree, skips unchanged parts, retries a failed connection (30 s
  doubling to 300 s), and watches the switches live. `ai_assistant`, `strategy_officer` and `screen_analyzer` read through
  `prompt_use`; `main_window` starts and stops the hub; no file under `webui` or `web_api.py` changed. 39 new tests (535 Python,
  32 UI). Of 23 deliberate breakages 22 were caught at once; the one missed (applying prompts while their switch is off) got a test.
  One existing test (`test_screen_scan_prompt_comes_from_the_blocks_and_falls_back`) now resets the prompt library after patching a
  prompt file; no assertion changed.
- **5E, prompts and settings screens (2026-10-31).** `WebAPI` gained methods only (no public attribute): `prompts_get`, `prompt_get`,
  `prompt_validate`, `prompt_preview`, `prompt_save`, `prompt_save_as_new`, `prompt_restore`, `prompt_history`, `prompt_reset_block`,
  `prompt_reset`, `prompt_delete`, `prompt_set_active`, `prompt_resolve_conflict`, `prompt_new_block_id`, `config_status`,
  `config_dismiss_notices`, `get_theme`; each answers with a plain dict, never raises, and passes message text through the key filter;
  `settings_get` also returns the shared status. New PROMPTS tab: a role picker, the prompts of the role (badges IN USE, BUILT-IN, EDITED,
  WAITING, CHANGED ELSEWHERE), the blocks in order (locked ones read-only with a lock, editable ones with text box, switch, character
  counter and Reset block, own blocks with a title and Remove block), a live guard check that disables Save on an error, Preview
  (final text, characters, estimated tokens, no AI tokens used), History with a two-step Restore, two-step Reset prompt and Delete
  (built-in and in-use prompts cannot be deleted), Set in use, Save as new, and Keep mine / Take theirs after a conflict. SETTINGS: a scope
  badge on every row (Common, This device, Local only, Secret) and "set by environment", a SHARED SETTINGS box (state, this device's name and id, edits that lost with Dismiss),
  the two sync switches and "versions kept" now visible (only `THEME` stays hidden), and the theme saved as the per-device setting `THEME`
  (applied at start without being written back). The page gets everything through one wrapper that never throws, and backend text is
  always set as text. One existing test was changed on purpose (the hidden-settings test now expects `THEME` only); the slate
  theme's `--text2` was darkened (4.23:1 to 4.84:1 on the second panel colour; the item left open in 4F-5). 25 new Python tests and 23
  new UI tests (560 Python, 55 UI); the four themes were drawn at 1280 and 700 px in headless Chromium with a fake backend (no overflow,
  no page errors). Of 17 deliberate breakages 15 were caught at once; two were first missed (redundant redaction, wrong active id) and
  got a test each.
**Not verified yet (5C to 5E):** real Firebase for `listen` (first event, reconnect after a network drop, one connection on the free
plan) and for `transaction` with the server clock; the rules against the emulator; `REPLACE_WITH_OWNER_UID` is still a placeholder; the
desktop window (the new PROMPTS and SETTINGS screens were driven only by jsdom and headless Chromium with fake APIs, and the tests call `WebAPI` directly, so the pywebview exposure problem of 3G cannot show there); the owner's run of both suites on the PC after 5B to 5E.
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-10-30 14:10:** SESSION_2026-10-30_1310_5C.md, SESSION_2026-10-30_1354_5D.md
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-10-31 10:40:** SESSION_2026-10-31_1030_5E.md
- **5F, the owner's real-world check and its fixes (2026-11-01).** 5F1 to 5F3 are code and test sessions after the owner ran the
  screens on the Windows PC (real pywebview window, live Firebase us-central1). Defects found and their end state:
  - D-1 offline edit never went up: `SharedSettings.flush` now retries by itself (30 s, doubling to 300 s). Retested OK on the PC (5F2).
  - D-2 VERSION HISTORY always empty: Firebase answers keys 1..N with a list; `PromptStore.history()` converts it. Retested OK.
  - D-5 false "lost to another computer" with equal values: our own write echoed back early is no longer a notice. Retested OK.
  - D-6 SETTINGS page showed old values until a tab switch: `app.js` re-reads every 2 s while the tab shows and no field is open. Retested OK
    (no automatic test covers it).
  - D-3 the process stayed alive after X, so a second copy could open: the phone listener was never closed and the SDK listener thread is not a
    daemon thread; closing the config listener could also hang forever on a silent connection (the SDK's `close()` joins its thread). Fixed in
    5F3: bounded close (`cloud_sync.close_bounded`), the bridge keeps and stops its listener, a forced process exit 6 s after the window closes,
    and a second copy is refused (`app/single_instance.py`, local port 47653).
  - D-4 dead live listeners: when the SDK's reconnect fails during an outage its listener thread dies silently and the handle still looked open.
    Fixed in 5F3: `ListenHandle.alive`, a 15 s watchdog in `ConfigSync` and in the bridge that closes a dead listener and reopens it (which also
    re-reads Firebase), `status()` now says `listening` only when the thread is alive, and the SETTINGS box shows "Reconnecting (try N)...".
    T-17 (an edit made in the console while the listener is dead) was a Fail on the old code and is fixed the same way.
  Decisions of the owner: X ends the whole process and a second copy is refused; recovery is visible; History is kept after "Reset prompt";
  O-01 (two line breaks before the matrix data in the audit text) and O-04 (old task ids kept as text keys) are left as they are.
  Tests: 580 Python (14 new in `tests/test_5f3_fixes.py`) and 55 UI passed in the sandbox; on the owner's PC 563 passed and 3 skipped before 5F3.
**Closure note (honest status).** Phase 5 was closed on 2026-11-01 at the owner's request because of time, not because every check passed.
D-1, D-2, D-5 and D-6 are proven on the PC. D-3, D-4 and T-17 are fixed and proven only by fake clouds, a local fake SSE server driving the real
SDK listener thread, and the sandbox suites. Still NOT done: the owner's retest of 5F3 on the PC (X closes the app, a second copy is refused, a 5 minute
Wi-Fi drop recovers, a console edit during a dead listener arrives); the Firebase rules emulator; `REPLACE_WITH_OWNER_UID` in `database.rules.json`;
a UI test for the 2 s refresh; the real-window checks listed in STATE.md. These are carried forward in STATE.md "Known open issues".
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-11-01 13:30:** SESSION_2026-11-01_1245_5F1.md, SESSION_2026-11-01_1300_5F2.md, SESSION_2026-11-01_1315_5F3.md
**Correction/status update, 2026-11-01 15:40 (the closure note above is kept as written):** two of its "still NOT done" items were done later the same day in
Phase 6A: the Firebase rules emulator now exists and passed on the owner's PC (see Phase 6), and the owner's user id is in `database.rules.json`
(the `REPLACE_WITH_OWNER_UID` placeholder is gone). The 5F3 retest on the PC and the UI test for the 2 s refresh are still open.

## Phase 6: Several devices write tasks, Firebase as the one truth (CLOSED 2026-11-02 for the narrowed scope 6A to 6C, desktop only; 6D to 6H deferred by the owner)
Goal: Firebase becomes the one source of truth for tasks, and every client writes directly, field by field, so the desktop (and later the web and
Android apps) always agree. On 2026-11-01 the owner narrowed the phase to 6A to 6C, a stable Python desktop app; the web app, the Android app, the
final real-device check and retiring the old phone bridge (6D to 6H) are deferred. Owner decisions are listed in ROADMAP Phase 6.
- **6A: Design lock, rules, rules tests (DONE 2026-11-01).** No desktop code changed. `firebase/DATA_LAYOUT.md` now holds the locked v2 layout (field
  formats, what the rules cannot check, the migration design including the India-to-UTC conversion, how to run the rules tests).
  `firebase/database.rules.json` was rewritten (317 lines) with the owner's user id: the task shape is closed (no extra field); `imp` and `urg`
  never go lower; `updated_at` must be the server clock in every write that touches a task; required fields and the task node cannot be removed;
  the delete marker is permanent; `done` and `done_at` exist; history is a map with fixed key shapes; chat, audit and scan records carry `device` and a
  UTC time and no image field; `meta.schema` never goes lower; writes are granted per branch (no blanket write on `ksm`); the Phase 5 config rules and
  the old phone bridge paths are kept. New `firebase/rules_tests/` holds 100 cases (`scenarios.js`), a local rules simulator and a real-emulator
  runner; `firebase/firebase.json` is the emulator config. Python tests: 12 new in `tests/test_rules_v2.py`; two old tests that asserted the Phase 5
  rules were changed on purpose (`test_config_scopes.py`, `test_settings_store.py`).
  **Correction (same day):** the first emulator attempt on the PC stopped with "../database.rules.json is outside of project directory"; `firebase.json`
  was moved from `rules_tests/` to `CODE/firebase/` and the rules path changed to `database.rules.json`. The sandbox could not download the emulator, so
  the fix was unproven until the owner's run below.
  **Proof on the owner's PC (2026-11-01 15:35, Windows, Node and Java 25):** `python -m pytest -q` 589 passed, 3 skipped; `tests/ui` `npm test` 55 passed,
  0 failed; `firebase/rules_tests` `npm test` in the real Firebase Database emulator (v4.11.2) 100 of 100 cases passed, 0 failed. The two assumptions that
  only the emulator could confirm (a write to a field or history entry below a task is checked against the merged task; how far `.validate` is evaluated
  up the path) held, because every case agreed with the simulator. The rules are NOT published in the Firebase console; nothing needs that until the web
  or Android work, and publishing may block the old phone app (accepted by the owner).
  Not proven: anything against live Firebase or in the real window (no desktop behaviour changed in 6A).
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-11-01 15:40:** SESSION_2026-11-01_1400_6A.md

- **6B: Desktop core, tasks live in Firebase (BUILT and CONFIRMED on the owner's PC and live Firebase, 2026-11-02).**
  - **6B-1, operation layer (`app/cloud_tasks.py`, new).** `TaskOps` does add, move, delete, done, history and field set as field-level writes against the v2 layout.
    A move is one transaction that stores the higher of the stored and wanted `imp`/`urg`; an add aborts if the node exists (a replay never makes a second task);
    every write sets `updated_at` from the server clock; a failed send is saved in an offline queue file (atomic write, damaged file kept as `*.corrupt-<time>`, limit 2000) and
    replayed in order; no public method raises into the UI; saved keys are removed from titles and history lines. `update` (multi-path write) was added to the three cloud
    stores. 47 tests, including one that sends every write through the local copy of the Phase 6 rules.
  - **6B-2, `TaskStore` is a cache (`app/data_store.py`, rewritten).** It reads `ksm/meta/schema` first and opens one live listener on `ksm/tasks` only when the schema is 2 or more;
    each snapshot replaces the cache (so a stale cache can never bring back a deleted task, scenario S5); every change goes through `TaskOps`; waiting operations are shown on top of the
    snapshot; a 15 s watchdog replaces a dead listener. Ids are text everywhere (GUI, `web_api`, `app.js`). The old whole-record upload (`app/task_sync.py`) was deleted. A bug the engine
    would have caused was fixed: the old upload engine wrote `ksm/meta = {schema: 1}` after every upload and would have lowered schema 2. Owner decision of the same day recorded: this is development,
    losing old local data is acceptable, Firebase is the one truth and the PC app is a client (no local-file mode). Until the migration the app showed a "migration needed" banner and no tasks (seen on the PC).
  - **6B-3, one-time migration (`app/migration_v2.py` and `migrate_v2.py`, new).** `--dry-run`, default (choice A: keep the local tasks) and `--fresh` (choice B). It backs up
    `data/matrix_data_pro.json` byte for byte before any online write, converts every local task and every old Phase 4 cloud record to v2 (India-time text becomes UTC `...Z`; each history line becomes
    `L000`, `L001`, ... in the old order), never overwrites a node already in v2, reads everything back, and writes `meta.schema = 2`, `migrated_at`, `migrated_by` last. The old task code was removed from `cloud_sync.py`.
    Two findings from the owner's PC were fixed: a package named `tests` in the owner's `site-packages` shadowed the project's `tests` folder (empty `tests/__init__.py` plus a `sys.path` line in `tests/conftest.py`), and
    history entries made in the same millisecond could sort in the wrong order (`history_key` now counts up within a run).
    **Run on the owner's Firebase 2026-11-02:** dry run planned 16 tasks and 33 history lines; the real run printed `[MIGRATED]` (the owner's 14 tasks plus ids 102 and 117, which were old delete markers and are now hidden
    `deleted: true` tasks titled "(deleted task)"); a second run printed `[ALREADY]` and changed nothing; console showed `ksm/meta.schema` 2 and `ksm/tasks/101` with UTC times, `L000`/`L001`, no `id`, no `updated_at_ms`.
    Do NOT run it again.
  - **6B-4, automatic escalation.** `escalation_for` (24 hours or less left = urgency 3, 7 days or less = at least 2; done and deleted tasks skipped) shows the computed urgency on screen; `TaskStore.run_auto_escalation()`
    saves it through the new `TaskOps.escalate_task` with the fixed history keys `auto-24h` and `auto-1w`, so two clients bumping at once leave one history line. It writes in the background, uses the real clock,
    only raises, and never writes while the desktop Warp is not zero. 37 tests. **Confirmed live 2026-11-02:** a task with 10 hours left and urgency 1 moved to urgency 3 by itself and the console showed exactly one `auto-24h` entry; with Warp set to 19 days
    a second test task showed the warped urgency on screen but Firebase stayed unchanged (one history entry, `updated_at` unchanged).
- **6C: Shared records (BUILT in three coding steps; owner check 6C-4 PASSED on the owner's PC with live Firebase, 2026-11-02).**
  - **6C-1, record shape.** Chat session keys, audit keys and scan keys are `<UTC yyyymmddThhmmssZ>-<deviceId>`; every chat message, audit and scan carries `device` and a UTC `time` ending in `Z`.
    A repeat in the same second moves the later stamp forward by one second (the rules allow no `-01` suffix). History is read across devices and across old and new keys (old Phase 4 keys sort first). 18 new tests, including three that
    send every chat, audit and scan write through the local copy of the Phase 6 rules, and one that proves that check refuses the old shape.
  - **6C-2, "Keep tasks online" removed.** `SYNC_TASKS` is gone from `settings_store.py` and `config.py`; an old saved value (settings file, old `.env`, environment, Firebase) is ignored without an error; the cloud group in SETTINGS holds chat, audits/scans, prompts and settings.
    The first settings upload writes 17 shared keys, not 18. The name stays in `database.rules.json` and `DATA_LAYOUT.md` on purpose (leftover for 6H).
  - **6C-3, uploads default to on.** `SYNC_CHAT` and `SYNC_AUDITS_SCANS` default to true. A value already saved on the PC keeps winning; a value already in Firebase wins over the default and is never overwritten; a never-set switch is seeded as `true` only when Firebase has no node.
    `shared_settings.py` needed no logic change. The note warned that the owner's Firebase might already hold `false` from the Phase 5 seed; **it did not** (see the owner check below). 10 net new tests, 12 of which fail on the 6C-2 code.
  - **6C-4, owner check on the PC (2026-11-02 15:26 to 15:36, Windows, live Firebase), all passed.**
    1. `python -m pytest -q`: 707 passed, 4 skipped (711 tests in all; the handoff note said "711 passed, 4 skipped", which was a wording slip, the sandbox ran all 711). `tests/ui` `npm test`: 57 passed, 0 failed.
    2. SETTINGS: "Keep tasks online" is gone. "Keep chat history online" and "Keep audits and screen scans online" are ON and show SAVED (no switch needed turning on); "Keep prompts online" and "Keep settings online" are ON (default). Chip "Synced".
    3. Chat: `ksm/chats/20261102T095853Z-d-f0626f12/m000000` and `m000001` hold `device`, `role`, `text`, `time` ending in `Z` (10:00:34Z, 10:00:35Z). Clear context: the window showed "Context cleared: starting a fresh session." and a new session
       `20261102T100152Z-d-f0626f12` appeared whose `m000000` is `role: marker`, `text: context cleared`.
    4. Audit: `ksm/audits/20261102T100303Z-d-f0626f12` with `answer`, `device`, `question`, `time`. Scan: `ksm/scans/20261102T100336Z-d-f0626f12` with `answer`, `device`, `model`, `monitor`, `question`, `time`; text only, no image field.
    5. Restart: the window said "Loaded 2 earlier messages from your online chat history" (the two messages after the clear, not the earlier session) and the assistant answered "banana" to "what is my favourite word?".
    Not run: the Wi-Fi drop test (chat while offline, one copy on reconnect), Wi-Fi drop with an escalation waiting, `auto-1w` live, the real emulator for the 6B/6C writes.
- **Phase 6 (narrowed scope 6A to 6C) is closed.** Tests at close: 707 Python passed and 4 skipped on the owner's PC (711 in the sandbox), 57 UI passed, 100 of 100 rules cases (last run in the real emulator on 2026-11-01; the rules file is unchanged since).
  The new rules are still NOT published in the Firebase console (not needed until web or Android work; may block the old phone app, accepted by the owner).
  Open follow-ups (small, none blocks anything): default-on with no Firebase set up would queue records in `sync_state.json` (cap 5000) and each send would fail, so `engine_from_config` may later also require Firebase to be configured;
  for a few seconds at start a PC whose Firebase says `false` still has `true` locally; records waiting in an old `sync_state.json` keep their old shape; one timing flake seen once in `tests/test_5f_fixes.py` (real threads);
  a write refused by the real rules looks like a network error in `TaskOps` and is retried; no "done" button in the GUI yet (done tasks are only hidden).
  The scan text describes whatever was on screen (the image itself is never uploaded); the owner can turn the audits/scans switch off at any time.
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-11-02 15:45:** SESSION_2026-11-01_1600_6B1.md, SESSION_2026-11-02_1500_6B2.md, SESSION_2026-11-02_1330_6B3.md, SESSION_2026-11-02_1400_6B4.md, SESSION_2026-11-02_1506_6C1.md, SESSION_2026-11-02_1600_6C2.md, SESSION_2026-11-02_1700_6C3.md
**Note on time stamps:** the file names and headings of the 6B and 6C notes carry clock times (13:30 to 17:00) that do not match the order of the work or the owner's PC clock; the sub-session ORDER (6B-1, 6B-2, 6B-3, 6B-4, 6C-1, 6C-2, 6C-3, 6C-4) is the true order. The owner's checks above are stamped with the PC clock.

## Pipeline migration and ecosystem (2026-11-08; no code changed)
Two sessions changed the project's working method only; `CODE/` is byte-for-byte the 6C-4 code (checked by checksum in T001).
- **T001 (migration to pipeline template v001).** The old rulebook / STATE / STARTER_PROMPTS method was replaced by the single-zip pipeline: `PROJECT_MAP.md` (every module's public API, test map, hot files), `PROJECT_RULES.md` (old rulebook sections 4 to 7 and the old "Facts to rely on": run/test, code rules, standing guardrails, doc rules, big-doc reading rules), a new STATE / QUEUE / task-card format, and `DECISIONS.md`. The old STATE's known issues and next-work options were kept in ROADMAP. The old rulebook's hand-over of three files (section 6) is superseded by one zip per session (D010). The template itself gained `PROJECT_RULES.md` as a required file. Detail: `DELIVERABLES/T001_map-and-migration/MIGRATION_REPORT.md`.
- **E001 (moved under the KSM_ECOSYSTEM master).** PY became scope `py` of the master zip; its START_HERE, PROMPT, HOW_TO_USE and `tools/` moved to the master root (the secret-scan allowlist is now `PY/validate_allow.txt`). PROJECT_RULES gained "Ecosystem rules": the contract artifacts PY owns, the duty to write a CHG record for any behavior another platform must match, and PY's role as reference platform (D011). Android's frozen copy of the Python code was identical to `PY/CODE` and was dropped (ED007). `ECOSYSTEM/CONTRACT/test_vectors/run_py.py` against `PY/CODE` matches the contract except three cases recorded as KD-001 (`reply_contains_trigger` in `app/ai_assistant.py` misses odd-space trigger phrases that Android accepts; owner decision open in `ECOSYSTEM/STATE.md`).
- **Not run:** the Python and UI test suites (no code change); the owner's 2026-11-02 baseline (707 passed, 4 skipped; UI 57) still stands. Contract impact: none.
**Folded from (retired to ARCHIVE/retired_sessions/), 2026-11-09:** SESSION_2026-11-08_1850_T001.md, SESSION_2026-11-08_2030_E001.md

## Phase 7 planning and T002 extension slots (2026-11-09; rules file and tests changed, app code untouched)
Four sessions on one day: three planning passes and the first build task.
- **Plan (PLAN7, PLAN7B).** Phase 7 (desktop only) was designed in `reference/PHASE7_DESIGN.md`: a DONE tab, a start/stop work timer (one task at a time, check-ins, crash recovery), efficiency stored two ways (calculated formula f1 with half-up rounding, and the owner's 1 to 5 rating, never merged), editing of active tasks. Tasks T002 to T013 were written into QUEUE with waves (T002 to T007 and T011, T012 full cards; T008 to T010 and T013 stubs). The central finding: the live rules end the task node with `$other` false, so any new task field is rejected for clients that obey the rules; hence the extension slots (D014, ED012). The owner then pasted the live console rules: identical to the shipped v2 file (D018, which corrects the old belief that v2 was unpublished). A final pass added the compatibility contract `ECOSYSTEM/CONTRACT/COMPATIBILITY.md` (CC1 to CC10, ED013, D019): additive only, old attributes stay true, user-level `ksm/ext`, rules R7 to R9, a frozen old-client proof task (T011). A last pass planned the migration of old deleted tasks into the DONE tab from the owner's Firebase export (28 tasks: 19 deleted, 9 active; `reference/LEGACY_MIGRATION.md`, `legacy_plan_draft.json`, `ext/legacy` v1, T012 tool, T013 owner session, D020).
- **T002 (built).** `database.rules.json` gained an `ext` node inside `ksm/tasks/$id` (module name `^[a-z][a-z0-9_]{0,29}$`, each with a whole-number `v` of 1 or more, nothing checked inside a module) and an owner-only `ksm/ext` node; nothing else changed, so the file is a strict superset of the live one. `DATA_LAYOUT.md` has a new section "Extension slots": exact rules text, client rules R1 to R9, module shapes v1 (`plan`, `work`, `legacy`, `review`), formula f1, mixed-version cases M1 to M8, rollout order (publish rules first). 34 new rules scenarios (M01 to M25 with M22 unused, N01 to N10) bring the list to 134; the 100 old ones are frozen as the superset proof, and new tests show the old scenarios pass and the ext scenarios fail on the file minus `ext`. `CHG-001` (py origin, android and web n/a), F023 py L2, a contract INDEX row and D021 were written.
- **Correction (D021).** The design said an `ext` write on a deleted task would be rejected. Run in the simulator it is accepted while the `deleted` marker is kept (as a history line is); only a stale whole-task overwrite is rejected. Kept on purpose: it lets a client stop a running work session on a task deleted from another device. Recorded in the design doc and CHG-001.
- **Verified.** Rules simulator 134 of 134 in both modes; `test_rules_v2.py` 29 passed; UI 57 passed. Full pytest in the sandbox: 709 passed, 8 skipped, 11 failed, the same 11 fail on the untouched v006 zip (not diagnosed, sandbox-related; not re-run on the owner's PC). **Not run:** the real Firebase emulator (its download is blocked in the sandbox). **Not done:** the rules are NOT published; the owner step is in `DELIVERABLES/T002_extension-slots/OWNER_STEPS.md`. Contract impact: CHG-001.
**Folded from (retired to ARCHIVE/retired_sessions/), 2026-11-09:** SESSION_2026-11-09_1130_PLAN7.md, SESSION_2026-11-09_1200_PLAN7B.md, SESSION_2026-11-09_1645_T002.md

## Phase 7 build: T003 to T005 (2026-11-09; app code changed, no screen, WebAPI or rules change)
Three build tasks, all at level L2 (automated tests only; no GUI, real Firebase or phone check). Contract impact: none for all three (CHG-001 already describes every shape they use).
- **T003 (generic ext layer).** `app/task_ext.py` (no I/O): tolerant reader and validating writer for `ext/<module>` (`ext_of`, `stored_version`, `module_of`, `review_is_current` for R8, `ext_paths`, `clean_ext`, `ExtError`). `TaskOps` gained `set_ext`, `set_done(fields=)` and `add_task(ext=)`; the "set" op refuses any key that is not `title`, `expected_at` or an `ext/<module>/...` path; R9 (a stored `v` higher than the written one: nothing written, "update the app") is checked inside `_apply`; ext text goes through `redact_values`. `data_store.apply_op` handles nested paths (None deletes and prunes empty parents like Firebase) and mirrors R9; `view_task` adds `ext`, `done`, `done_ms`, `created_ms`, `expected_ms` without changing existing keys; new `TaskStore.every_task/get_task/set_ext`; `all_tasks()` still hides done and deleted tasks. 65 new tests; shared vector `task_ext_read.json` (14 cases, `run_py.py` PASS). Kept on purpose: `set_ext` on a DELETED task is accepted by the ops layer (D021, lets a client stop a running session); `TaskStore.set_ext` then returns `{}`.
- **T004 (Done, Reopen, Edit).** `TaskStore.set_done`, `reopen_task`, `done_tasks`, `edit_task`; `add_task(estimate_min, note)` writes `ext/plan`. One update and one history line per edit; importance and urgency are never touched; done, deleted or missing tasks are refused without a write; an edit that changes nothing writes nothing. Estimate is a whole number 1 to 14400, note up to 2000 characters. If a newer app wrote a higher `ext/plan` version, estimate and note edits are refused ("update the app") while title and deadline still work. Reopen leaves `done_at` as stored; R8 keeps a stale review out by comparing `done_ms`. 17 new tests. Scope escape: `TaskOps.set_fields(ext_fields=)` was added so title, deadline and `ext/plan` go in ONE op with ONE history line (small, backward compatible).
- **T005 (work-session engine).** `app/work_sessions.py`, class `WorkSessions`: start/stop one task at a time (starting B stops A at the same millisecond), check-ins at 15, 45, 90, 150, 210 minutes with a 2-minute no-answer stop, heartbeat file and orphan recovery, manual add/edit/delete with overlap and 24 h checks, pure helpers `split_by_local_day`, `total_ms`, `length_text`. No threads, no web imports, no settings keys; the store is used only through `get_task`, `every_task`, `set_ext`, `warped`. Not wired to the window (T007). 32 new tests with a fake clock. Decisions: manual sessions ARE allowed on a done task (the design says so; the card wording was ambiguous), `start()` is refused for a done task; a prompt appears at the `tick()` that finds the check-in due; recovery without a usable heartbeat closes the orphan at its own start (zero length, no time invented); `start()` ignores open sessions of other devices; a running session cannot be edited by hand; a failed stop keeps the session running except when the task is gone.
- **Verified.** Linux sandbox full pytest after T005: 823 passed, 8 skipped, 11 failed (the same 11 as before: test_5f3_fixes x2, test_chat_sync, test_config_sync x2, test_prompt_templates, test_settings_api x5; not diagnosed, not re-run on the owner's PC); UI 57 passed after T003 (not re-run after T004/T005, no UI change). `run_py.py` OK. **Not run:** GUI, real Firebase, real emulator, any phone check. Rules still NOT published by the owner.
**Folded from (retired to ARCHIVE/retired_sessions/), 2026-11-09:** SESSION_2026-11-09_1651_T003.md, SESSION_2026-11-09_1653_T004.md, SESSION_2026-11-09_1657_T005.md

## Phase 7 build: T006, T007, T011 (2026-11-09; app code changed, no screen yet; rules untouched)
Three tasks, all at level L2 (automated tests only; no GUI, real window, real Firebase or phone check). Contract impact: none for all three (CHG-001 already holds f1 and every `review` / `work` shape).
- **T006 (efficiency math f1 and the completion glue).** `app/task_review.py`: `compute_math` (formula f1; rounding in integers, `(200*num + den) // (2*den)`, because `round()` gives 62 for 62.5), `review_paths`, `format_duration_ms`, `efficiency_text`, `RATING_LABELS`, `ReviewError`, and the glue `complete` (stops the task's running session, then ONE update with `done`, `done_at`, `ext/review/math` and an optional `ext/review/self`), `rate` (writes only `review/self`; `rate(None)` removes it; works on a task finished by an old client), `refresh_math` (after a manual session edit on a done task; writes nothing when the result is unchanged; the history line names the old and the new result). Rating and note are validated BEFORE the session is stopped; a stored `review` module with `v` above 1 is refused before anything is stopped. `eff_pct` is stored uncapped (screens cap at 999); `on_time` is given whenever a deadline exists. After a Reopen, `complete()` keeps the old `self` rating until the owner changes it. Shared vector `completion_efficiency.json` (16 cases, `run_py.py` PASS); 29 tests. Scope escape: `TaskOps.set_done` and `TaskStore.set_done` gained optional `at_ms` and `line` (and `apply_op` follows `op["line"]`) so `review/math.done_ms` can equal `done_at` (R8); defaults unchanged, nothing changes on the wire.
- **T007 (WebAPI methods, ticker, shutdown hook).** `app/gui/web_api.py` gained 12 public methods: `start_work`, `stop_work`, `answer_checkin`, `add_work_session`, `edit_work_session`, `delete_work_session`, `done_task`, `reopen_task`, `set_self_rating`, `edit_task`, `get_done_tasks`, `shutdown_work` (WebAPI now has 71 public methods, was 59; helpers stay private), plus `work` in `get_snapshot` and optional `estimate_min`, `note` on `add_task`. A daemon ticker thread runs every 30 s (`TICK_S`); orphan recovery runs once as soon as the store is ready; `get_snapshot` also calls `tick()` so a late ticker cannot miss a check-in. `main_window.run` calls `api.shutdown_work()` in its `finally` block after `_arm_force_exit()` and before `store.stop()`. Every method returns a dict and turns each refusal into `{ok: False, error}`; `edit_task(task_id, fields)` takes ONE dict of only the changed keys (null or "" clears), because positional optional arguments cannot tell "unchanged" from "clear" through JavaScript; a rating of "" or null on `done_task` / `set_self_rating` means skip / remove. `get_done_tasks` returns `{ok, tasks}`; it uses `review/math` only while it is current (R8), so a task finished by an old client shows no efficiency and its active time comes from the sessions; `migrated` is true when `ext/legacy` exists (the module is passed through for T009); sessions are split by LOCAL day (a session across midnight appears in both days with the same `key`). A failed recalculation after a manual session change on a done task keeps the session and returns a `warning`. One helper `_local_ms` turns page times ("HH:MM" or "HH:MM:SS", this computer's local zone) into UTC ms. 19 tests; the `main_window` order is proven by reading the source text of `run` (no `webview` in the sandbox), not by a real window.
- **T011 (compatibility proof).** `tests/test_compat_matrix.py` (35 tests): a FROZEN replica of the 6C-4 client (`old_view_task`, `old_is_done`, `old_is_visible`, `old_move`; the pre-T003 `view_task` was reconstructed by removing the five T003 keys, and a test guards that the new view kept every old key) run against new data, the four-way matrix (old/new reader by old/new writer), cases M1 to M8 (M2 stale review, M6 higher `v` ignored and never written, M6b a waiting op shows nothing), fixture `tests/fixtures/compat_v2_tasks.json` (8 made-up records), and shared vector `ECOSYSTEM/CONTRACT/test_vectors/compat_matrix.json` (16 cases, `run_py.py` PASS). No app code changed and no bug found, so no `Correction:` and no fix task. Test-side findings recorded in the vector `about`: `set_fields` writes a history line only when given `line`; re-writing a module `v` with the same value is not a change; a new history line is two leaves (`at_ms`, `line`). Android runs the vector later through its own SYNC plan (no CHG, so no SYNC row). The old-client behavior on the phone is proven only by the replica and code reading; the T010 owner checklist covers the real phone.
- **Verified.** Linux sandbox after T011: pytest 906 passed, 8 skipped, 11 failed (the same 11 as before: test_5f3_fixes x2, test_chat_sync, test_config_sync x2, test_prompt_templates, test_settings_api x5; not diagnosed, not re-run on the owner's PC); UI suite 57 passed; `run_py.py` OK (3 KNOWN lines are KD-001). **Not run:** real window (ticker, shutdown hook), real Firebase, real emulator, any phone check. Rules still NOT published by the owner.
- **Planning gap found (T011).** Finishing the last task of a wave left the next wave with a stub card (T008) and `validate.py` makes a stub in the lowest unfinished wave an ERROR, so the T011 session had to write the T008 card (and read it, against START_HERE rule 2). Next time stubs of the following wave are detailed before the last task of the current wave ends; T008 and T012 cards now say so for T009.
**Folded from (retired to ARCHIVE/retired_sessions/), 2026-11-09:** SESSION_2026-11-09_1720_T006.md, SESSION_2026-11-09_1740_T007.md, SESSION_2026-11-09_1810_T011.md

## Phase 7 build: T012, T008, T009 (2026-11-09; legacy migration tool and the first Phase 7 screens; rules untouched)
Three tasks, all at level L2 (automated tests only; no real window, no real Firebase, no phone check). Contract impact: none for all three (CHG-001 already holds the `ext/legacy` v1 shape that the tool writes).
- **T012 (legacy migration tool).** `app/legacy_migration.py` (846 lines) and the thin command wrapper `migrate_legacy.py`: `inventory` (sorts the exported tasks into real-deleted, test, stub, recent-active, old-active and done, and recommends an action, a `done_at` and its source), plan-file checks, `dry_run` (every rule and the exact writes; writes nothing; the default), `apply` (typed phrase `MIGRATE <n> TASKS`, `before.json` backup first, one write per task, stop at the first error, `log.json`, automatic `verify`), `verify`, and `undo` (preview by default, phrase `UNDO <n> TASKS`, touches only nodes whose `ext/legacy.batch` equals the batch). Copy mode creates `m-<old id>` once (re-run says ALREADY, old node untouched); in-place mode marks an ACTIVE task done. It writes `ext/legacy` v1 and an optional `ext/review/self`, never `review/math`, and never invents work time. 66 tests on `MemoryTreeCloud` with invented data (`tests/test_legacy_migration.py`), also under other time zones. Decisions: the tool uses the REAL clock only (a second process cannot see the desktop Time Warp, so "refuse while warped" from the migration design cannot be enforced; the owner runs it with the app closed or unwarped); a plan `note` goes to `review/self.note` when a rating is given, else to `ext/legacy.note`, never both; a changed cell works in copy mode only (in place, importance and urgency never go down); `inventory` will not overwrite an existing plan without `--overwrite`; undo refuses a node that no longer carries this batch (an in-place task is restored whole from `before.json`, so a later edit to it would be lost). Not run against Firebase.
- **T008 (Matrix tab screens).** `webui/app.js`, `index.html`, `style.css` only: the detail panel has Start/Stop work, Done (rating dialog 1 to 5 or Skip, Skip sends an empty string) and Edit (only changed fields are sent; the form sends `date` and `time` together when either changed; a cleared date clears the deadline; an empty title is refused); the running chip gets class `running` (green outline); the top bar shows "Working: title HH:MM:SS"; a check-in dialog follows `work.running` (keyed by session key plus deadline, closes when `checkin_due` ends); the add form has an optional Estimate; every refusal (`ok: false`) is shown as text; the poll does not rebuild an open edit form. 13 new UI tests (UI 57 to 70).
- **T009 (DONE tab).** A ninth tab `done` right after MATRIX: list newest first (title, completed, cell, active time, efficiency capped at 999 %, rating) and a detail panel (created and how, completed, cell, deadline with margin, calendar and active time, sessions per local day, efficiency text that never shows a number without a current review, own rating with note and Clear, history, Reopen, add/edit/delete session, and a migrated-task label with the date source and last known cell). A session over midnight is listed in both days with one key and counted once; Edit prefills the whole session (the API gives HH:MM, so old seconds are dropped). Delete asks a second click. The rating note is sent with the next rating click or Clear (no separate save button). The list refreshes every 2 s only while the tab is active and skips a refresh while a form, a dialog or a focused text box is open; all API text goes in through `textContent`. `get_done_tasks` returns only CLOSED sessions, so a session still running never shows here. 10 new UI tests (70 to 80; the 10 fail on the old v018 UI). Owner steps: `DELIVERABLES/T009_done-tab/README.md` (9 steps) and `DELIVERABLES/T008_matrix-ui/README.md` (7 steps).
- **Verified.** Linux sandbox after T009: pytest 991 passed, 0 failed (dependencies installed from `requirements.txt`; the earlier "11 sandbox failures" were missing packages, and 4 of them passed once installed), UI suite 80 passed. **Not run:** the real pywebview window (all screens, the ticker, the shutdown hook), real Firebase (migration tool, the server-time write), the real emulator rules test, any phone check. Rules still NOT published by the owner. FEATURES F019 to F022 stay at L0 until the T010 check task raises them together.
- **Process notes.** The T012 session detailed the T009 card as planned (gap from T011 closed); the T009 session then had to detail T010 for the same reason (validate refuses a stub in the lowest unfinished wave) and so read the T010 card against START_HERE rule 2. Sandbox test runs leave `CODE/logs/ksm.log` (fails the secret scan) and `tests/ui/node_modules`: delete both before CLOSE.
**Folded from (retired to ARCHIVE/retired_sessions/), 2026-11-09:** SESSION_2026-11-09_1159_T008.md, SESSION_2026-11-09_1210_T012.md, SESSION_2026-11-09_1223_T009.md

