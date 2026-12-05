# Task queue (index only; details live in tasks/T###.md)

Line format: `- [ ] T### | W# | S/M | deps: T001, T002 or none | title`
Markers: `[ ]` ready/waiting, `[~]` in progress (max one), `[x]` done (move under Done).
Ready = `[ ]` and all deps are `[x]`. Lowest wave first, then lowest ID.
Every line needs a card `ACTIVE_DOCS/tasks/T###.md`. Wave and deps here must match the card (validate.py checks).

## Ready / waiting
Phase 7: Done tab, work sessions, efficiency, editing (design: `ACTIVE_DOCS/reference/PHASE7_DESIGN.md`)
- [~] T013 | W9 | S | deps: T010, T012 | Legacy migration session with the owner (INTERRUPTED 2026-11-09: owner preconditions not confirmed, nothing run)

## Done
- [x] T010 | W8 | S | deps: T009, T011 | Phase 7 check and owner checklist (done 2026-11-09; L2; pytest 991, UI 80, simulator 134, vectors PASS; real emulator and owner checks NOT run)
- [x] T009 | W7 | M | deps: T008 | DONE tab UI (done 2026-11-09; L2, UI 80 passed, real window not run)
- [x] T012 | W6 | M | deps: T006 | Legacy migration tool: inventory, plan file, dry run, apply, verify, undo (done 2026-11-09; L2, never run against Firebase)
- [x] T008 | W6 | M | deps: T007 | Matrix tab UI: Done, Start/Stop, Edit, running highlight, check-in (done 2026-11-09; L2, real window not run)
- [x] T011 | W5 | M | deps: T006 | Compatibility proof: frozen old client, four-way matrix, shared vector (done 2026-11-09; L2)
- [x] T007 | W5 | M | deps: T006 | WebAPI methods, ticker and shutdown hook (done 2026-11-09; L2)
- [x] T006 | W4 | S | deps: T004, T005 | Efficiency math f1 and the completion glue (with vectors) (done 2026-11-09; L2)
- [x] T001 | W1 | S | deps: none | Map the existing code into PROJECT_MAP.md (done 2026-11-08 during migration)
- [x] T005 | W3 | M | deps: T003 | Work-session engine (timer, check-ins, heartbeat, manual sessions) (done 2026-11-09; L2)
- [x] T004 | W3 | M | deps: T003 | Done, Reopen, Edit task and the completed list in TaskStore (done 2026-11-09; L2)
- [x] T003 | W2 | M | deps: T002 | Generic ext layer in TaskOps and TaskStore, tolerant reader, vectors (done 2026-11-09; L2)
- [x] T002 | W1 | M | deps: none | Extension slots: rules, contract text, rules tests, CHG-001 (done 2026-11-09; rules NOT yet published by the owner)
