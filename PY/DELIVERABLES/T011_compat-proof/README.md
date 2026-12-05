# T011: compatibility proof (old and new clients on one Firebase)

Last updated: 2026-11-09 18:10

What you can now do: run one command and see that the new desktop does not break an old client and an old client does not break new data.

- `cd CODE && python -m pytest tests/test_compat_matrix.py -q` : 35 tests (L2). A FROZEN copy of the 6C-4 client (`old_view_task`, `old_move`, marked "frozen, do not edit") is run against records that carry `ext/plan`, `ext/work` (one still running), `ext/review`, an unknown module `ext/future_model` and an unknown top-level field.
  - old writer, new reader: missing modules read as defaults, nothing crashes, nothing is written while reading;
  - new writer, old reader: title, deadline, done and done_at stay correct, history is shown, `ext` is ignored;
  - old whole-task `move`: every module and unknown field survives byte for byte;
  - new writer on old data: only its own paths plus `updated_at` and one history line change.
- Cases M1 to M8 of PHASE7_DESIGN 1b each have a test (M2 stale review treated as missing; M6 a higher `v` is ignored and never written).
- Shared vector for other platforms: `ECOSYSTEM/CONTRACT/test_vectors/compat_matrix.json` (16 cases: review currency, the old move, new writers, the higher-version refusal), run by `python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py` (all PASS).
- Fixture: `CODE/tests/fixtures/compat_v2_tasks.json` (made-up records, no real task text).

Honest limits: the Android drag and read behavior is proven only by this replica of the contract and by code reading, not by running Android; the T010 owner checklist covers the real phone. No app code was changed.
