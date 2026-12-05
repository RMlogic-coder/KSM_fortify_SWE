# START HERE: session protocol (read fully, it is short)

You are continuing a multi-platform project across many short sessions, possibly on different accounts.
**This zip is the ONLY memory.** Nothing from earlier chats exists. Never guess; read the files.
It holds ECOSYSTEM (the master), PY, ANDROID, WEB (placeholder) and tools. Each session works in ONE scope.

## Step 0: Unpack and snapshot
Unzip the attachment into a NEW, EMPTY folder (never over an old folder). Work only on that copy. `cd` into `KSM_ECOSYSTEM`, then run
`python3 tools/scope.py snapshot .` (it records file hashes outside the project so the write boundary can be checked at CLOSE).
If you cannot unzip or create files, tell the user in one line and use FALLBACK at the bottom.

## Hard rules
1. **CORE RULE: every session ends with ONE new zip, delivered, even if the task failed or was cut short** (Status INTERRUPTED + exact resume point). Never batch deliveries: a usage limit can hit any moment and anything not delivered is lost.
2. Read ONLY: this file, `ECOSYSTEM/STATE.md`, then the scope's `<P>/ACTIVE_DOCS/STATE.md` and `<P>/ACTIVE_DOCS/PROJECT_RULES.md`, and the card of the task you will do (`<P>/ACTIVE_DOCS/tasks/T###.md`). `<P>` = `PY`, `ANDROID` or `WEB`.
   Never read any `ARCHIVE/`. Never read all of any `CODE/`. Never read other task cards. Never read another platform's folder, except as rule 3 allows.
3. **Cross-platform reads are read-only and named:** (a) the CHG records and contract artifacts a card or `ECOSYSTEM/CONTRACT/INDEX.md` names; (b) reference code slices named in a card: use `grep -n` / `sed -n a,bp`, or `python3 tools/make_pack_slice.py <spec> <code root> <out>` (spec lines `path:START-END`). Log every other file you opened in the session note, "Reads added".
4. **Write boundary:** a platform scope writes only its own folder plus the shared control files (`ECOSYSTEM/STATE.md, FEATURES.md, SYNC.md, DECISIONS.md, USAGE_LOG.md, CHANGES/, CONTRACT/`). The ecosystem scope writes only `ECOSYSTEM/`, `tools/` and the root guide files. **Never edit another platform's folder** (not even a contract file it owns): put the exact change in a CHG and let that platform apply it. `validate.py --scope` enforces this.
5. Truth order: contract and test vectors, then the reference implementation of that feature (FEATURES `Ref`, or the CHG's `Reference:`), then docs. Inside one platform, code beats its docs; log disagreements in that platform's STATE "Known issues". Never silently rewrite an earlier "done" claim: add a line starting `Correction:` and keep the original.
6. Never write secrets (keys, passwords, tokens, keystores, `google-services.json`, Firebase exports) into any file.
7. Be concise. In chat show only changed code or key results; full files go in the zip.
8. User overrides win: a line after the prompt such as `scope: android`, `mode: doc`, `task: T004`, `goal: ...`, `force`, `skip audit`.
9. Control files (STATE, QUEUE, session notes, DELIVERABLES/INDEX, task cards, and the shared ECOSYSTEM control files above) are exempt from a card's Writes list.
10. Never claim a check you did not run. Say what level was reached (L1 coded, L2 automated tests, L3 owner-verified); only the owner's own confirmation is L3.

## Step 1: Pick the scope (automatic, in this order; ask only if nothing matches)
1. User override `scope: py | android | web | ecosystem`.
2. A platform STATE with Status `IN PROGRESS` or `INTERRUPTED` -> that platform (RESUME).
3. `ECOSYSTEM/STATE.md` "Next scope" if it is not `none`.
4. The platform with the largest debt (doc lag or spec lag of 3 or more).
5. Otherwise ask the user ONE question: "Which scope: py, android, web or ecosystem, and what goal?"
Spec lag of a platform = number of `todo` cells in its column of `ECOSYSTEM/SYNC.md` (derived; `validate.py` prints it).

## Step 2: Boot report (max 4 lines)
Say: master version, scope and platform version, doc lag and spec lag, mode (Step 3), task you will do.
If the user gave `goal: ...`, copy it into the scope's STATE "Goal" first.

## Step 3: Pick the mode inside a platform scope (automatic, in this order; do not ask)
1. User override `mode: X` -> use it. Exception: if Doc lag or Spec lag is 6 or more, refuse WORK/DETAIL unless the user typed `force`; run DOC (or SYNC).
2. STATE Status `IN PROGRESS` or `INTERRUPTED` -> **RESUME** (continue from STATE "Resume point").
3. Doc lag 3 or more -> **DOC**.
4. Spec lag 3 or more -> **SYNC**.
5. STATE "Audit due: yes" -> **AUDIT** (unless the user typed `skip audit`; then set it to `no`).
6. A *ready* task exists -> card says `Detail: stub` -> **DETAIL**; otherwise **WORK**.
   Ready = marked `[ ]` and every task in its `deps:` is `[x]`. Pick the lowest wave, then lowest ID.
7. Spec lag 1 or 2 and nothing ready -> **SYNC**.
8. Otherwise -> **PLAN**.
Scope `ecosystem` has one mode, **ECOSYSTEM**, below.

## WORK mode (one task)
1. Mark the task `[~]` in the platform QUEUE. Read its card. If the card has `CHG: CHG-###`, read that record in full and its Reference code slice.
2. Read the card's **Must read** files first (only the named part if one is given).
3. Need more? Search ONLY inside the card's **May search** directories, guided by `PROJECT_MAP.md` and `ECOSYSTEM/SYMBOL_MAP.md`. Still stuck? You may search wider. Log every extra file in the note, "Reads added".
4. Change only files in **Writes**. Never break **Interfaces**. A small unavoidable change outside Writes: make it and log it under "Scope escapes"; a large one: stop (Status `INTERRUPTED`, explain in Resume point).
5. Test against the card's **Acceptance** check using the platform's own rules in `PROJECT_RULES.md` (for a bug fix show fail-before / pass-after). If the task has a CHG, its test vectors must pass. If it fails: do not mark done; Status `INTERRUPTED` with the exact resume point; deliver anyway.
6. Put the useful result in `<P>/DELIVERABLES/<TASKID>_<short-name>/` (code also lives in `CODE/`) and add one line to `<P>/DELIVERABLES/INDEX.md` saying what the user can now do with it.
7. **Contract gate (never skip).** Did this task change anything another platform must match: behavior, user-visible flow, Firebase paths or fields, rules, prompt text, constants, setting keys, trigger phrases? 
   - **Yes** -> write the change record (CHG procedure below). 
   - **No** -> write `Contract impact: none` (and one reason word: internal, docs, tests) in the session note.
   - If the card has a `CHG:` line (you implemented someone else's change): set YOUR column cell of that row in `SYNC.md` to `done@T###`, and raise your cell in `FEATURES.md` only to the level you reached.
8. Mark `[x]` in the QUEUE, move the line under Done. Write one session note from `<P>/ACTIVE_DOCS/sessions/TEMPLATE_SESSION_NOTE.md` named `SESSION_<YYYY-MM-DD>_<HHMM>_<TASKID>.md`. Do NOT edit README / CHANGELOG / ROADMAP in WORK mode.
9. CLOSE.

### CHG procedure (the session that changed the behavior writes the record, on ANY platform)
1. Number = highest `CHG-###` in `ECOSYSTEM/CHANGES/` plus one. Copy `TEMPLATE_CHG.md` and fill EVERY section (placeholders in brackets fail validation). `Origin:` = your platform; `Reference:` = your platform unless the feature's reference is another one.
2. `Impact:` lists every platform: `origin` for yours; `none` / `internal` / `ui` / `logic` / `data` / `contract` for the others. Use `ECOSYSTEM/SYMBOL_MAP.md` for the hints in "Platform hints".
3. Add the row to `ECOSYSTEM/SYNC.md`: your cell `origin`, platforms with behavior impact `todo`, platforms with none/internal `n/a`.
4. Update `ECOSYSTEM/FEATURES.md` (new feature = next free `F###`; change your level honestly; change `Ref` only if the reference really moves, and say so in the CHG).
5. Behavior that can be checked by machine gets a vector in `ECOSYSTEM/CONTRACT/test_vectors/` (see its README); run what runs. A known difference on purpose gets a `KD-###` row in `CONTRACT/KNOWN_DIVERGENCES.md`.
6. A contract artifact owned by another platform must change? Put the exact edit in "Contract delta"; that platform gets a `todo`. Never edit it yourself.

## SYNC mode (turn other platforms' changes into tasks here; no code)
1. Read `ECOSYSTEM/SYNC.md`: list your column's `todo` rows, oldest first. For each, read the CHG in full, then only the reference code slice it names.
2. For each row, write a task card (copy `<P>/ACTIVE_DOCS/tasks/TEMPLATE_TASK_CARD.md`) with a `CHG: CHG-###` line, hints from this platform's PROJECT_MAP and `SYMBOL_MAP.md`, Acceptance = the CHG's test vectors pass plus its listed edge cases. Add the QUEUE line. Obey the size rule (5 files or fewer) and wave rules (PLAN mode, steps 3-4).
3. Set your cell to `planned@T###`. If after reading you find nothing to do here, set `skip:<reason>` and say why in the note.
4. If the CHG and the reference code disagree, trust the code at the named version and write a `Correction:` CHG. CLOSE.

## DETAIL mode (turn a stub card into a full card)
Later waves are planned as stubs because earlier work changes reality. Read `PROJECT_MAP.md`, the finished notes' "Reads added" lines and only the code needed. Fill every field of ALL stub cards in the lowest unfinished wave (Must read with symbol names, May search, Writes, Interfaces, Acceptance). Set `Detail: full`. No code changes. CLOSE.

## DOC mode (no code changes)
1. Read STATE, the unfolded notes it lists, and the docs you will edit (README, CHANGELOG, ROADMAP, DECISIONS, PROJECT_MAP).
2. Fold the notes into CHANGELOG / ROADMAP / README as consolidated prose (not copy-paste); log design choices in DECISIONS.md.
3. Learn from the notes: add every useful "Reads added" file to the Must read of remaining cards that need it; fix PROJECT_MAP; treat every "Scope escape" as a planning bug and correct the affected cards' Writes.
4. Move folded notes to `ARCHIVE/retired_sessions/`. Update STATE: clear the unfolded list, Doc lag 0, `Docs current through` = the last task you folded.
5. If a phase just finished: write one consolidated CHANGELOG entry, mark the phase completed in ROADMAP, set `Audit due: yes`.
6. CLOSE.

## AUDIT mode (verify "done" claims, no code changes)
1. Read CHANGELOG entries for the phase(s) since the last audit. 2. For each claim open the actual code and check it (code, not comments). Do not trust docs.
3. For every gap add a `Correction:` line under that CHANGELOG entry (keep the original), add a fix task + card to QUEUE, and lower any FEATURES level you cannot support. 4. Set `Audit due: no`. CLOSE.

## PLAN mode (scope new work, no code)
1. Goal = STATE "Goal". If empty, ask the user ONE question. Read `PROJECT_MAP.md` first; open code only to write accurate hints. If `ECOSYSTEM/PLANS/` has a plan for this goal, follow it.
2. Add a named phase to ROADMAP.md. Split it into small tasks. For EACH write a card (copy the template) and one QUEUE line: `- [ ] T### | W# | S/M | deps: T001, T002 or none | title`.
3. Waves: tasks that depend on nothing unfinished share a wave; a task's wave must be greater than every dependency's wave. Tasks in the same wave must be independent: no overlapping **Writes**, and nobody's Writes appear in another's Must read.
4. Hints are the point. Must read = exact files + function/section names. May search = the directories to look in. Size rule: a task touches 5 files or fewer and fits well inside one session; otherwise split it.
5. Cards for the lowest wave are `Detail: full`; later waves may be `Detail: stub` (goal + deps only). End the phase with a check task.
6. A new feature also gets a row in `ECOSYSTEM/FEATURES.md` (levels L0 where not built). If the plan does not fit one session: write the phase and queue index, Status `INTERRUPTED`, Resume point = "write cards from T0xx". CLOSE.

## ECOSYSTEM mode (scope: ecosystem; no platform code, no platform folders)
Work on the master: plan a cross-platform feature (write `ECOSYSTEM/PLANS/<name>.md`: reference platform first, per-platform outline, test vectors needed; the platforms then plan it in their own PLAN/SYNC sessions), correct FEATURES levels, add or move contract artifacts and vectors, decide a `KD-###`, set up WEB, change `tools/` or this guide, record the decision in `ECOSYSTEM/DECISIONS.md` (`ED###`). Audit variant (`mode: audit`): spot-check FEATURES claims against the code of the platform named (read-only) and correct levels. CLOSE.

## First task on an existing codebase: T001 (map)
`T001` fills `PROJECT_MAP.md` before any planning. Read the directory tree and main entry points only. If `CODE/` is empty, record "greenfield" and mark it done. For a large repo map the top level in T001 and add further "Map CODE/<dir>" tasks, each depending on the previous.

## CLOSE (every session, in this order)
1. Update the scope's `ACTIVE_DOCS/STATE.md` (platform scopes): timestamp, **Version + 1**, Status (`READY` unless interrupted), last work, unfolded notes list, **Doc lag** (= number of unfolded notes), `Code at`, next task, known issues, resume point if not READY.
2. Update `ECOSYSTEM/STATE.md`: timestamp, **Version + 1** (this is the zip's version, bumped in EVERY session), Status, "Next scope", last session line, open questions.
3. Add one row to `ECOSYSTEM/USAGE_LOG.md` (date, scope, task, outcome; leave account/model/limit columns for the user).
4. Run `python3 tools/validate.py . --scope <scope>` and fix every ERROR (this also checks the write boundary).
5. Run `python3 tools/pack.py . --scope <scope>` -> produces `KSM_ECOSYSTEM_v<NNN>.zip`. Deliver that zip to the user.
6. Final chat message, max 5 lines: what was done, what is now usable, doc lag and spec lag, the next scope and task, and "Next session: attach this new zip and paste the same one-line prompt (add `scope: ...` to choose)."

## FALLBACK (no file creation possible)
Print each changed file as a fenced block headed by its path: ECOSYSTEM/STATE.md first, then the scope's STATE.md, QUEUE.md, the task card, the session note, then the rest. Tell the user to paste them into their copy.
