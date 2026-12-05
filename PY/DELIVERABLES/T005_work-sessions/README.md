# T005: work-session engine (PY)
Last updated: 2026-11-09 16:57

Code level only (no screen, no ticker, no shutdown hook yet; T007 wires them). `CODE/app/work_sessions.py`, class `WorkSessions(store, device_id, clock, beat_path)`:
- `start(task_id)` / `stop()` / `stop_all()`: one running task at a time (starting B stops A at the same millisecond); refused for done, deleted or missing tasks, while the Time Warp is on, and for a `work` module written by a newer app.
- `tick()` (call about every 30 s): heartbeat file, check-in at 15, 45, 90, 150, 210 ... minutes, no answer in 2 minutes stops the session at the moment the prompt appeared, a task finished or deleted elsewhere stops the session. `answer_checkin(keep_going)`.
- `recover_orphans()`: a session left open on THIS device is closed at the last heartbeat (`src` auto); other devices' sessions are left alone.
- `add_session` / `edit_session` / `delete_session`: no overlap with any task's session (running included), no future stop, at most 24 h, one history line each; allowed on a done task.
- `sessions_of`, `total_ms`, `running`, and helpers `checkin_offset_ms`, `split_by_local_day`, `new_session_key`, `length_text`.
Tests: `CODE/tests/test_work_sessions.py` (32, fake clock). Level L2.
