# T007: WebAPI methods, ticker and shutdown hook

Code (no screen yet; T008 and T009 call these from the page): `CODE/app/gui/web_api.py`, `CODE/app/gui/main_window.py`.
New public WebAPI methods (12): `start_work(task_id)`, `stop_work()`, `answer_checkin(keep_going)`, `add_work_session / edit_work_session(task_id, [key,] start_date, start_time, stop_date, stop_time)` (LOCAL "YYYY-MM-DD" and "HH:MM"), `delete_work_session(task_id, key)`, `done_task(task_id, rating=None, note="")`, `reopen_task(task_id)`, `set_self_rating(task_id, rating, note="")` ("" removes), `edit_task(task_id, fields)` (keys title, date, time, estimate_min, note; "" clears), `get_done_tasks()`, `shutdown_work()`.
Changed: `get_snapshot()` adds `work` = `{"running": {task_id, title, session_key, start_ms, elapsed_ms, checkin_due, checkin_deadline_ms} | None}`; `add_task(..., estimate_min=None, note=None)`.
A private daemon ticker calls `tick()` every 30 s (heartbeat, check-in, 2-minute no-answer stop); orphan recovery runs once when the store is ready; `main_window.run` calls `api.shutdown_work()` before `store.stop()`. A manual session change on a done task recalculates its result (`refresh_math`).
Tests: `CODE/tests/test_task_api.py` (19). Level L2: no real window, GUI, Firebase or phone check.
