# Shared test vectors

Last updated: 2026-11-09 18:10
A vector set is a JSON file of input -> expected output cases that every platform runs. It finds behavior mismatches that no document can.

## Format
```
{"vector_set": "<name>", "feature": "F###", "version": 1, "contract_status": "proposed|agreed", "about": "...",
 "cases": [{"id": "t01", "<inputs...>": ..., "expect": ..., "note": "...", "known_divergence": {"py": "KD-001"}}]}
```
- `expect` is what the CONTRACT says. A platform that differs on purpose lists itself under `known_divergence` with a KD id from `../KNOWN_DIVERGENCES.md`.
- Results: PASS (matches), KNOWN (differs, listed), FAIL (differs, not listed = a real bug or an unrecorded divergence).
- `contract_status: proposed` = the owner has not agreed this is the rule yet.

## Runners
| Platform | Runner | Status |
|---|---|---|
| py | `python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py` (run from the ecosystem root; stubs only the missing third-party imports) | works for `trigger_phrase.json`, `task_ext_read.json` (calls `task_ext.module_of`) `completion_efficiency.json` (calls `task_review.compute_math`) and `compat_matrix.json` (calls `task_ext.review_is_current`, `TaskOps.set_ext/set_fields/set_done` on the in-memory tree, plus a copy of the old `move` transaction) |
| android | JUnit test that reads the same file (the current equivalent is `ChatTest.triggerIsFoundEvenWithOddSpaces`) | not written yet: a task for a SYNC/WORK session in ANDROID scope |
| web | none | WEB is a placeholder |

## Rules
1. A CHG with behavior impact ships vectors in this folder (or says in its "Test vectors" section why the behavior cannot be machine-checked).
2. Add a vector set when you find a mismatch, before fixing it: the fix is done when the vector passes.
3. Never put real keys, personal data or real task text in a vector.
