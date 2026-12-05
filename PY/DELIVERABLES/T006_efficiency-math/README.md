# T006: efficiency math f1 and the completion glue

Code (no screen yet; T007 wires it to the window): `CODE/app/task_review.py`
- Pure: `compute_math` (formula f1, whole-number half-up rounding), `review_paths`, `format_duration_ms`, `efficiency_text`, `RATING_LABELS`.
- Glue: `complete(store, work, task_id, rating=None, note="")` (stops this task's running session, ONE update with `done`, `done_at`, `ext/review/math` and optionally `ext/review/self`), `rate(store, task_id, rating, note)`, `refresh_math(store, work, task_id)` (after a manual session change on a done task, D022).
Shared vector: `ECOSYSTEM/CONTRACT/test_vectors/completion_efficiency.json` (16 cases; `run_py.py` PASS). Tests: `CODE/tests/test_task_review.py` (29).
Small additions outside Writes (logged as scope escapes): optional `at_ms` and `line` on `TaskOps.set_done` / `TaskStore.set_done` (done_at must equal `review/math.done_ms`; the history line names an old result), mirrored in `apply_op`.
Level L2 only: no GUI, real Firebase or phone check.
