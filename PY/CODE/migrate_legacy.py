"""
Bring old deleted KSM tasks into the DONE tab, chosen by hand (Phase 7 T012). Run from this folder:

    python migrate_legacy.py inventory [--from-export FILE]    list tasks, write legacy_plan.json (reads only)
    python migrate_legacy.py dry-run --plan legacy_plan.json   check the plan, print the exact writes (changes nothing)
    python migrate_legacy.py apply --plan legacy_plan.json --batch lm-20261109-1300
    python migrate_legacy.py verify --plan legacy_plan.json --batch lm-20261109-1300
    python migrate_legacy.py undo --batch lm-20261109-1300

Only `apply` (and `undo`) write. See app/legacy_migration.py and ACTIVE_DOCS/reference/LEGACY_MIGRATION.md.
"""
import sys

from app.legacy_migration import main

if __name__ == "__main__":
    sys.exit(main())
