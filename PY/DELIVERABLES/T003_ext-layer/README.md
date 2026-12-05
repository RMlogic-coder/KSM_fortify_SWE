# T003: generic ext layer (PY)
Last updated: 2026-11-09 16:51

What you can now do (code level, no screen yet; WebAPI untouched):
- `app/task_ext.py`: tolerant reader (`module_of`, `ext_of`, `stored_version`, `review_is_current`) and validating writer helpers (`ext_paths`, `clean_ext`).
- `TaskOps.set_ext(task_id, module, version, fields, line)`: one multi-path update of only the named paths; `None` deletes a path; bad names, paths or values (over 20000 characters, lists) are refused with state `invalid`; a module written by a newer app (higher stored `v`) is never written (R9).
- `TaskOps.set_done(task_id, done, fields=ext paths)`: Done plus the review in ONE update (used by T004/T006). `TaskOps.add_task(..., ext=...)`.
- `TaskStore.every_task()` (done included), `get_task()`, `set_ext()`, `add_task(..., ext=)`; task views now also carry `ext`, `done`, `done_ms`, `created_ms`, `expected_ms`.
- Shared vector `ECOSYSTEM/CONTRACT/test_vectors/task_ext_read.json` (14 cases), run by `python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py`.
Tests: `CODE/tests/test_task_ext.py` (65). Level: L2. Not proven here: a frozen old client against new data (T011), the real emulator, the rules publish.
