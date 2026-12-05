# T009: DONE tab (what you can now do)

Last updated: 2026-11-09

A new **DONE** tab sits right after MATRIX. It lists every completed task, newest completion first (title, completed date, cell, active time, efficiency %, your rating). Click a task to see:

- created (when and how), completed, cell at completion, deadline (on time / late, margin %)
- calendar time and active time, efficiency text (or "no efficiency (finished on the phone)" when the phone completed it; never a made-up number)
- work sessions grouped by day with day totals; add, edit, delete a session (delete asks twice; a session over midnight is edited as one piece)
- your 1 to 5 rating (change it, add a note, or clear it)
- full history, and **Reopen** (the task goes back to the Matrix)
- a task brought in by the migration tool shows "Migrated task", where its completed date came from (exact / about / assumed), "last known cell" when that applies, and no work time or efficiency

Level: **L2** (jsdom suite 80 passed = 70 old + 10 new; pytest 991 passed, no Python changed). **NOT checked in a real window** (L3 is yours).

## Your 5-minute real-window check (`cd CODE && python main.py`)
1. Tab order: MATRIX, DONE, AI CHAT, ... The DONE tab opens and shows "No completed tasks yet." or your finished tasks.
2. In MATRIX: Start work on a task, wait a minute, Done with a rating. Open DONE: the task is first, with active time and an efficiency %.
3. Click it: created, completed, deadline margin, sessions by day, summary all look right and nothing overflows the right panel (resize the window narrow as well).
4. Change the rating (click 1 to 5, Clear rating). The list shows the new rating within 2 seconds.
5. Add a session (for example today 10:00 to 10:30), then Edit it, then Delete it (second click confirms). Totals and efficiency follow.
6. Try an overlapping session: a red refusal text appears, nothing is saved.
7. Reopen the task: it leaves DONE and is back in MATRIX.
8. Type in a session form and wait 5 seconds: your typing is not wiped.
9. Check all four themes (Sci-fi, Saffron, Slate, Forest): text readable on the DONE tab.
