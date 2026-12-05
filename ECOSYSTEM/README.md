# KSM ecosystem: what this folder is

Last updated: 2026-11-08 20:30

KSM runs on several platforms against one Firebase (PY desktop app, ANDROID app, WEB later). This folder is the **master**: it holds no app code.
It holds the things that must stay the same everywhere, and the bookkeeping that tells each platform what it still has to catch up on.

## What lives where
| Path | What | Who writes it |
|---|---|---|
| `STATE.md` | master state: version, next scope, open questions | every session |
| `FEATURES.md` | ledger: every feature, its reference platform, and how far each platform has it (L0-L3) | the session that adds or changes a feature |
| `CHANGES/CHG-###.md` | one immutable record per behavior change: what changed, contract delta, test vectors, traps, platform impact | the session that changed the behavior (ANY platform) |
| `SYNC.md` | matrix: each CHG against each platform (todo / planned / done); spec lag is counted from it | origin session fills the row; each platform updates its own column only |
| `CONTRACT/` | what must behave the same: index of contract artifacts, known divergences, shared test vectors | ecosystem scope, or a platform scope when it adds vectors |
| `SYMBOL_MAP.md` | PY module <-> ANDROID class <-> WEB module, so hints in a CHG are quick to write and check | any session that finds it wrong |
| `DECISIONS.md` | why the ecosystem works this way | ecosystem scope |
| `PLANS/` | cross-platform plans (one file per plan) | ecosystem scope |

## Source of truth (the rule that makes this dynamic)
There is no fixed "main platform". Truth is layered, strongest first:
1. **CONTRACT** (`CONTRACT/INDEX.md` lists the artifacts) and the **test vectors**. Where they speak, they decide.
2. **The reference implementation of that feature**: the platform named in the `Ref` column of `FEATURES.md` (a CHG can name a different `Reference:` for that change). Where the contract is silent, the reference platform's code decides.
3. Docs. Inside one platform, code beats its own docs.
The reference can move: when a feature is first built on Android, or the owner decides the Android behavior is the better one, a CHG or a decision records `Ref: android`. Nothing in the process assumes Python is the reference.

## Levels (FEATURES.md cells)
`L0` not implemented. `L1` coded, not proven. `L2` automated tests pass (pytest, JUnit, the shared vectors). `L3` verified by the owner on a real run (desktop window, phone, console). `n/a` does not apply to that platform (reason in Notes).
Never raise a level you did not see. L3 is only for something the owner confirmed.

## Spec lag
Spec lag of a platform = number of `todo` cells in its column of `SYNC.md` (changes from other platforms that nobody has planned yet). It is derived, never stored. 3 or more: that platform's next session must be SYNC mode. 6 or more: WORK is refused there unless the owner types `force`.
