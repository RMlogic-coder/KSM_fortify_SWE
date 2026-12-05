# T013 legacy migration: RESULT (INTERRUPTED, nothing migrated)

Last updated: 2026-11-09 13:30

Status: INTERRUPTED at acceptance point (1). No batch id, no counts, no Firebase access, no plan file, nothing to undo.

## Why it stopped
The card requires the owner to confirm in the message that (a) the NEW rules are published (OWNER_CHECKLIST steps 1 and 2) and (b) the DONE tab opens in the real window. The prompt contained only `scope: py`, so neither was confirmed. Claude cannot run P4/P5 (no live database) and does not assume owner checks.

## Missing before T013 can run
- OWNER_CHECKLIST step 2: publish the new rules once (step 1, the real emulator test, is best but optional).
- Real window opens and the DONE tab shows (checklist steps 9 and 10 at least).
- Step 24: fresh Firebase console export (never paste keys). Step 25: desktop app closed, no Time Warp.

## Resume point
Next session: attach this zip, paste the prompt with `scope: py` AND a line like `owner confirms: rules published, DONE tab opens in the real window` plus the export / `inventory` output. Then follow LEGACY_MIGRATION section 5 (P0 to P6): inventory, owner edits `legacy_plan.json`, dry-run accepted, first live run = a single-task plan, apply, verify.

## Undo command (once a batch exists)
`python migrate_legacy.py undo --batch <id>` (typed phrase `UNDO <n> TASKS`). Not applicable yet.

## FEATURES
F025 py stays L2 (nothing owner-confirmed).
