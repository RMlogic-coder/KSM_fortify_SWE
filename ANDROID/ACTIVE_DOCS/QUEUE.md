# Task queue (index only; details live in tasks/T###.md)

Line format: `- [ ] T### | W# | S/M | deps: T001, T002 or none | title`
Markers: `[ ]` ready/waiting, `[~]` in progress (max one), `[x]` done (move under Done).
Ready = `[ ]` and all deps are `[x]`. Lowest wave first, then lowest ID.
Every line needs a card `ACTIVE_DOCS/tasks/T###.md`. Wave and deps here must match the card (validate.py checks).

## Ready / waiting
- [ ] T002 | W2 | S | deps: T001 | Fix compile or build errors from the owner's first Gradle build (needs the error text)
- [ ] T003 | W3 | M | deps: T002 | A21 acceptance: record the owner's S1-S7 and phone-check results, sign the parity table

## Done
- [x] T001 | W1 | S | deps: none | Map the code and migrate the old template (done 2026-11-08)
