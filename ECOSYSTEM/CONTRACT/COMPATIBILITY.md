# KSM compatibility contract (mixed versions on one Firebase)

Last updated: 2026-11-09 12:30
Owner: ecosystem (written by a py session, ED013). Canonical rules text for clients: `PY/CODE/firebase/DATA_LAYOUT.md` "Extension slots" (written by Phase 7 T002). This file is the POLICY; DATA_LAYOUT is the exact wire text.

## The situation this contract is for
Firebase always holds the NEWEST data. Clients (PC, phone, web, later others) update at different times, so any old client can be reading and writing the same data as a new one, for months. Tasks will get more fields, and later whole new models (for example psychological models of the owner's working style). Nothing may break for an old client, and a new client must not lose anything an old client wrote.

## Rules (CC = compatibility contract)
CC1 **Additive only.** Never rename, remove, retype or change the meaning of an existing path. A new meaning gets a NEW name (a new module), never a changed old one.
CC2 **Old attributes stay true.** A new client keeps writing the old attributes correctly, so an old client still shows the right thing: deadline edit writes `expected_at`, title edit writes `title`, completing writes `done` and `done_at`. New data is written IN ADDITION, in `ext`. A new feature never replaces an old attribute.
CC3 **Where new data goes.** Per task: `ksm/tasks/<id>/ext/<module>/...`. User-level models (not tied to one task): `ksm/ext/<module>/...`. Both are opened by ONE rules publish (Phase 7 T002). After that, new fields and new models need NO rules change. Top-level task fields stay exactly as schema 2; `meta.schema` is bumped only for a breaking change (none planned).
CC4 **Module envelope.** Module name `^[a-z][a-z0-9_]{0,29}$`; every module has `v` (whole number, 1 or more). The rules check only this envelope; the client checks the rest.
CC5 **Readers.** R1 ignore any module or field you do not know. R2 ignore a module whose `v` is higher than you implement (a bump means the meaning changed). R4 a missing or ignored module means defaults; the feature keeps working. A reader reads EVERY version it knows (read old, write latest).
CC6 **Writers.** R3 write only your own module's changed paths in one multi-path update, together with `updated_at` (server time) and one history line; never rewrite a whole task or another module. R5 never remove a module you do not own. R6 text up to 20000 characters, no arrays (use keyed maps), no `null` stored. R9 never write a module whose stored `v` is higher than yours (show "update the app" for that feature instead).
CC7 **Whole-node rewrites keep unknowns.** Where a client must rewrite a whole task (today the `move` transaction on both Python and Android), it copies the stored record and changes only its own keys, so unknown fields and modules survive. R7: a new operation that rewrites a whole task must do the same and has a test.
CC8 **Derived data must prove it is current.** A stored result that depends on a legacy attribute carries a copy of that attribute and is ignored when they differ. Example: `ext/review/math.done_ms` must equal `done_at`; if an old client reopened and re-completed the task, the review is stale and is treated as missing (R8).
CC9 **Rules only grow.** Every rules file accepts everything the previous published file accepted (superset). Order of rollout: publish rules FIRST (owner, console), then ship clients. Old scenarios stay in the rules tests forever.
CC10 **Prove it.** Every module ships: a read-tolerance vector, a frozen "old client" replica test, and the four-way matrix below. Android and Web run the same vectors through their own SYNC plans.

## Test matrix (must hold for every module)
| Writer | Reader | Must hold |
|---|---|---|
| old | new | new client shows defaults for the missing module; nothing crashes |
| new | old | old client shows the old attributes correctly; ignores `ext`; its existing features work |
| old writes a whole task (move) | new data present | `ext` survives untouched |
| new writes | old data present | only own paths and legacy attributes change |

## Known limits (honest)
- Closed lists remain in the rules: setting keys (`config/settings`, `config/devices/*/settings`), prompt roles. A NEW setting key still needs a rules publish. New models should use `ksm/ext` instead of new settings.
- The rules cannot validate inside a module. A buggy client can write bad data there; readers must treat bad module data as missing (R4).
- `ksm/ext` and `tasks/<id>/ext` are owner-only (same uid rule as everything). Sensitive models (for example psychological ones) are never sent to an AI provider without an explicit owner setting; that setting is a later decision.
- Possible later use, no rules change needed: a module `ksm/ext/app` with the oldest client version still supported, so a new client can warn an old one.
