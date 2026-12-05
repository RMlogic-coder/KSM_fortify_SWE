# Phase 7 owner checklist (real-world checks, L3 is yours)

Last updated: 2026-11-09

Nothing below was run by Claude: the Phase 7 screens, the timer, Firebase and the phone are proven only by tests (L2). Do the steps in order on your PC
(`cd PY/CODE && python main.py`) and tell the next session what you saw, step by step ("step 7 ok", "step 12 failed: ...").
Detail text for the screens: `T008_matrix-ui/README.md` and `T009_done-tab/README.md`. Rules steps: `T002_extension-slots/OWNER_STEPS.md`.

## A. Rules (once, before using Phase 7 for real)
1. (Best) Run the real emulator test: `cd PY/CODE/firebase/rules_tests && npm install && npm test` (needs Java; downloads the emulator once).
   Expected: all scenarios pass. It has NEVER been run (the simulator `npm run test:sim` gives 134 of 134).
2. Publish the NEW rules ONCE: Firebase console, Realtime Database, Rules, paste `database.rules.json` (same file as `T002_extension-slots/database.rules.NEW.json`), Publish.
   Expected: publish succeeds. The live rules are NOT the new ones yet (confirmed equal to the old v2 file on 2026-11-09).

## B. Screens (Matrix)
3. Add a task with an Estimate (minutes) in ADD TASK. Expected: it appears in the matrix and its detail shows the estimate.
4. Select it, press Start work. Expected: green outline on its card and the top bar shows `Working: <title> HH:MM:SS` counting up.
5. Stop work. Expected: outline and bar disappear.
6. Start work again and wait for the check-in dialog (about 15 min); answer Yes once and No once. Expected: Yes keeps the session running, No stops it.
7. Edit the task (title, deadline, estimate, note). Expected: details update; clearing the date removes the deadline; an empty title is refused with a text.
8. Look at all four themes (Sci-fi, Saffron, Slate, Forest). Expected: dialogs, the green outline and the DONE tab text are readable.

## C. Screens (DONE tab)
9. Press Done on a task that has work time and pick a rating. Expected: it leaves the matrix and is first in the DONE tab with active time, efficiency % and your rating.
10. Click it. Expected: created, completed, cell, deadline margin, sessions by day with totals, summary, history; nothing overflows when the window is narrow.
11. Change the rating, add a note, clear it. Expected: the list shows the new rating within 2 seconds.
12. Add a manual session (for example today 10:00 to 10:30), edit it, delete it (second click confirms). Expected: totals and efficiency follow each change.
13. Try an overlapping session. Expected: red refusal text, nothing saved.
14. Type in a session form and wait 5 seconds. Expected: your typing is not wiped.
15. Reopen the task. Expected: it leaves DONE and is back in the matrix.

## D. Timer safety
16. The 30 s ticker: Start work, watch the Working bar for 2 minutes. Expected: it keeps counting without a click.
17. Normal close while a task is running: Start work, close the app by its window, restart. Expected: no session is still running; the session ended at the time of the close (`shutdown_work` ran).
18. Close while running with the heartbeat: Start work, close, check the DONE/detail session list. Expected: the session's end equals the last heartbeat time, not a later time.
19. Kill the app (Task Manager, End task) while a task runs, then restart. Expected: orphan recovery closes the session at the last heartbeat time; no running session remains and no work time is lost or invented.

## E. Old Android phone (after step 2)
20. Open the old phone app. Expected: it signs in and shows every task.
21. Drag a task that has sessions to another cell on the phone, then look at it on the PC. Expected: the sessions are still there.
22. Mark a task done on the phone. Expected: it appears in the PC DONE tab WITHOUT work time or efficiency ("no efficiency (finished on the phone)").
23. Reopen that task on the PC, complete it again on the phone. Expected: its review shows as missing (no old efficiency number).

## F. Before T013 (legacy migration session)
24. Take a fresh Firebase console export (Realtime Database, three dots, Export JSON) and keep it for the session. Never paste keys.
25. Close the desktop app and do not use Time Warp during the migration (the tool uses the real clock only).
