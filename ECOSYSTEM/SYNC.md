# Sync matrix (change records against platforms)

Last updated: 2026-11-09 16:45

Cells: `origin` (this platform made the change) | `todo` (not planned yet; counts as spec lag) | `planned@T###` (a task card exists in that platform's QUEUE) |
`done@T###` (that card is finished) | `n/a` (no behavior impact there) | `skip:<reason>` (read the CHG, deliberately not applied).
Rules: the session that writes a CHG creates its row (origin cell `origin`, impacted platforms `todo`, others `n/a`). A platform session edits ONLY its own column.
`validate.py` checks every cell against the CHG's Impact line and against the platform's QUEUE.

Baseline 2026-11-08: PY (6C-4) and ANDROID (A20) are treated as equal; no open rows.

| CHG | py | android | web |
|---|---|---|---|
| CHG-001 | origin | n/a | n/a |
