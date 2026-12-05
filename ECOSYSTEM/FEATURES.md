# Feature ledger

Last updated: 2026-11-09 18:10

One row per feature the owner can see. Columns: ID | Feature | Ref (reference platform) | py | android | web | Notes. Levels and `n/a`: see README.md.
**Starting levels are estimates made on 2026-11-08 from the platforms' STATE, PARITY_TABLE and test counts. Nobody re-ran anything for this ledger.**
Correct them in an ecosystem session; raise L3 only for what the owner confirmed. A new feature = a new row (next free F###).

| ID | Feature | Ref | py | android | web | Notes |
|---|---|---|---|---|---|---|
| F001 | Matrix view: 3x3 grid, task chips, URGENT NOW and TO-DO panels | py | L2 | L2 | L0 | android: A4, installed on phone (A5) |
| F002 | Add task, task details and history | py | L2 | L2 | L0 | form defaults: deadline 23:59:59, local date |
| F003 | Move a task up one importance step (imp and urg never go down) | py | L2 | L2 | L0 | rules reject a lower value; android uses a transaction |
| F004 | Delete as marker; done and reopen state | py | L2 | L2 | L0 | no done/reopen BUTTON on either platform yet (data exists); py button planned in Phase 7 (PY T004, T008) |
| F005 | Auto-escalation (24 h: urgency 3; 7 d: urgency 2; keys auto-24h, auto-1w) and Warp testing | py | L2 | L2 | L0 | py: auto-1w live check still an owner check |
| F006 | Offline operation queue, each write arrives exactly once | py | L2 | L1 | L0 | android A6 owner check (offline add, Wi-Fi drop) pending; py 5F3 only proven with fakes |
| F007 | Sync chip (Off / Synced / Pending N / Offline) and banner | py | L2 | L2 | L0 | |
| F008 | AI chat (Groq), trigger phrase, strict task extraction, duplicate check | py | L2 | L1 | L0 | KD-001 (odd spaces); android phone chat issue 2026-11-08 not confirmed fixed |
| F009 | Chat history online, clear-context marker, resume after restart | py | L2 | L1 | L0 | |
| F010 | Strategy audit (Gemini), saved online | py | L2 | L1 | L0 | |
| F011 | Screen scan: image to text (Gemini), text saved online, never the image | py | L2 | L1 | L0 | android: scan = gallery/camera/share image (phone-way), no capture of other apps |
| F012 | Settings screen: scopes COMMON / PER-DEVICE / LOCAL ONLY / SECRET, masked secrets, validation | py | L2 | L1 | L0 | |
| F013 | Shared settings in `ksm/config` and device registration, live listener | py | L2 | L1 | L0 | KD-002, KD-003 |
| F014 | Settings import (.env), backup, restore, history | py | L2 | L1 | L0 | android: no old desktop .env on a phone, paste or file |
| F015 | PROMPTS editor: locked and editable blocks, versions, conflicts, Set in use, Preview | py | L2 | L1 | L0 | trigger phrase must stay in the prompt (live error) |
| F016 | MOBILE SYNC panel, SYNC NOW, export cloud data, debug log | py | L2 | L1 | L0 | |
| F017 | Four themes, live clock, top bar | py | L2 | L1 | L0 | |
| F018 | Owner-only access: Firebase rules, sign-in | py | L2 | L2 | L0 | py uses a service account (bypasses rules); android signs in as the owner (email and password); rules file lives in PY/CODE/firebase |
| F019 | DONE tab: completed tasks with created (when, how), completed, cell at completion, work days and hours, efficiency, own rating, history, Reopen | py | L2 | L0 | L0 | planned PY Phase 7 (T004, T006, T007, T009); android: data exists (done, done_at) but no screen; needs a CHG-based SYNC plan later; T010 2026-11-09: py L2 (DONE tab jsdom suite 80 passed, TaskStore/WebAPI tests, pytest 991 passed); real window NOT checked (owner checklist steps 9-15, 22). |
| F020 | Work sessions: start/stop timer per task (one at a time), check-ins, manual sessions, crash recovery | py | L2 | L0 | L0 | planned PY Phase 7 (T005, T007, T008); stored in `ext/work`; T010 2026-11-09: py L2 (engine, WebAPI, ticker, `shutdown_work` tested; pytest 991 passed); real timer, close and kill recovery NOT checked (owner checklist steps 4-6, 16-19). |
| F021 | Completion review: calculated efficiency (f1) and the owner's own 1-5 rating | py | L2 | L0 | L0 | planned PY Phase 7 (T006); stored in `ext/review`; formula in CHG-001; T010 2026-11-09: py L2 (`task_review.py`, vector `completion_efficiency` PASS 16 cases); rating and efficiency on screen NOT checked in a real window (steps 9, 11, 23). |
| F022 | Edit an active task (title, deadline, estimate, note) | py | L2 | L0 | L0 | planned PY Phase 7 (T004, T008); imp and urg stay up-only; T010 2026-11-09: py L2 (TaskStore/WebAPI tests, UI suite); real window NOT checked (step 7). |
| F023 | Extension slots: versioned `ext/<module>` task data, older clients keep working | py | L2 | L0 | L0 | CHG-001: rules file and contract text done and tested (simulator 134 of 134; real emulator NOT run; rules NOT published yet); py code is T003; android reads known keys only today (code reading, not tested). py L2 now covers the rules AND the generic code layer (T003: `task_ext.py`, `set_ext`, tolerant reader, vector `task_ext_read.json`, 65 tests); no screen uses the slots yet; frozen-old-client proof is T011 |
| F024 | Compatibility contract: old and new app versions share one Firebase (CC1-CC10, four-way test matrix, `ksm/ext` for future models) | py | L2 | L0 | L0 | PY Phase 7: T002 rules + contract text, T003 reader/writer, T011 proof built (frozen old-client test, vector `compat_matrix.json`); Android has not run the vector; policy in `CONTRACT/COMPATIBILITY.md` |
| F025 | Legacy migration: bring old deleted tasks into the DONE tab, chosen by hand (plan file, dry run, undo) | py | L2 | L0 | L0 | planned PY Phase 7 (T012 tool, T013 owner session); plan in `PY/ACTIVE_DOCS/reference/LEGACY_MIGRATION.md`; android needs nothing (hides done tasks); T010 2026-11-09: py L2 (tool `migrate_legacy.py` built, 66 tests on the in-memory cloud); NEVER run against Firebase (T013 with the owner). |
