# How to use (for you, not for Claude)

## Every session, always the same
1. Open a NEW chat. Attach the LATEST `KSM_ECOSYSTEM_v###.zip` (highest number).
2. Paste the one line from `PROMPT.txt`:  `Read START_HERE.md in the attached zip and follow it exactly.`
3. On the next line say where to work (optional but best): `scope: py`, `scope: android`, `scope: web` or `scope: ecosystem`.
4. Claude reports, does one task in that scope, and hands back a new zip. That zip replaces the old one. Keep only the newest.

## What each scope is for
| You write | Claude does |
|---|---|
| `scope: py` | works only in `PY/` (desktop). If it changes behavior it writes a change record (CHG) so the other platforms can catch up |
| `scope: android` | works only in `ANDROID/`. Applies pending changes from other platforms, or does its own tasks (fix a build error, A21 acceptance) |
| `scope: web` | placeholder; nothing planned |
| `scope: ecosystem` | plans cross-platform work, fixes the feature ledger, decides divergences, edits tools. No app code |
Add `mode: sync` to a platform scope to turn pending changes from the other platforms into tasks. Other overrides: `mode: doc` | `mode: plan` | `mode: audit` | `task: T004` | `goal: ...` | `force` | `skip audit`.

## The core rule
Every session returns ONE new zip, even if the task did not finish. If a usage limit hits mid-session, the last zip you were given is safe; anything after it is lost (that is why tasks are small).

## How the platforms stay in step
- A session that changes behavior (any platform) writes `ECOSYSTEM/CHANGES/CHG-###.md` and a row in `SYNC.md`. Other platforms see it as `todo`.
- 3 unplanned changes for a platform: its next session is SYNC (turns them into task cards). 6: coding there is refused unless you type `force`.
- `ECOSYSTEM/FEATURES.md` shows, per feature, how far each platform has it (L0 none, L1 coded, L2 tests pass, L3 you saw it work). Only you can make something L3.
- Shared test vectors (`ECOSYSTEM/CONTRACT/test_vectors/`) are run on every platform so behavior mismatches show up as a failing case.
- The reference platform of a feature is whichever implemented it first or you choose. It is not always Python.

## When you hit the usage limit (or switch accounts)
Wait, or open another account. Attach the LAST zip Claude gave you. Same one-line prompt. Nothing else is needed.
Never edit files inside the zip yourself unless you also bump the Version in `ECOSYSTEM/STATE.md`.

## Suggested settings (claude.ai; check what your account offers)
- WORK / RESUME / SYNC: Sonnet 5.5, medium effort. PLAN or hard bugs: high effort only if needed. DOC: low effort.
- Turn off web search unless the task needs it. One task per chat. Do not continue old chats.
- Code execution / file creation must be enabled so Claude can unzip and build the zip (else it uses FALLBACK in START_HERE.md).

## Privacy
Each platform's `ARCHIVE/` is in the zip (old notes and retired Android Python packs). Claude is told not to read it, but it IS uploaded. Remove sensitive content before uploading. Never store secrets in any file. `google-services.json`, keystores and `.env` files are never packed.
