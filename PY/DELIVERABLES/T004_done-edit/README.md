# T004: Done, Reopen, Edit, completed list (PY)
Last updated: 2026-11-09 16:53

Code level only (no screen or WebAPI yet; T007 wires them). New `TaskStore` methods:
- `set_done(task_id, extra_fields=None)`: marks an active task done (keeps cell and history); `extra_fields` = ready-made `ext/...` paths in the SAME update (T006 puts the review there). Refuses missing, deleted or already-done tasks without writing.
- `reopen_task(task_id)`: back in the same cell with all history.
- `done_tasks()`: done tasks, newest completion first (old-client completions included).
- `edit_task(task_id, title, expected_at, estimate_min, note)`: ONE update and ONE history line ("Edited: ..."); `None` clears deadline, estimate, note; imp and urg never change; done, deleted and missing tasks are refused; unchanged input writes nothing.
- `add_task(..., estimate_min=None, note=None)` writes `ext/plan`.
Also `TaskOps.set_fields(..., ext_fields=)` (small scope escape, see the session note). Tests: `CODE/tests/test_task_done_edit.py` (17). Level L2.
