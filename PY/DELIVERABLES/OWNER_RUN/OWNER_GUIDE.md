# Owner guide: real-world steps for Phase 7 and the legacy migration

Last updated: 2026-11-09 14:00

You do these on your PC and phone; Claude cannot. Work top to bottom. After each block, send the next session a report (format at the end) and Claude updates `OWNER_PROGRESS.md` inside the project zip. Step numbers 1 to 25 match `T010_phase7-check/OWNER_CHECKLIST.md`; 26 to 40 are new (migration and housekeeping).
Rules for you: never paste keys, passwords or the service account file. If a step fails, stop, copy the exact error text, do not continue to the next block.

## Block 0: Prepare (once)
0a. Unzip the newest `KSM_ECOSYSTEM_v###.zip` into a NEW EMPTY folder (never over an old one).
0b. Open a terminal in `KSM_ECOSYSTEM/PY/CODE`. Run `pip install -r requirements.txt` (and `pip install pytest` if you want the tests).
0c. Make sure Node.js is installed (`node -v`). Java is needed only for step 1 (`java -version`).
0d. Your keys and settings stay in your per-user config folder, not in the zip, so a fresh folder is fine.

## Block A: Rules (steps 1 and 2)
1. (Best, optional) Real emulator test: `cd firebase/rules_tests`, `npm install`, `npm test`. Needs Java and a download. Good result = all scenarios pass. Report the last 10 lines.
2. Publish the NEW rules once: Firebase console, your project, Realtime Database, Rules tab, paste the whole content of `CODE/firebase/database.rules.json`, press Publish. Claude never publishes rules. Good result = publish succeeds with no red error.
   Then go to step 20 to 21 quickly (old phone still works) before moving on. If the phone breaks, tell Claude immediately; the fix is to republish the old v2 rules (file in the T002 deliverable history, ask Claude).

## Block B: Matrix screens (steps 3 to 8)
Start the app: `cd PY/CODE`, `python main.py`.
3. ADD TASK with an Estimate (minutes). It appears in the matrix and its detail shows the estimate.
4. Select it, Start work. Green outline on the card and a top bar `Working: <title> HH:MM:SS` counting up.
5. Stop work. Outline and bar disappear.
6. Start work again, wait about 15 minutes for the check-in dialog. Answer Yes once (keeps running), No once (stops it). While waiting do steps 7 and 16.
7. Edit the task (title, deadline, estimate, note). Clearing the date removes the deadline; an empty title is refused with text.
8. Switch through all four themes (Sci-fi, Saffron, Slate, Forest). Dialogs, green outline and DONE tab text readable.

## Block C: DONE tab (steps 9 to 15)
9. Press Done on a task that has work time, pick a rating. It leaves the matrix, first in DONE with active time, efficiency % and your rating.
10. Click it: created, completed, cell, deadline margin, sessions by day with totals, summary, history. Make the window narrow: nothing overflows.
11. Change the rating, add a note, clear it. List updates within 2 seconds.
12. Add a manual session (today 10:00 to 10:30), edit it, delete it (second click confirms). Totals and efficiency follow.
13. Add an overlapping session: red refusal text, nothing saved.
14. Type in a session form and wait 5 seconds: your typing stays.
15. Reopen the task: it leaves DONE and is back in the matrix.

## Block D: Timer safety (steps 16 to 19)
16. Start work, watch the bar 2 minutes: keeps counting without clicking.
17. Start work, close the app with its window, restart: no session still running, session ended at the close time.
18. Same, then look at the session list: end time = last heartbeat time, not later.
19. Start work, kill the app (Task Manager, End task), restart: orphan recovery closes the session at the last heartbeat; no running session, no invented time.

## Block E: Old Android phone (steps 20 to 23), after step 2
20. Open the old phone app: signs in, shows every task.
21. Drag a task that has sessions to another cell on the phone, look at it on the PC: sessions still there.
22. Mark a task done on the phone: it shows in the PC DONE tab without work time ("no efficiency (finished on the phone)").
23. Reopen that task on the PC, complete it again on the phone: review shows as missing (no old efficiency).

## Block F: Before the migration (steps 24 and 25)
24. Firebase console, Realtime Database, three dots, Export JSON. Keep the file on your PC. Never paste keys; do not upload the whole file unless you accept that Claude reads your task titles (they are in it).
25. Close the desktop app; do not use Time Warp during the migration.

## Block G: Migration (steps 26 to 34; only after blocks A, B (3, 4) and C (9, 10) are ok)
Run from `PY/CODE`. Start with the new Claude session so it can read the output with you; paste outputs, not keys.
26. P1 Inventory: `python migrate_legacy.py inventory --from-export <your export file>`. Reads only. Paste the printed table (titles are fine to paste if you accept it).
27. P2 Edit `legacy_plan.json`: for each row set `action`, dates, notes. The 3 old active tasks (gym session, Matrix project review, research paper discussion) are your call; the draft marks them `decide`. Claude helps you read it, never decides what you did.
28. P3 Dry run: `python migrate_legacy.py dry-run --plan legacy_plan.json`. Needs 0 errors. Repeat 27 and 28 until you accept it. Paste the result.
29. Make a SINGLE-task plan first (keep one row, mark the rest as skipped) and dry-run it.
30. P4 Apply the single task: `python migrate_legacy.py apply --plan legacy_plan.json --batch lm-20261109-1300` (use a batch id with the real date/time). Type the phrase `MIGRATE 1 TASKS` exactly. Paste the output and the batch id.
31. P5 Verify: `python migrate_legacy.py verify --plan legacy_plan.json --batch <id>`. Every node must equal the plan.
32. Open the DONE tab: title, dates, label "Migrated task", history correct. Check the phone still shows its usual tasks.
33. Repeat 28 to 31 with the full plan (typed phrase uses the real count, e.g. `MIGRATE 11 TASKS`).
34. Take a new console export as proof; keep it.
Undo if anything is wrong: `python migrate_legacy.py undo --batch <id>`, preview first, confirm with `UNDO <n> TASKS`. Nothing is ever deleted from Firebase.

## Block H: Housekeeping (not blocking)
35. Rotate the old API keys exposed before Phase 1 (Groq, Gemini, Firebase) at the providers, then update them in the app SETTINGS.
36. Decide KD-001 (trigger phrase spaces: Python adopts Android's behavior or the difference stays). Answer "adopt" or "keep".
37. Confirm ED006 (one zip per session for the whole ecosystem): yes or no.
38. Accept or correct the starting FEATURES.md levels (only you can give L3).
39. Android scope (separate): run `gradlew test` and `assembleDebug`, paste any Gradle error.
40. After all done: tell Claude "run DOC and close Phase 7".

## How to report (paste this to the next session, with the prompt and `scope: py`)
```
owner report:
step 2: ok
step 3: ok
step 7: failed: <exact text you saw>
step 6: not done yet
rules published: yes/no    DONE tab opens in real window: yes/no
```
Words allowed: ok, failed, skipped, not done yet. Add dates if you remember them. Claude then updates the status and date of each step in `OWNER_PROGRESS.md`, raises FEATURES to L3 only for what you reported ok, and puts the new zip in your hands.

## What Claude needs from you
- The report above (at minimum steps 2, 9, 10, 24, 25 before T013).
- For failures: exact error text or what you saw versus what was expected; screenshot description is fine.
- Migration: the export file (or the printed inventory), your answers on the `decide` rows, and the dry-run/apply/verify outputs.
- Decisions 36 to 38.
