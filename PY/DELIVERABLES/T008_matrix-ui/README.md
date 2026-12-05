# T008: Matrix tab UI for Phase 7 (work timer, Done, Edit)

Last updated: 2026-11-09 1159

What you can now do in the desktop window (code in `CODE/app/gui/webui/`; **not yet checked in a real window**):
- Click a task: the detail panel has **Start work / Stop work**, **Done**, **Edit** (and Delete as before). It also shows the estimate and note of the task.
- **Start work** runs the timer for that task. Its card in the matrix gets a green outline and the top bar shows `Working: <title> HH:MM:SS`. The button on the running task reads **Stop work**.
- **Done** opens a rating dialog (1 Lowest, 2 Below average, 3 Average, 4 Good, 5 My best, or Skip). The task leaves the matrix (the DONE tab comes in T009).
- **Edit** (active tasks only): title, deadline date and time (clear the date to remove the deadline), estimate in minutes, note. Only changed fields are sent; an empty title is refused.
- The **ADD TASK** form has an optional **Estimate (minutes)**.
- A **check-in** dialog appears when the engine asks "still working?" (Yes keeps going, No stops). It closes by itself if the server already stopped the session.
- Any refusal from the API (`ok: false`) is shown as text.

Tests: `cd CODE/tests/ui && npm install && npm test` -> 70 passed (57 old + 13 new). Real-window check by the owner: NOT done (see the session note for the checklist).

## Owner check in the real window (moved here from the T008 session note, 2026-11-09)
1. Select a task, press Start work: green outline and the "Working:" bar count up.
2. Stop work clears both.
3. Done: rating dialog, pick a step, the task leaves the matrix.
4. Edit: change title, deadline, estimate, note, save; the details update.
5. Add a task with an Estimate.
6. Wait for a check-in dialog (15 min) and answer both ways.
7. The dialogs and the green outline are readable in all four themes.
