# T012: legacy migration tool (built, tested, NOT run against Firebase)

What you can do now (on your PC, from `PY/CODE`, after Phase 7 is finished and the new rules are published; the real run is T013):

    python migrate_legacy.py inventory                         # reads Firebase, writes legacy_plan.json with recommendations
    python migrate_legacy.py inventory --from-export FILE      # same, from a console export file
    python migrate_legacy.py dry-run --plan legacy_plan.json   # checks every rule, prints the exact writes, changes nothing
    python migrate_legacy.py apply --plan legacy_plan.json --batch lm-20261109-1300
    python migrate_legacy.py verify --plan legacy_plan.json --batch lm-20261109-1300
    python migrate_legacy.py undo --batch lm-20261109-1300

Safety: dry run is the default; `apply` shows the dry run first and needs the typed phrase `MIGRATE <n> TASKS`; a backup of every touched node is saved
before the first write (`<config folder>/migrations/<batch>/before.json`); `undo` previews unless confirmed with `UNDO <n> TASKS`; nothing is deleted;
`inventory` never overwrites an existing plan (use `--overwrite`). Deleted tasks become NEW done tasks `m-<old id>` (the old ones stay); active old tasks
can be marked done in place. Close the desktop app's Time Warp first (the tool uses the real clock only).

Procedure and rules: `ACTIVE_DOCS/reference/LEGACY_MIGRATION.md`. Code: `CODE/app/legacy_migration.py`. Tests: `CODE/tests/test_legacy_migration.py` (66).
