# Retired CHANGELOG entry: Phase 4 (verbatim)

Moved here from ACTIVE_DOCS/CHANGELOG.md in the DOC session of 2026-11-09 (rule: CHANGELOG keeps only the current and previous phase in full).
Wording is unchanged and uses the old terms (Type 1/Type 2, PASSIVE_DOCS).

## Phase 4: Online sync with Firebase (COMPLETE: automated checks and the owner's real-window check done; some manual checks outstanding)
Goal: keep the owner's data (tasks, chat history, audits and scans) also in the owner's own Firebase
Realtime Database, without ever making the app depend on the internet. The local JSON file stays the working copy.
Each kind of data has its own switch in SETTINGS (group "Online copy"), all off by default. Result so far: 289 Python
tests and 32 UI tests pass (Phase 3 ended at 145 and 19): 289 on Linux, and on the owner's Windows machine 286 passed and
3 skipped on purpose. Sub-sessions 4A to 4F were tested against a fake cloud; 4G was the owner's check on the real machine.
- **4A: Switches, rules, layout.** Settings `SYNC_TASKS`, `SYNC_CHAT`, `SYNC_AUDITS_SCANS` (bool, default off,
  marked "restart needed" at the time, changed in 4F-2; the engine is built at start only if a switch is on, and 4C/4D also check each switch live). `firebase/database.rules.json` denies everything by
  default and opens `ksm`, `incoming_tasks` and `ai_responses` to one user id only (placeholder
  `REPLACE_WITH_OWNER_UID`), with light shape checks. `firebase/DATA_LAYOUT.md` documents paths, who writes what, what
  is never uploaded and a one-minute check that the console is not in open "test mode". (The ROADMAP asked for the
  layout in README; a coding session may not edit README, so it lives in `DATA_LAYOUT.md` and README points to it.)
- **4B: Sync engine.** `app/firebase_app.py` is the single place that creates the Firebase app (the bridge and the
  online copy share it). `app/cloud_sync.py` holds the `CloudStore` shape with `MemoryCloud` (tests) and
  `FirebaseCloudStore` (every failure becomes a plain-words `CloudError`), and `SyncEngine`: `record_tasks`, `flush`,
  `pull_tasks`, `queue_record` (redacts keys, validates paths), `status`. Offline changes wait in an outbox kept with the
  sync state in `sync_state.json` in the config folder (atomic writes; a damaged file is set aside as `.corrupt-<time>`;
  outbox capped at 5000, oldest chat/audit/scan records dropped first, never tasks). Conflicts are last-write-wins per
  task; a deletion travels as a delete marker. With no sync history for a task that differs from the cloud, the local
  copy wins. The time of a change is the time the engine first sees it, kept in the state file, so the local task format
  is unchanged.
- **4C: Task sync and first upload.** `app/task_sync.py` subscribes to `TaskStore`; each change goes into the outbox
  on the calling thread and a background thread sends it (retry after 60 s, doubling to 10 min). At start it pulls,
  and only if the pull worked takes a backup, applies the pull and flushes. The task file is copied to
  `data/backups/matrix_data_pro.json.pre-sync-<first-upload|restore>-<time>` and compared byte for byte before the
  first upload and before any pull that changes the local list; if the backup fails or differs, nothing is sent or
  changed. `TaskStore` gained `save_blocked` and `apply_cloud_changes` (applies the pull as a change on the current
  list, skips an added task whose id is already used, restores memory if the save fails). Keys inside task text are
  removed before upload. Switch off means no network call, no backup, no file written, nothing queued.
- **4D: Chat history.** `app/chat_sync.py` saves each user message and AI reply (also from the phone) under
  `ksm/chats/<session>/m000000, ...` (role, text, time; text cut at 20000 characters; keys removed also in the outbox
  file). A session is one app run, and a new one starts after "Clear context", which writes a `marker` message. On
  start the last 20 messages are loaded (newest sessions first, stopping at a clear marker, skipping the running
  session) so the AI remembers earlier chats; a load that finishes after "Clear context" is discarded. Chat is not saved
  on this machine: with the switch off it stays in memory only. `session_history` is capped at 60 lines
  (`config.CHAT_HISTORY_LIMIT`), which closes the old idea about the Groq payload growing. `SyncEngine.flush(prefix)` and
  `pending_count(prefix)` make tasks and chat each send only their own paths, so a switch that is off never sends its data
  because another is on (a follow-up flagged in 4C). `main_window.start_online_copy(store)` builds one shared engine and
  starts both. `firebase/database.rules.json` validates chat rows.
- **4E: Audit and scan history.** `app/record_sync.py` (`RecordSync`) saves each successful strategy audit under
  `ksm/audits/<time_key>` (question, answer, time) and each screen scan under `ksm/scans/<time_key>` (question, answer,
  monitor, model, time), when "Keep audits and screen scans online" is on. Never the image, preview, sizes or the task
  matrix (the audit sends a fixed question label); failed runs are not saved. Answers are cut at 40000 characters,
  questions at 2000; same-second records get a `-NN` suffix; keys are removed by the engine. `WebAPI` takes an optional
  `record_sync` argument and calls two private hooks after a successful result; a hook error is logged and never
  reaches the UI. `start_online_copy` now returns `(task_sync, chat_sync, record_sync)`. `cloud_sync.py` gained only the
  `AUDIT_ROOT` and `SCAN_ROOT` constants; `database.rules.json` validates both paths. 21 new tests (264 Python, 19 UI).
- **4F: Sync status and controls** (five sub-sessions, 289 Python and 32 UI tests at the end):
  - **4F-1, backend.** Three new `WebAPI` methods (methods only, nothing public added). `get_sync_status()` returns
    `{ok, state, label, pending, last_sync, last_error, kinds}`; state is Off (no switch on), Offline, Pending N or Synced,
    each kind counted only if its switch is on, error text redacted, never raises. `sync_now()` asks each switched-on sync
    to send in the background and returns at once (with all switches off it sends nothing and says so).
    `export_cloud_data()` reads tasks, chats, audits and scans from the cloud (all-or-nothing, `SyncEngine.export_all`),
    removes keys and writes `exports/ksm-cloud-export-<time>.json` in the config folder (atomic, owner-only mode, never
    overwrites); it is download only and works with all switches off. 19 new tests. (In that session's offline sandbox 16
    older settings tests failed because packages such as keyring, groq and google-genai could not be installed; the same 16
    failed on the untouched zip, so they were an environment gap, not a regression.)
  - **4F-2, switches live.** The workers already read their switch on every call, so the `restart=True` flag on
    `SYNC_TASKS`, `SYNC_CHAT` and `SYNC_AUDITS_SCANS` was wrong and was removed (help text now "Applies at once"; the
    RESTART badge is gone). One real gap was fixed: turning tasks on while the app runs did nothing until the next task
    change; a private `_apply_sync_switches` now starts the first upload (and the pre-sync backup) at once. Proof: 3 of the
    new tests fail on the old code. Known limit: turning chat on live saves new messages at once but does not load earlier
    history until the next start.
  - **4F-3, header chip.** A small chip next to the clock shows the backend label (Off, Synced, Offline, Pending N),
    refreshed every 2 s without overlapping calls, with a tooltip (last sync time, redacted error, or "Nothing is sent
    online"). A failed call shows "Unknown"; text is set as text, never HTML; theme variables only. 5 new UI tests.
  - **4F-4, MOBILE SYNC panel.** An ONLINE COPY panel with the last sync time, a Sync now button, an Export cloud data
    button (shows "Saved to: <path>" with counts) and the note that nothing is uploaded unless a switch is on. Buttons are
    disabled while a call runs; a missing method, rejected call or odd answer becomes a message. 7 new UI tests.
  - **4F-5, themes.** Chip and panel rendered in all four themes (and a 700 px window) in headless Chromium with a fake
    `pywebview.api`. One bug: in the slate (light) theme the status colours were too pale for 10 px text (Synced 3.02:1,
    Pending 3.82:1, success message 3.45:1). Fixed by darkening `--good` to #157a44 and `--warn-bright` to #8f5a0a (now
    4.72, 5.06 and 5.39); the other themes were already 6.4:1 or better. One new UI test checks all three status colours
    reach 4.5:1 in every theme; it fails on the old CSS. Left as is: slate `--text2` is 4.23:1 on the second panel colour.
- **4G: Owner's real-world check (2026-10-28).** The owner ran both suites on Windows. UI: 32 of 32 passed. Python: 285 passed,
  3 skipped on purpose, 1 failed. In the real window: the header chip changed correctly (Off, Synced, Off); the MOBILE SYNC
  panel was correct and readable in the slate theme; the three Online copy switches applied at once with no restart note; the
  Firebase console rules were already locked (not open test mode); tasks were uploaded and are visible in the console; Sync now
  and Export cloud data both worked and the export file is on disk and opens; the terminal showed no red errors.
  - **4G-1, test fix (no app change).** The one failure was `test_second_start_with_lost_sync_state_is_still_idempotent`: it
    compared the task file's bytes with text using `\n`, but Windows text-mode writes give `\r\n`. The assertion in
    `tests/test_task_sync.py` (line 130) now maps `\r\n` to `\n` first, so it still checks content and `indent=4` formatting but
    not the operating system's line ending. No file under `app/` changed. Proof: with Windows newlines simulated on Linux the
    old assertion failed and the new one passed. The owner's rerun on Windows: 286 passed, 3 skipped, 0 failed.
**Correction (if any):** the ROADMAP planned 4C's check as "all 145 earlier tests still pass"; the real count at that
point was 184 (145 passed + 1 skipped at 3G, then +3 in 4A and +35 in 4B). Nothing was wrong in the code; the ROADMAP line was reworded.
**Checked on the owner's machine in 4G:** the list in the 4G entry above (real window, real Firebase project, real Windows
test run). `data/matrix_data_pro.json` stayed byte-identical through all automated testing.
**Still not verified (not reported by the owner in 4G; the list is in STATE.md):** the shipped rules file itself (the owner
confirmed the console is not in open test mode; whether it is `database.rules.json` with the owner's user id was not
recorded, and no emulator test exists, planned for 5A); a real Groq chat with loaded history and Clear context; a real
Gemini audit or screen scan appearing under `ksm/audits` and `ksm/scans`; the backup file in `data/backups/`; adding and
deleting a task and an offline add reaching the cloud; a real phone app. The Phase 2 and Phase 3 manual items are also still
open. The old exposed keys from before Phase 1 still need to be rotated; Phase 4 does not do that.
**Net result:** with the switches on, tasks, chat history, audits and screen scan answers reach the owner's own database
(tasks and chat also come back after a restart); with them off nothing leaves the machine. The header chip shows the state,
the MOBILE SYNC panel offers Sync now and Export cloud data, and the switches act at once. Task upload, Sync now, Export and
the status display are proven on the owner's real machine; chat, audit and scan upload are proven against a fake cloud only.
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/):** SESSION_2026-10-27_0613_4A.md,
SESSION_2026-10-27_0629_4B.md, SESSION_2026-10-27_0945_4C.md, SESSION_2026-10-27_0950_4D.md
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-10-28:** SESSION_2026-10-27_1410_4E.md,
SESSION_2026-10-27_2015_4F1.md, SESSION_2026-10-27_2230_4F2.md, SESSION_2026-10-27_2330_4F3.md,
SESSION_2026-10-27_2345_4F4.md, SESSION_2026-10-28_0010_4F5.md
**Folded from (retired to PASSIVE_DOCS/retired_session_notes/), 2026-10-28 01:00:** SESSION_2026-10-27_2110_4G1.md
