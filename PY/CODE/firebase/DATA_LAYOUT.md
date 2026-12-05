# Firebase data layout and rules (Phase 4; the tables below are the OLD schema 1, the live layout is "Phase 6 layout (v2)" further down)

**Correction 2026-11-02 (Type 2 session after 6C-4):** the first table below describes Phase 4 (schema 1). Since 6B-3 the owner's Firebase is on schema 2: tasks follow "Phase 6 layout (v2)" (`updated_at` server clock, `history` as a map, UTC times, no `id`), chat, audit and scan records carry `device` and a UTC `time` (6C-1), and there is no "Keep tasks online" switch (6C-2; tasks are always online). The Phase 4 text is kept so the change stays visible.

This folder holds files for the owner's own Firebase project. Nothing here is a secret. The service account
key is never stored in the project; it lives in the config folder (SETTINGS tab, Mobile sync).

## Where each kind of data goes
All objects are keyed by id (Realtime Database handles arrays badly). Times are the app's local
`YYYY-MM-DD HH:MM:SS` text, plus `updated_at_ms` (milliseconds since 1970) where order matters.

| Path | What | Written by | Switch |
|---|---|---|---|
| `ksm/tasks/<id>` | one task: `title, imp, urg, created_at, expected_at, history, updated_at_ms, deleted` | desktop only (schema 1; since 6B always online, no switch) | (switch removed in 6C-2) |
| `ksm/chats/<session_id>/<msg_id>` | `role` (`user`, `assistant`, or `marker` = "context cleared"), `text`, `time` (keys removed from the text first; one session per app run or per Clear context; message ids `m000000`, `m000001`, ...) | desktop | Keep chat history online |
| `ksm/audits/<time_key>` | `question, answer, time` (the audit text is in `answer`) | desktop | Keep audits and screen scans online |
| `ksm/scans/<time_key>` | `question, answer, monitor, model, time`; never the image | desktop | Keep audits and screen scans online |
| `ksm/meta` | schema version, last upload time | desktop | any switch |
| `incoming_tasks/<push_id>` | text from the phone (already in use today) | phone | Enable mobile sync |
| `ai_responses` | latest AI reply `{text, timestamp}` (already in use today) | desktop | Enable mobile sync |

A deleted task stays as `deleted: true` with a new `updated_at_ms`, so the delete reaches every copy.

Never uploaded: API keys, the service account file, the debug log, screenshots, the time-warp offset.

## The rules file
`database.rules.json` denies everyone except one Firebase Authentication user (the owner). Since 6A (2026-11-01) it holds the
owner's real user id (`xrjnpc7fcCNxCKzqwdwXze94ds02`; a user id is not a secret, the rules and the sign-in are the protection) and it
describes the Phase 6 (v2) layout below. The desktop app uses the service account, which is not limited by rules, so the rules only
matter for the web and Android clients (Phase 6D onward) and as a guard against a wrong client write.

To use it, later:
1. Firebase console, Realtime Database, Rules tab: paste the file, then Publish.
2. Before that, run `npm install` and `npm test` in `firebase/rules_tests` (needs Node and Java). It starts the Firebase emulator on your PC
   and runs every case; nothing touches your real project.

Careful: publishing rules blocks any client that is not signed in as the owner. If your current phone app reads or writes without
signing in, it will stop working until it signs in (Phase 6 rebuilds it as a signed-in client). The desktop is not affected.

## Do this now (takes one minute)
In Firebase console, Realtime Database, Rules tab, check what you have. If it says `".read": true` or
`".write": true` (test mode), your data is open to anyone who finds the URL. Replace it with the locked
rules below and publish. The desktop app keeps working, because it signs in with the service account.

    { "rules": { ".read": false, ".write": false } }


---

# Shared configuration layout (Phase 5) - BUILT (5A to 5F; closed 2026-11-01)
Target for Phase 5 (ROADMAP "Phase 5"). The code today reads prompts only from `prompts/*.txt` (and two hard-coded
texts) and keeps all settings local. Code wins over this section. Built so far: the block templates and the scopes (5A), the rules for `ksm/config` and `ksm/config_versions` (5A, not yet run against the emulator), the prompt library `app/prompt_store.py` (5B). Shared settings (5C), the live listener and the consumers (5D) and the screens (5E) were built afterwards (Phase 5 is closed; the sentence "nothing reads it from Firebase yet" and the "not built" wording in this paragraph are out of date, kept as written on 2026-10-29). Tasks, chats,
audits and scans have the layout above (schema 1) only until 6B-3; see "Phase 6 layout (v2)". Owner decision: all settings are in Firebase, except the two API keys and
four settings needed to reach Firebase (below). Switches "Keep prompts online" (`SYNC_PROMPTS`, common) and "Keep
settings online" (`SYNC_SETTINGS`, local only, the gate) are ON by default. With no Firebase configured they do nothing.

Everything configurable sits under ONE parent, `ksm/config`, so one live listener carries all of it. Old prompt versions sit
under a separate parent, `ksm/config_versions`, which that listener does not download.

## Paths (under `ksm/`)
| Path | Content | Written by |
|---|---|---|
| `config/settings/<KEY>` | COMMON settings: `value, updated_at, updated_by`; only the COMMON keys listed below | any client (owner) |
| `config/devices/<deviceId>` | `name, kind, last_seen`: one entry per installation | that device |
| `config/devices/<deviceId>/settings/<KEY>` | PER-DEVICE settings of that device: `value, updated_at, updated_by`; only the PER-DEVICE keys below | that device, or any client (owner) |
| `config/prompts/<promptId>` | `name, description, role, builtin, template_version, version, updated_at, updated_by` | any client (owner) |
| `config/prompts/<promptId>/blocks/<blockId>` | `text, enabled`; custom blocks also `title, order` | any client (owner) |
| `config/prompt_active/<role>` | the `promptId` that role uses | any client (owner) |
| `config_versions/prompts/<promptId>/<n>` | `blocks` (copy of the editable blocks), `saved_at, saved_by, note`; newest `PROMPT_VERSIONS_KEEP` (30) kept | any client (owner) |

`deviceId` is a random id made the first time an installation starts and kept in `device.json` in the config folder, with a
friendly `name` (default: the computer's name; it can be changed). `role` is `chat`, `task_extraction`, `audit` or
`screen_scan`. Built-in prompt ids: `chat-default`, `task-extraction-default`, `audit-default`, `screen-scan-default`
(`builtin: true`). A custom prompt id and a custom block id are Firebase push keys (custom block ids start with `x-`).
`updated_at` is the server clock (`{".sv": "timestamp"}`); `version` rises by one per save. Example:

    ksm/config/settings/USER_NAME: { value: "User", updated_at: 1793180400000, updated_by: "desktop" }
    ksm/config/devices/d-4f9a1c: { name: "This PC", kind: "desktop", last_seen: 1793180400000,
        settings: { SCREEN_MAX_WIDTH: { value: "1920", updated_at: 1793180400000, updated_by: "desktop" } } }
    ksm/config/prompts/chat-default: { name: "Chat (default)", role: "chat", builtin: true, template_version: 1, version: 3,
        updated_at: 1793180400000, updated_by: "desktop",
        blocks: { identity:  { text: "[IDENTITY]\nRole: {ASSISTANT_NAME}, a friendly and grounded AI assistant.\n...", enabled: true },
                  behaviour: { text: "[BEHAVIOR]\n1. Act as a normal, conversational chatbot. ...", enabled: true },
                  extra:     { text: "Answer in short messages. Use simple English.", enabled: true } } }
    ksm/config/prompt_active: { chat: "chat-default", task_extraction: "task-extraction-default",
        audit: "audit-default", screen_scan: "screen-scan-default" }

## Settings: scope of every setting (the field `scope` on `SettingDef`)
| Setting | Scope | Why |
|---|---|---|
| `ASSISTANT_NAME`, `USER_NAME`, `USER_PROFILE` | COMMON | same persona on every client |
| `GROQ_MODEL_ID`, `GEMINI_MODEL_ID`, `SCREEN_MODEL_ID` | COMMON | same models on every client |
| `SYNC_TASKS`, `SYNC_CHAT`, `SYNC_AUDITS_SCANS`, `SYNC_PROMPTS` (new) | COMMON | one behaviour everywhere (turning one off turns it off for all) |
| `PROMPT_VERSIONS_KEEP` (new, int, 30, 5 to 200) | COMMON | one pruning rule for all clients |
| `SCREEN_MAX_WIDTH`, `SCREEN_JPEG_QUALITY`, `SCREEN_HIDE_DELAY` | PER-DEVICE | depend on that PC's screen |
| `DATA_FILE_NAME`, `LOG_LEVEL`, `DEBUG_UI`, `THEME` (new) | PER-DEVICE | local file, log detail and display of that device |
| `ENABLE_FIREBASE`, `FIREBASE_DATABASE_URL`, `FIREBASE_SERVICE_ACCOUNT_PATH` | LOCAL ONLY | needed before Firebase can be reached |
| `SYNC_SETTINGS` (new, default on) | LOCAL ONLY | the gate for this layer; it cannot be stored inside what it controls |
| the device id (`device.json`) | LOCAL ONLY | identifies this installation |
| `GROQ_API_KEY`, `GEMINI_API_KEY` | SECRET | never in Firebase (ROADMAP Phase 5, open question 2) |
The rules file lists the COMMON keys under `config/settings` and the PER-DEVICE keys under `config/devices/$deviceId/settings`
by name, so no other key (a LOCAL ONLY setting or an API key) can be stored there.

## Placeholders
`{USER_NAME}`, `{ASSISTANT_NAME}`, `{USER_PROFILE}` (from the settings) and `{TRIGGER_PHRASE}` (the code constant
`TASK_TRIGGER_PHRASE`, today `task addtion initiated`, spelled that way on purpose) are filled in by the program.
`{FULL_SESSION_CONTEXT}` is left as written. Any other `{TOKEN}` is a warning.

## Default blocks: lock the wire, edit the rest
LOCKED = the program searches for it, the parser reads it, or it describes the data the program sends. Everything else is
EDITABLE. The order below is the order in the prompt; "insert point" = the `extra` block and custom blocks, sorted by
`order`. The shipped wording is today's wording; blocks only cut the existing text, and editable shipped text writes the
trigger phrase as `{TRIGGER_PHRASE}`, so the assembled default equals today's prompt.

**chat** (`general_helper.txt`; about 70% editable)
| Block | Locked? | Holds |
|---|---|---|
| `identity` | editable | `[IDENTITY]`: role, name, user and profile lines |
| `behaviour` | editable | `[BEHAVIOR]` item 1: act as a normal conversational chatbot |
| `duplicate_check` | editable | item 2: review the matrix and history first, do not trigger for a task that already exists, how to acknowledge it |
| `trigger_rule` | LOCKED | item 3: use the exact phrase only for a brand-new goal, once per task (the program looks for the phrase in the reply) |
| `scale` | editable | item 4: the 1-to-3 wording used when suggesting (only framing; the parser clamps values itself) |
| insert point | editable | `extra` and custom blocks |
| `confirmation` | LOCKED | item 5: a friendly confirmation first, then the phrase |

**task_extraction** (`task_translation_prompt.txt`; about 54% editable, most of the rest is the output format)
| Block | Locked? | Holds |
|---|---|---|
| `identity` | editable | `[IDENTITY]`: user, profile, "Strategic Chief of Staff" |
| `input_context` | LOCKED | `[INPUT CONTEXT]`: names the blocks the code sends (`[EXISTING MATRIX TASKS]`, `{FULL_SESSION_CONTEXT}`) |
| `dedup_rules` | editable | `[MISSION]` item 1 up to "you MUST ABORT": how similar counts as a duplicate |
| `dedup_reply` | LOCKED | "If aborting, reply ONLY with: DUPLICATE_DETECTED: ..." (`parse_tasks` drops any text that contains it) |
| `translation` | editable | item 2: translate to plain, modern English |
| `analysis` | editable | item 3: judge over-optimism from past `[AUTO]` migrations |
| `categorization` | LOCKED | item 4: importance and urgency as whole numbers only |
| `importance_rules` | editable | item 5: what counts as 3, 2, 1 for importance (the owner's own criteria) |
| `urgency_rules` | editable | item 6: what counts as 3, 2, 1 for urgency (time windows) |
| insert point | editable | `extra` and custom blocks |
| `output_format` | LOCKED | `[STRICT OUTPUT FORMAT]`: the exact `task :- ...` lines the parser reads |

**audit** (new file `strategy_audit.txt`, today `ANALYSIS_PROMPT` in `strategy_officer.py`; about 85% editable)
| Block | Locked? | Holds |
|---|---|---|
| `identity` | editable | "You are the 'Chief Strategy Officer AI'." |
| `data_description` | LOCKED | the JSON is the 3x3 matrix, importance and urgency 1 to 3 |
| `mission` | editable | danger zones, growth tasks, daily battle plan (how many tasks), procrastination call-out |
| `tone` | editable | "Be blunt, professional, and highly motivational." |
| insert point | editable | `extra` and custom blocks |
The code appends `HERE IS MY CURRENT MATRIX DATA:` and the tasks after the prompt; that is not part of the prompt.

**screen_scan** (`screen_analyzer.txt`; 100% editable, the answer is shown as plain text and not parsed)
| Block | Locked? | Holds |
|---|---|---|
| `role` | editable | "You are a precise screen-reading assistant..." |
| `job` | editable | "YOUR JOB" items 1 to 4 |
| `rules` | editable | "RULES": only report what is visible, hide secrets, layout, plain text only |
| insert point | editable | `extra` and custom blocks |
Recommended (warning, not a block): keep the line that hides passwords and keys, and the "plain text only" rule.

## Rules every client must follow
1. **Never store or send locked blocks, LOCAL ONLY settings or secrets.** Only editable blocks and the COMMON and
   PER-DEVICE settings are in Firebase. A block with the id of a locked block, and a setting key that is not on the list
   of its scope, are ignored on read.
2. **Guard rules for editable text:** no literal `task addtion initiated` (use `{TRIGGER_PHRASE}`); for `task_extraction`
   also no `DUPLICATE_DETECTED` and no output label lines; at most 4000 characters per block and 20000 in total; no key
   text. Unknown `{TOKEN}`s are a warning. A prompt over about 6000 characters gets a soft warning.
3. **Assembly** (done by the desktop; another client that builds a prompt must do the same): walk the template in order;
   locked block = shipped text; editable block = Firebase text if it is on and valid, else the last good local copy, else
   the shipped text, skipped if switched off; at the insert point add the enabled `extra` and custom blocks sorted by
   `order`; join with a blank line; fill the placeholders. Then run the self-check: `chat` must contain the literal
   trigger phrase; `task_extraction` must contain `DUPLICATE_DETECTED` and the five labels the parser reads
   (`task :-`, `importance :-`, `urgency :-`, `expected completion date :-`, `expected completion time :-`). If it fails,
   use the shipped default for that role and warn.
4. **Save a prompt = new version.** Read `version`; write the changed blocks and `version + 1` in one transaction that
   checks `version` is still the one you read (the history entry `config_versions/prompts/<promptId>/<n>` is written just after it; a failed
   history write stays pending and is retried), otherwise stop and reload (offline: keep the copy, queue it, and on a
   conflict offer "keep mine" or "take theirs"). Then delete versions beyond the newest `PROMPT_VERSIONS_KEEP`. Several offline saves of one prompt upload as one version.
5. **Save a setting.** Write `value` and `updated_at` in a transaction that checks `updated_at` is the one you last saw;
   on a conflict the other value wins and the user is told. An environment variable is never uploaded.
6. **Delete and reset.** A built-in prompt is never removed: "reset block" and "reset prompt" write the shipped text back (each is a version), so the console still shows it; the shipped text
   takes over at use. A custom prompt may be deleted only if no `prompt_active` entry
   points to it.
7. **Seed.** When a switch is on and Firebase is reachable, write each shipped editable block, each setting of this device (COMMON and its own PER-DEVICE ones) and
   each `prompt_active` entry only where it does not exist. Never overwrite. When Firebase already has a different value
   for a setting, Firebase wins.
8. **After a program upgrade** (`template_version` changes): new blocks use their shipped text, removed blocks are ignored.
9. **Speed.** Keep an in-memory copy and the local cache files; never wait for the network in an AI call or at start-up;
   use one listener on `ksm/config` (first the whole snapshot, then changes).
10. **Another client or an API** uses the same paths with the owner's sign-in; the rules allow only the owner. The desktop
    checks the guard rules and the self-check again when it uses a prompt.

# Phase 6 layout (v2) - BUILT (layout and rules locked in 6A; code built in 6B-1 to 6B-4 and 6C-1 to 6C-3; confirmed on the owner's PC and live Firebase 2026-11-02)
The tables above describe the old schema 1 (Phase 4). This section is the layout the code now follows and that
`database.rules.json` enforces (6A, 2026-11-01; tested by `rules_tests`, see the end). The rules are still NOT published in the Firebase console. Code wins over this section. Owner decision 2026-10-28: Firebase is the only source of truth; the desktop, the website and the Android
app all read and write directly. Owner decisions 2026-11-01 (6A): the stable desktop comes first (6A to 6C); a finished task is
kept as `done`; times are stored in UTC and shown in the device's local time; chat, audit and scan records upload by default.

## Paths (all under `ksm/`, all keyed by id, no arrays)
| Path | Content | Written by |
|---|---|---|
| `tasks/<taskId>` | `title, imp, urg, created_at, expected_at?, done?, done_at?, deleted?, updated_at, history` | every client |
| `tasks/<taskId>/history/<entryKey>` | `{at_ms, line}`; `at_ms` is UTC milliseconds, `line` is the text without a time stamp | every client |
| `chats/<session>/<msg>` | `role, text, time, device` | every client |
| `audits/<stampDevice>` | `question, answer, time, device` | every client |
| `scans/<stampDevice>` | `question, answer, monitor, model, time, device` (never an image) | desktop |
| `config/...`, `config_versions/...` | prompts and settings: unchanged, see "Shared configuration layout" (Phase 5) | every client |
| `tasks/<taskId>/ext/<module>`, `ext/<module>` | extension modules, see "Extension slots" (Phase 7; needs the new rules published) | modules' owners |
| `meta` | `schema` (2 after migration, never lowered), `migrated_at` (UTC), `migrated_by` (device id), `last_upload_ms` | desktop (migration) |

Never in Firebase: API keys, the service account file, the debug log, screenshots, the time-warp offset, and the LOCAL ONLY settings
(Firebase on/off, database URL, service account path, `SYNC_SETTINGS`, the device id).

## Field formats (the rules reject anything else)
| Field | Format |
|---|---|
| task id | Firebase push key for new tasks; the 14 existing tasks keep `101` to `114` as text. Letters, digits, `_`, `-`, at most 40 characters. Never `max(id)+1` |
| `title` | text, 1 to 500 characters |
| `imp`, `urg` | whole number 1 to 3; **never lower than the stored value** |
| `created_at`, `expected_at` | UTC, ISO text `YYYY-MM-DDTHH:MM:SSZ` (for example `2026-11-03T18:29:59Z`). `expected_at` may be missing (no deadline) |
| `done`, `done_at` | `done: true` needs `done_at` (UTC milliseconds) in the same write; `done: false` reopens the task. The task keeps its cell and its history |
| `deleted` | only ever `true`; the task node and the marker are never removed or reset |
| `updated_at` | the server clock `{".sv": "timestamp"}`, **in every write that touches the task** (any field, a history entry, the marker) |
| history key | `h<13-digit ms>-<4 of a-z0-9>` normal; `auto-24h` and `auto-1w` for automatic escalation (fixed, so two writers leave one entry); `L000`, `L001`, ... migrated old lines |
| history `line` | text, 1 to 1000 characters |
| chat `<session>` | `<UTC yyyymmddThhmmssZ>-<deviceId>`, for example `20261101T083000Z-d-4f9a1c2b`; one session per app run or per Clear context, per device |
| chat `<msg>` | `m000000`, `m000001`, ... ; `role` is `user`, `assistant` or `marker`; `text` at most 20000 characters; `device` must equal the device id at the end of the session id |
| audit and scan key | `<UTC yyyymmddThhmmssZ>-<deviceId>`; `device` must equal the id at the end of the key |
| `time` (chat, audit, scan) | UTC ISO text as above |
| `device` | device id `d-` plus 8 hex characters (the same id as `config/devices/<deviceId>`) |

## Rules every client must follow
1. **Ids.** New task: `push()` key. Never compute `max(id)+1`.
2. **Write only what changed.** Use a multi-path `update` for the fields touched; never `set` a whole existing task.
3. **imp and urg only go up.** Move = transaction storing `max(current, wanted)`. The app rule "one importance step at a time" stays in
   the client; the rules file enforces "never lower" (a lower value is rejected, an equal value is fine).
4. **History.** One entry per event under `history/<entryKey>`; display sorted by `at_ms`. Automatic escalation uses the fixed keys.
5. **Delete** = `deleted: true` plus `updated_at`. Never remove the node. Clients hide deleted tasks. A delete is not undone.
   **Done** is not a delete: `done: true` plus `done_at` plus `updated_at`; reopening writes `done: false`.
6. **Time.** Every stored time is UTC. A client converts to its local zone only to show it, and back to UTC before it stores it.
   `updated_at` is always the server clock. Old records written before Phase 6 hold local text without a `Z` (India time, owner's zone);
   a reader treats a stored time without `Z` as India Standard Time (UTC+05:30) until it is migrated or rewritten.
7. **Auto-escalation** is computed from `expected_at` and real time: 24 hours or less left means urgency 3; 7 days or less means urgency at
   least 2. A `done` or `deleted` task is not escalated. Clients show the computed value and save it by rule 3 plus the fixed history key.
   Nothing is saved while the desktop time-warp is not zero.
8. **Local copy = cache.** After schema 2, a client never uploads its whole cached list. It only sends operations. A task missing from
   Firebase stays missing (a stale cache must not bring back a deleted task).
9. **Offline queue.** Operations that could not be sent wait on the device and replay on reconnect.

## What the rules enforce, and what stays with the client
The rules reject: a non-owner or unsigned client; a task with a missing or malformed field, an extra field, a local-text time, an
`updated_at` that is not the server clock, or a lower `imp`/`urg`; removing a task node or a required field; undoing or removing a delete
marker; `done: true` without `done_at`; a history key of the wrong shape; a chat, audit or scan record without `device`, with a local-text
time or with an extra field (so no image); lowering `meta.schema`; and, as before, API keys and locked prompt blocks in `config`.
The rules **cannot** check: that a move is one step at a time, that an auto-escalation matches the real clock, that an `at_ms` is honest,
or that the same task is not added twice. Those stay in the clients and in their tests, because the desktop's service account bypasses the
rules entirely.
Writes are granted per branch (`tasks/<id>`, `audits`, `scans`, `chats/<session>/<msg>`, `meta`, `config`, `config_versions`), not on all of
`ksm`; this is what makes "a task node cannot be removed" enforceable. Leftovers for 6H: `SYNC_TASKS` stays in the allowed setting names
until 6C removes the switch from the code; `incoming_tasks` and `ai_responses` stay until the old phone bridge is retired.

## Task as stored (example)
    ksm/tasks/-OabcXYZ123: { title: "Submit lab report", imp: 3, urg: 2,
        created_at: "2026-10-28T05:50:00Z", expected_at: "2026-11-02T18:29:59Z", updated_at: 1793180400000,
        history: { "h1793180400000-k3f9": { at_ms: 1793180400000, line: "Created." } } }

## Where the keys live (not in Firebase)
Desktop: OS keychain. Android: device secure storage. Website: browser storage on that device. Entered once per device.

## Migration (6B-3, desktop only, once; built in 6B-3 and run on the owner's Firebase on 2026-11-02, `ksm/meta.schema` is 2)
1. Back up `matrix_data_pro.json` first (RULEBOOK section 7).
2. Local tasks and Phase 4 cloud records (`updated_at_ms`, history array, local-text times) become v2: the 14 tasks keep `101` to `114`.
   `created_at` and `expected_at` are read as India time (UTC+05:30, owner confirmed 2026-11-01) and stored as UTC ISO text with `Z`.
3. Each old history line that starts with a stamp `[YYYY-MM-DD HH:MM:SS]` becomes `{at_ms: that stamp read as India time in UTC ms,
   line: the rest of the text}`; a line with no readable stamp keeps its text whole and takes the task's `created_at` as `at_ms`.
   Keys are `L000`, `L001`, ... in the old order, so running it twice changes nothing.
4. `updated_at` is set from the server clock; `meta.schema = 2`, `migrated_at` and `migrated_by` are set last.
5. Check (6B-3): 14 tasks and every history line kept; every time reads back the same on screen; a second run changes nothing.
Chat, audit and scan records written before Phase 6 are not rewritten; readers show their old local text as India time (rule 6).

## Extension slots (Phase 7 T002, CHG-001; rules file changed 2026-11-09, NOT yet published in the console)
Policy: `ECOSYSTEM/CONTRACT/COMPATIBILITY.md` (CC1 to CC10); design: `ACTIVE_DOCS/reference/PHASE7_DESIGN.md` sections 1 to 4. This section is the exact wire text. Code wins over it once code exists (T003 onward).
Why: the task node ends with `$other` false, so a new top-level task field is rejected for every client that obeys the rules. ONE publish opens two slots; after that new features add modules and need no rules change. Top-level task fields stay exactly as in schema 2 (never add one again); `meta.schema` stays 2 (bumped only for a breaking change).

### Where
| Path | Content | Written by |
|---|---|---|
| `tasks/<taskId>/ext/<module>/...` | per-task modules | any client that implements the module |
| `ext/<module>/...` (under `ksm/`) | user-level modules (models of the owner, not of one task; for example a future psychological model) | owner only |
Module name `^[a-z][a-z0-9_]{0,29}$`. Every module has `v`, a whole number of 1 or more. Inside a module the rules check nothing else.

### Rules text (exact; this is what `database.rules.json` now contains)
Inside `ksm/tasks/$id`, before `$other` (which stays false):
    "ext": { ".validate": "newData.hasChildren()",
             "$module": { ".validate": "$module.matches(/^[a-z][a-z0-9_]{0,29}$/) && newData.child('v').isNumber() && newData.child('v').val() % 1 === 0 && newData.child('v').val() >= 1" } }
Inside `ksm`, a sibling of `tasks`:
    "ext": { ".write": "auth != null && auth.uid === 'xrjnpc7fcCNxCKzqwdwXze94ds02'", ".validate": "newData.hasChildren()",
             "$module": { ".validate": <the same module rule> } }
Nothing else changed: the task `.write` rule, every other node and the owner uid line are byte-for-byte as in the live v2 file (D018). The new file accepts everything the old file accepted (superset, CC9; proven by `tests/test_rules_v2.py` and the 100 old scenarios). `ksm/.read` already covers `ext`.
What this means for writers: a write into `tasks/<id>/ext/...` is still a task write, so it must carry `updated_at` = server time (one multi-path update; the desktop's service account bypasses the rules but writes the same shape). A write to a task that is `deleted` is accepted while the marker stays (like a history line, scenario M23); a whole-task overwrite without the marker is rejected (F06, M24).
The rules cannot keep `v` from being deleted by a field-level write, and cannot check anything inside a module; readers treat a module without a valid `v`, or with bad data, as missing (R4).

### Client rules (R1 to R9)
R1 Ignore any module or field you do not know.
R2 A module whose `v` is higher than the version you implement is ignored whole (a bump means "meaning changed"; adding a field inside a module does not bump `v`).
R3 Write only your own module's changed paths with one multi-path update (plus `updated_at` and a history entry); never rewrite a whole task or another module.
R4 A missing (or invalid) module means defaults; the feature keeps working.
R5 Never remove a module you do not own.
R6 Values: text up to 20000 characters, no arrays (use keyed maps), no `null` stored.
R7 A whole-task rewrite (today only the `move` transaction, on Python and on Android) copies the stored record and changes only its own keys, so unknown fields and modules survive; a new whole-task operation must do the same and have a test.
R8 A stored result that depends on a legacy attribute carries a copy of it and is ignored when they differ (`review/math.done_ms` must equal `done_at`).
R9 Never write a module whose stored `v` is higher than the version you implement (show "update the app" for that feature).
Old attributes stay true (CC2): deadline edit writes `expected_at`, title edit `title`, Done writes `done` and `done_at` AND the review; new data is written in addition, in `ext`.

### Module shapes, version 1
`ext/plan` (v1): `estimate_min` whole number 1 to 14400 (optional); `note` text up to 2000 (optional).
`ext/work` (v1): `sessions/<key>`, key = `s` + 13-digit start ms + `-` + 4 chars of a-z0-9; each session: `start_ms` (UTC ms), `stop_ms` (UTC ms; ABSENT while running), `src` = `timer` | `manual` | `edited` | `auto`, `imp` and `urg` (the cell at start), `dev` (device id `d-xxxxxxxx`). A running session = one without `stop_ms`.
`ext/legacy` (v1, set only by the migration tool, see `ACTIVE_DOCS/reference/LEGACY_MIGRATION.md`): `from_id`, `batch`, `mode` (`copy` | `inplace`), `done_src` (`owner` | `deleted_at` | `due` | `guess`), `cell_src` (`last_known` | `owner`), `migrated_ms`, `note` (optional, up to 500).
`ext/review` (v1): `math` = {`f`: "f1", `at_ms`, `imp`, `urg` (cell at completion), `created_ms`, `due_ms` (optional), `done_ms`, `active_ms`, `calendar_ms`, `estimate_min` (optional), `eff_pct` (optional), `margin_pct` (optional), `on_time` (optional, true/false)}; `self` = {`rating` 1 to 5, `note` (optional, up to 500), `at_ms`}.
History lines for every change use the existing `h...` key shape (no rules change), for example "Work session started", "Work session stopped (1h 05m)", "Work session added by hand (2026-11-08 18:00 to 19:00)", "Work session edited", "Estimate set to 90 min", "Edited: title, deadline", "Marked done.", "Reopened.", "Rated 4 of 5 by owner".

### Formula f1 (frozen at completion; stored with its version so a later formula never rewrites old results)
- `active_ms` = sum of the task's session lengths (the running session of this task is stopped first when Done is pressed).
- `calendar_ms` = `done_ms` - `created_ms`.
- `eff_pct` (only with an estimate and `active_ms` of at least 60 000) = floor(100 x estimate_ms / active_ms + 0.5), where estimate_ms = estimate_min x 60 000. 100 = on plan, above = faster than planned, below = slower. Shown capped at 999.
- `margin_pct` (only with a deadline later than `created_ms`) = floor(100 x (due_ms - done_ms) / (due_ms - created_ms) + 0.5). Negative = finished late. `on_time` = done_ms <= due_ms.
- Rounding is HALF UP, floor(x + 0.5), on every platform, never the language's default rounding (Python `round` is banker's rounding and is wrong here).
- The owner's rating (1 Lowest, 2 Below average, 3 Average, 4 Good, 5 My best) is stored in `review/self`; the two are never merged into one number.
The efficiency vector (`CONTRACT/test_vectors/`, task T006) and the read-tolerance vector (task T003) are the machine checks of these shapes; until they exist the shapes are text only.

### Mixed-version cases (what each client does)
M1 An old client marks a task done (no `ext/review`): the DONE tab lists it ("completed on another device") with created, completed, cell and history, no work time, no efficiency; nothing is written until the owner rates it (then `review/math` is written with `done_ms` = `done_at`).
M2 An old client reopens and completes again: `review/math.done_ms` differs from `done_at`, so the review is stale (R8) and shown as missing; the next completion on a new client replaces it.
M3 An old client drags a task to a higher cell (whole-task transaction): `ext` survives untouched (R7); a done or running task keeps its sessions.
M4 An old client deletes a task: `deleted: true`; `ext` stays; new clients hide it and a running session on it stops at the next sync.
M5 An old client creates a task: no `ext`; new clients show defaults (no estimate, no sessions).
M6 A client with `work` v1 meets a task whose `work` has `v` 2: it ignores the module whole (R2), does not start or edit sessions there (R9); the button says "update the app".
M7 A new client meets a module it does not know (a future model): ignores it, keeps it (R1, R5, R7).
M8 Old tasks migrated from deleted ones (`m-<old id>` copies with `ext/legacy`): normal done tasks for every client; Android hides them; the DONE tab labels them "Migrated task" with no work time or efficiency (R4).
Rollout order (CC9): 1 publish the new rules file in the console (owner), 2 install the new desktop, 3 other clients later through their own SYNC plans. Publishing first is safe for old clients because the file is a superset. If the rules are never published the desktop still works (service account) but nothing is guarded and Android cannot use `ext`.

## Rules tests (`firebase/rules_tests`)
`scenarios.js` is the one list of 134 cases (the original 100, A01 to L10, are frozen forever as the superset proof; M01 to M25 (M22 unused) and N01 to N10 are the `ext` slots of Phase 7; owner allowed, signed-in non-owner denied, unsigned denied, a lower `urg` rejected, a malformed
task rejected, done, delete, history, chat, audit, scan, meta, config, the old phone bridge). Two runners use it:
- `node run_sim.js` (or `npm run test:sim`): a small local evaluator of the rules (`rules_sim.js`), Node only. It runs every case twice
  (`.validate` at the written place only, and also on its parents) and a case must pass in both, so no test depends on a doubtful reading of
  Firebase. It is NOT the Firebase service.
- `npm test`: the real Firebase Realtime Database emulator (needs Node and Java; downloads the emulator once). **Not run in any session yet**;
  the first run is the owner's, on the PC, before the rules are published.
