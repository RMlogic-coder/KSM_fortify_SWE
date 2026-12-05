# KSM: Karauli Shankar Mahadev, Central Command

**Last updated:** 2026-11-09 19:10

> **Migrated 2026-11-08 to pipeline template v001.** Old terms: Type 1 session = WORK mode, Type 2 session = DOC mode, Tier A notes = `ACTIVE_DOCS/sessions/`, Tier B docs = `ACTIVE_DOCS/` (this file), PASSIVE_DOCS = `ARCHIVE/`, RULEBOOK = `START_HERE.md` + `ACTIVE_DOCS/PROJECT_RULES.md`. History below is unchanged and still uses the old terms.


## What this project does
A personal desktop task manager built on a 3x3 Eisenhower matrix (Importance 1-3 by Urgency 1-3).
An AI chat assistant (Groq) turns conversation into scored tasks, a strategy officer (Gemini) audits
the matrix, and a screen-scan tool (Gemini vision) describes what is on screen. Urgency rises
automatically as deadlines approach. Optional Firebase sync lets a phone app send tasks in and get
the AI's reply back. Since Phase 6 Firebase is the one source of truth for tasks (the PC app is a client with a local cache), and chat history, audits and screen scan answers
are also kept online by default (a switch for each kind, text only, never the image).

## Current status
Phases 1, 2, 3 and 4 complete. Phase 2 added data-file protection, visible mobile-sync errors, clean prompts, a hardened
parser, a calmer UI and tests. Phase 3 added the SETTINGS tab and one common, upgrade-proof place for keys and settings (a
later fix, 3G, repaired a real-window failure the tests could not see; see the CHANGELOG correction). Phase 4 added the
online copy: tasks, chat history, audits and screen scan answers can be copied to the owner's Firebase database (tasks and
chat also restored from it), all off by default, switches that act at once, a sync status chip in the header and a Sync now /
Export cloud data panel on the MOBILE SYNC tab. Tests: 560 Python in the last sandbox run (Phase 4 ended at 289: 286 passed and 3 skipped on purpose on Windows) and 55 UI
tests pass. The owner checked the chip, the MOBILE SYNC panel, the switches, the locked Firebase rules, task upload, Sync now
and Export in the real window (4G). Chat, audit and scan upload were tested with a fake cloud only; some manual checks
are still outstanding (see STATE.md). Phase 5 (shared configuration in Firebase: prompts and all settings except API keys, desktop first) is closed (2026-11-01, owner's decision; the last fixes, 5F3, are not yet retested on the owner's PC): 5A (prompt blocks, setting scopes, rules), 5B (prompt library), 5C (settings in Firebase) and 5D (the AI reads the prompt library; one live listener feeds prompts and settings) and 5E (the PROMPTS tab, scope badges and shared status in SETTINGS, theme saved per device) are built; 5F (the owner's real-window check on Windows with live Firebase) found six defects, all fixed (5F1, 5F3); **Phase 6 (Firebase as the one truth for tasks) is closed for the owner's narrowed scope 6A to 6C (2026-11-02): a stable Python desktop app.** 6A locked the v2 data layout in `firebase/DATA_LAYOUT.md` and wrote the new rules in `firebase/database.rules.json` (100 of 100 cases pass in the real emulator; the rules are NOT published in the Firebase console). 6B made tasks live in Firebase: an operation layer with an offline queue (`app/cloud_tasks.py`), `TaskStore` as a cache fed by a live listener (`app/data_store.py`), a one-time migration that has been run on the owner's Firebase (`migrate_v2.py`; do not run it again; `ksm/meta.schema` is 2), and automatic escalation computed from the deadline (Warp never writes). 6C gave chat, audit and scan records a UTC `time` and a `device` field, removed the "Keep tasks online" switch (tasks are always online) and made chat history and audit/scan uploads default to on. The owner's check on the PC passed on 2026-11-02 (6C-4): 707 Python tests passed and 4 skipped (711 in all), 57 UI tests passed, and a real chat, a Clear context marker, an audit, a screen scan (text only) and a restart were checked against live Firebase. Not proven: a Wi-Fi drop, `auto-1w` live. The web app, the Android app, the real-device check and retiring the old phone bridge (6D to 6H) are deferred by the owner. Detail: CHANGELOG "Phase 6". The sections "Planned architecture" below describe plans; the desktop parts of Phases 5 and 6 are built, the web and Android parts are not.
Detail: CHANGELOG.md. Next work: ROADMAP.md.
**Working method (2026-11-09):** the project is scope `py` of the `KSM_ECOSYSTEM` master zip (PY desktop, ANDROID, WEB placeholder, ECOSYSTEM master). Code is unchanged since 6C-4 except the Phase 7 backend (T003 to T007, no screen); the migration is recorded in CHANGELOG "Pipeline migration and ecosystem". **Phase 7 (2026-11-09):** planned (Done tab, work timer, efficiency, editing; design in `reference/PHASE7_DESIGN.md`); T002 to T009, T011 and T012 are built: the rules file now has versioned `ext` slots (per task and per owner), documented in `DATA_LAYOUT.md` "Extension slots" and CHG-001, still to be published by the owner; `app/task_ext.py` and `TaskStore` read and write them, `TaskStore` can mark done, reopen and edit tasks, `app/work_sessions.py` holds the work-timer engine, `app/task_review.py` the efficiency math (formula f1) and the completion glue, and `WebAPI` (71 public methods) has the work-timer, Done/Reopen/rating, edit and done-list methods with a 30 s ticker and a shutdown hook; `tests/test_compat_matrix.py` proves old and new clients coexist. Since T008 and T009 the window has the new screens: Matrix has Start/Stop work, Done with a rating, Edit and a "Working:" bar with check-in dialogs, and a DONE tab (9 tabs now) lists completed tasks with full detail; T012 added the legacy migration tool `CODE/migrate_legacy.py` (not wired into the app, never run against Firebase). These screens are proven only by the jsdom suite (UI 80 passed, pytest 991 passed); nobody has seen them in a real window, and the new rules are still unpublished. T010 (check and owner checklist) and T013 (migration session with the owner) remain. `CODE/README.md` is an older user-facing readme (7 tabs, 145 tests, local task file) and is out of date; this file and PROJECT_MAP.md are the current description.

## Current architecture (high level)
- `CODE/main.py`: entry point, calls `app.gui.main_window.run`
- `app/settings_store.py`: the common store: config folder, OS keychain (`keyring`) or owner-only file, order of
  winners (env var, saved, old `.env`, default), validation, imports, backup, history, `redact_text`
- `app/settings_tests.py`: read-only Test buttons for Groq, Gemini and Firebase (fake clients in tests)
- `app/config.py`: all settings and paths as plain attributes; `reload()` re-reads them from the store
- `app/data_store.py` (rewritten in 6B-2): `TaskStore`, a CACHE of Firebase `ksm/tasks` fed by a live listener (it reads `ksm/meta/schema` first; below 2 it shows no tasks and the "migration needed" banner); every change goes through `cloud_tasks`; manual migration (up only, one importance step); computed urgency on screen (`escalation_for`) and `run_auto_escalation()` that saves it (real clock, never while Warp is not zero); cache `tasks_cache.json` and queue `task_ops_queue.json` in the config folder; a damaged file is kept as `*.corrupt-<timestamp>`
- `app/cloud_tasks.py` (6B-1): `TaskOps`, field-level task writes (add, move by transaction, delete marker, done, history, set, escalate) with an offline queue; `updated_at` from the server clock; no public method raises
- `app/migration_v2.py` and `migrate_v2.py` (6B-3): the one-time move of the tasks to the v2 layout (`--dry-run`, default, `--fresh`); already run; a second run prints `[ALREADY]`
- `app/ai_assistant.py`: Groq chat, trigger phrase, `render_prompt`, strict extraction, `parse_tasks`
- `app/strategy_officer.py`: Gemini matrix audit (prompt in `prompts/strategy_audit.txt`)
- `app/prompt_templates.py` (Phase 5A): the four role templates (locked and editable blocks), the block-file parser, `assemble()`, `fill()`, `wire_problems()`; the default prompt callers read through it
- `app/prompt_store.py` (Phase 5B): the prompt library (save, versions, restore, reset, seed, guard rules, cache `prompts_cache.json`); the AI modules reach it only through `prompt_use`
- `app/prompt_use.py` (Phase 5D): the one door for prompt text (`built`, `text`, `notes`); falls back to the shipped text and warns when the online text is not in use
- `app/shared_settings.py` (Phase 5C): COMMON and PER-DEVICE settings in `ksm/config` (seed, live apply, per-key conflict check, outbox `shared_settings_state.json`, device registry)
- `app/config_sync.py` (Phase 5D): `ConfigSync`, the one live listener on `ksm/config` feeding the prompt library and the shared settings; started and stopped by `main_window`; a 15 s watchdog replaces a listener whose thread died; closing is time-limited (5F3)
- `app/screen_analyzer.py`: capture (mss/Pillow), resize, Gemini vision call, one retry on transient errors
- `app/firebase_bridge.py`: optional listener on `incoming_tasks`, `run_bridge_safely`, reply to `ai_responses`; keeps its listener, has `stop()` and a watchdog that reopens a dead listener (5F3)
- `app/single_instance.py` (5F3): refuses a second copy of the app (local port 47653); `main_window` ends the process 6 s after the window closes if anything is still alive
- `app/firebase_app.py`: the one place that creates the Firebase app (shared by the bridge and the online copy)
- `app/cloud_sync.py`: the online-copy engine for chat, audits and scans: `CloudStore` (fake `MemoryCloud`/`MemoryTreeCloud` and real `FirebaseCloudStore`, with `update` and `transaction`), offline outbox and state in `sync_state.json`, key removal, prefix flush, UTC and `<UTC stamp>-<deviceId>` key helpers (6C-1). It no longer handles tasks (6B-3). `app/task_sync.py` was deleted in 6B-2.
- `app/chat_sync.py`: saves chat messages per session (key `<UTC stamp>-<deviceId>`, each message with `role, text, time` in UTC and `device`) and loads the last 20 on start across devices (respects "Clear context", which writes a `marker` message)
- `app/record_sync.py`: saves each successful audit and screen scan answer (`question, answer, time` in UTC, `device`, scans also `monitor, model`; never the image or the task matrix)
- `app/logger.py`: rotating file log plus in-memory ring buffer for the Debug tab; removes saved keys from every line
- `app/gui/main_window.py`: builds the pywebview window, starts the Firebase thread, starts the online copy (`start_online_copy`), wires the reply sink
- `app/gui/web_api.py`: every public method is callable from JS (includes `get_sync_status`, `sync_now`, `export_cloud_data`, and since Phase 5E the `prompt_*`, `config_status` and `get_theme` methods behind the PROMPTS tab); long calls run in threads and the page
  polls; mobile messages are queued while the chat is busy
- `app/gui/webui/`: index.html, style.css, app.js (9 tabs including DONE, PROMPTS and SETTINGS, 4 themes, warning banner, sync status chip in the header, ONLINE COPY panel on MOBILE SYNC)
- `prompts/`: four prompt files in block format (`@@@ block <id> <editable|locked>` markers; a file not matching the code's layout is refused); placeholders `{USER_NAME}`, `{ASSISTANT_NAME}`, `{USER_PROFILE}`, `{TRIGGER_PHRASE}`
- `firebase/`: `database.rules.json` (deny by default, owner only; paste into the Firebase console) and `DATA_LAYOUT.md` (paths, who writes what, what is never uploaded)
- `data/matrix_data_pro.json`: the owner's OLD local task file; since 6B-2 the app no longer reads or writes it (tasks live in Firebase); it was the source of the 6B-3 migration; keep it and `data/backups/matrix_data_pro.pre-6B3-*.json` as backups
- `tests/`: pytest backend suite (711 tests; on the owner's Windows PC 707 pass and 4 are skipped on purpose) and `tests/ui/` jsdom front-end checks (57 tests); tests use a temporary config folder and never touch the real keychain; `tests/__init__.py` plus a `sys.path` line in `tests/conftest.py` keep the project's `tests` folder from being shadowed by another package

## Planned architecture (Phases 5 and 6) - desktop parts BUILT (Phase 5 closed 2026-11-01, Phase 6 narrowed scope 6A to 6C closed 2026-11-02); web and Android parts NOT BUILT
Everything in this section is a plan agreed with the owner on 2026-10-28. Code wins over this section. Built: prompts and settings in Firebase (Phase 5) and the desktop side of the Phase 6 task layout (tasks live in Firebase). Not built: the website, the Android app and retiring the old phone bridge (6D to 6H, deferred by the owner). Details: ROADMAP.md (Phase 5, Phase 6) and `CODE/firebase/DATA_LAYOUT.md`.

### Principles (owner decisions)
1. One person, one Firebase project, one owner sign-in. Rules allow only the owner's user id.
2. Offline first: every client must open and work with no internet; the cloud catches up later. An AI call and start-up never wait for the network.
3. Keys never go to Firebase and never into hosted web files. Each device holds its own keys.
4. Free Firebase plan only (no Cloud Functions, no server of our own).
5. Common environment: prompts and all settings live in Firebase (`ksm/config`), on by default. Only the API keys and the four settings needed to reach Firebase stay out.
6. Prompts: lock the wire, edit the rest. Only what the program searches for or reads, and the format the parser reads, is locked and ships with the program. Everything else is editable and lives in Firebase.
7. Every setting has one scope: COMMON (Firebase, one value for all clients), PER-DEVICE (Firebase, one value per device), LOCAL ONLY (needed to reach Firebase) or SECRET (API keys, never in Firebase).
8. Finish the desktop project first (Phase 5). The web and Android apps (Phase 6) come after.

### Order of work
| Phase | What | Status |
|---|---|---|
| 1 to 4 | Baseline, reliability, Settings tab and keys, online copy of data | Complete |
| 5 | Shared configuration in Firebase: prompts and settings, desktop first (5A to 5F) | closed 2026-11-01 (5F3 retest pending) |
| 6 | Several devices write tasks directly; web app and Android app; AI on each device (6A to 6H) | Started 2026-11-01; scope now 6A to 6C (desktop); 6A done, 6B-1 next; 6D to 6H deferred |

### Where each kind of data lives
| Data | Today (Phases 1 to 4) | After Phase 5 | After Phase 6 |
|---|---|---|---|
| Tasks | Local file is the working copy; copy in `ksm/tasks` (switch) | same | Firebase is the truth; local file is a cache and backup |
| Chat history | Memory; copy in `ksm/chats` (switch) | same | `ksm/chats`, written by any device |
| Audits, scan answers | Memory; copy in `ksm/audits`, `ksm/scans` (switch) | same | same (scans desktop only) |
| Prompts, editable blocks | Files in `prompts/` | `ksm/config/prompts` + `ksm/config_versions` (switch, on by default) | same |
| Prompts, locked blocks | Inside the prompt files | Ship with the program, never in Firebase | same |
| Common settings (names, profile, model names, upload switches, versions kept) | Config folder `settings.json` | `ksm/config/settings` (switch, on by default); `settings.json` keeps the offline copy | same |
| Per-device settings (screen tuning, log level, data file name, theme) | Config folder (theme: browser storage) | `ksm/config/devices/<deviceId>/settings` | same |
| Local-only settings (Firebase on/off, database URL, service account path, "keep settings online", device id) | Config folder | same (cannot be in Firebase) | same |
| API keys | OS keychain | same | each device: keychain, Android secure storage, browser storage; never Firebase |
| Firebase service account | Config folder `firebase/` | same | desktop only |
| Phone messages | `incoming_tasks`, `ai_responses` | same | retired |
| Debug log, time-warp | Local only | same | same |

### The desktop after Phase 5 (components)
```
                 Firebase Realtime Database (owner only)
   ksm/tasks  ksm/chats  ksm/audits  ksm/scans  ksm/meta                      (Phase 4)
   ksm/config/{settings, devices, prompts, prompt_active}   one live listener         (Phase 5, new)
   ksm/config_versions/prompts/...                 old versions, not listened (Phase 5, new)
   incoming_tasks  ai_responses                                              (old phone path)
                              ^   firebase-admin, service account, one shared app
 -------------------------------------------------------------------------------
  Desktop app (Python + pywebview)
   UI (HTML/JS tabs incl. new PROMPTS; Settings with badges) <-> web_api.py (methods only)
        |- TaskStore ........ local file, auto-escalation
        |- AIAssistant ...... Groq chat + extraction     --\
        |- StrategyOfficer .. Gemini audit                 |-- ask prompt_store for their prompt (in-memory copy)
        |- ScreenAnalyzer ... Gemini vision              --/
        |- prompt_store.py (new) <- prompt_templates.py (locked blocks, templates, wire checks) + shipped files
        |- shared_settings.py (new) <-> settings_store.py (scope per setting; env var, saved, .env, default)
        |- cloud_sync / task_sync / chat_sync / record_sync (outbox, switches)
  Local: data/matrix_data_pro.json, data/backups/, config folder (settings.json, keychain,
         sync_state.json, prompts_cache.json, exports/), logs/ksm.log
```

### How a prompt is built (Phase 5)
1. The role (`chat`, `task_extraction`, `audit`, `screen_scan`) names a template in code: an ordered list of blocks, each LOCKED or EDITABLE.
2. `ksm/config/prompt_active/<role>` says which stored prompt is in use (more than one per role is allowed).
3. For each block in order: locked = shipped text; editable = the Firebase text if it is on and passes the guard rules, otherwise the last good local copy, otherwise the shipped text.
4. At the insert point the `extra` block and the owner's own blocks are added, sorted by their order, just before the last locked block.
5. The blocks are joined and the placeholders `{USER_NAME}`, `{ASSISTANT_NAME}`, `{USER_PROFILE}`, `{TRIGGER_PHRASE}` are filled.
6. Self-check: the chat prompt must contain the literal trigger phrase; the extraction prompt must contain `DUPLICATE_DETECTED` and the five labels the parser reads. If not, the shipped default for that role is used and a warning is shown.
7. The result is kept in memory and rebuilt only when a block, the active choice or a placeholder value changes, so an AI call never waits for the network.
8. Guard rules (on save and again at use): an editable block may not contain the literal trigger phrase (it uses `{TRIGGER_PHRASE}`), and for task extraction not `DUPLICATE_DETECTED` or the output labels; size limits; no key text.
9. With the switch off nothing is read from or sent to Firebase and the shipped prompts are used, as today.

### How settings in Firebase work (Phase 5)
Each installation has a random device id (`device.json`) and a registry entry `ksm/config/devices/<deviceId>`. A COMMON setting
is one value for all clients (`ksm/config/settings/<KEY>`); a PER-DEVICE setting is one value per device
(`ksm/config/devices/<deviceId>/settings/<KEY>`). A setting is saved locally at once and sent to Firebase (outbox when
offline). A change that arrives from Firebase updates the saved local value and applies live (only `DATA_FILE_NAME` and
`DEBUG_UI` need a restart). Two clients changing the same setting: the transaction checks `updated_at`; the later writer is
told and the first value wins. An environment variable still wins on its device and is never uploaded. A LOCAL ONLY setting or
an API key can never be written under `ksm/config`: the rules list the keys by name for each scope.

### The three apps after Phase 6 (components)
```
        Desktop (Python)        Website / PWA (Firebase Hosting)        Android app (same web code, Capacitor)
        firebase-admin          Firebase JS SDK, Google sign-in         Firebase JS SDK, native Google sign-in
              \                         |                                  /
               +----------- Firebase Realtime Database (rules: owner only) -----------+
                 ksm/tasks/<id>(+history map)  ksm/chats  ksm/audits  ksm/scans
                 ksm/config/...  ksm/config_versions/...  ksm/meta
   Each client: own offline queue, own AI keys on the device, AI chat and audit run on the device that asks.
   Screen Scan: desktop only.
```
How tasks stay correct with several writers (full list in ROADMAP Phase 6 and DATA_LAYOUT "Phase 6 layout"): unique ids from
Firebase push keys; only the changed fields are written; importance and urgency only go up (transaction plus a rule that
refuses a lower value); history is a map of entries; a delete is a marker; urgency escalation is computed the same way by
every client; time comes from Firebase's clock; the local copy is a cache and never uploaded as a whole. Owner decisions of 2026-11-01: stored times
are UTC and shown in local time (replacing the earlier India Standard Time rule); finishing a task sets a `done` state instead of deleting it; chat,
audit and scan uploads default to on (built in 6C-3). The rules for this layout exist and are tested (6A); the desktop code that follows them is built (6B and 6C).

### Security model
- Rules: deny by default; read and write only for the owner's Firebase user id (already set in `database.rules.json` since 6A; the Phase 6 rules also check the shape of every record and are tested by 100 emulator cases; publish them in the console only after the owner decides, see STATE.md).
- `ksm/config/settings` and each device's `settings` accept only the named keys of their scope, so an API key or a LOCAL ONLY setting cannot be stored there. The API keys are never in Firebase; the owner may ask for an opt-in later (ROADMAP Phase 5, open question 2).
- The desktop uses the service account and bypasses rules, so client-side checks and tests protect the data from a desktop bug.
- Web and Android use the owner's sign-in, so the rules apply to them. The web API key is public by design and is restricted to the hosting domain.
- Redaction: saved keys are removed from every text before it is uploaded or written to the outbox.
- User name and profile text (common settings) go to the owner's own private Firebase by default; the local switch `SYNC_SETTINGS` turns settings sync off on a device.
- The Spark plan has no automatic database backup: keep the desktop's local backups and the Export button.
- Still to do by the owner: rotate the keys exposed before Phase 1. (The console rules were confirmed equal to the v2 file on 2026-11-09, D018; the NEW rules with `ext` still have to be published once.)

### Where to read more
| Question | File |
|---|---|
| What is the state now and what is next | `ACTIVE_DOCS/STATE.md` |
| Phase scopes, sub-sessions, checks, open questions | `ACTIVE_DOCS/ROADMAP.md` |
| Firebase paths, who writes what, setting scopes, prompt blocks, rules | `CODE/firebase/DATA_LAYOUT.md` |
| How to run a session | `../START_HERE.md` (master root) |
| Project-specific rules, guardrails, what not to touch | `ACTIVE_DOCS/PROJECT_RULES.md` |
| Where code lives, test map, hot files | `ACTIVE_DOCS/PROJECT_MAP.md` |

## Settings and keys
Settings and API keys live outside the project, so replacing the project folder never loses them. Config
folder: `%APPDATA%\KSM`, `~/Library/Application Support/KSM` or `~/.config/ksm` (override: `KSM_CONFIG_DIR`).
Keys are in the OS keychain; settings in `settings.json`; the Firebase file in `firebase/`. An old `.env` or
`serviceAccountKey.json` in the project is offered for one-click import and is never modified.

## Online copy (Phase 4; changed in Phase 6)
**Since Phase 6 (2026-11-02): tasks are always online (Firebase is the one truth, there is no "Keep tasks online" switch), and chat history and audits/screen scans are ON by default.** The "Online copy" group in SETTINGS has switches for keep chat history online, keep audits and screen scans online, keep prompts online and keep settings online. A value saved on the PC or already in Firebase keeps winning over the default. Each switch acts at once, with no restart.
Changes wait in an outbox or queue and are sent when the network allows; a cloud failure never reaches the UI or blocks a
change. Text sent online first has saved keys removed. Never uploaded: API keys,
the service account file, the debug log, screenshots (audits and scans save text only; the text of a scan describes what was on screen). The task file `data/matrix_data_pro.json` is no longer read; it is backed up before the migration (`data/backups/`). *Original Phase 4 wording, kept visible:* three switches (tasks, chat, audits/scans), all off by default, local files the working copy, only the desktop writes tasks.
Status and controls: a chip in the header shows Synced, Pending N, Offline or Off; the MOBILE SYNC tab shows the last sync
time, a Sync now button and an Export cloud data button, which writes a JSON file (keys removed) to the `exports/` folder
inside the config folder. Layout, rules and the check that the Firebase console is not in open test mode:
`CODE/firebase/DATA_LAYOUT.md`.

## Data flow (chat to task)
chat -> `AIAssistant.chat` -> reply contains "task addtion initiated" -> `validate_and_extract`
(low temperature, strict format) -> `parse_tasks` -> `TaskStore.add_task(origin="AUTO")`, one task at a
time so one failure does not drop the others. Mobile messages take the same path via the queue.

## Setup / running
```bash
cd CODE
python -m venv .venv && source .venv/bin/activate   # Windows: .venv\Scripts\activate
pip install -r requirements-dev.txt                  # requirements.txt if you do not need tests
python main.py           # then open the SETTINGS tab and add your Groq and Gemini keys (no .env needed)
python -m pytest -q                       # backend tests
cd tests/ui && npm install && npm test    # front-end tests (needs Node.js)
```
Full original setup notes (Linux WebKitGTK, Firebase) are in `CODE/README.md`.

## Where things live
- `CODE/`: source of truth (code wins over docs)
- `ACTIVE_DOCS/STATE.md`: read first in any session; `PROJECT_RULES.md` right after; `QUEUE.md` and `tasks/` hold the planned work
- `ACTIVE_DOCS/sessions/`: raw session notes not yet folded
- `ACTIVE_DOCS/`: README, CHANGELOG, ROADMAP, DECISIONS, PROJECT_MAP
- `DELIVERABLES/`: one usable output per finished task

## Contributing
See `../START_HERE.md` (master root) and `ACTIVE_DOCS/PROJECT_RULES.md` before any change.
