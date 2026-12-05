"""
One-time move of the tasks to the Firebase v2 layout (Phase 6B-3). Run from this folder:

    python migrate_v2.py --dry-run     (shows the plan, changes nothing)
    python migrate_v2.py               (migrate your local tasks)
    python migrate_v2.py --fresh       (start without the old tasks)

See app/migration_v2.py for exactly what it does.
"""
import sys

from app.migration_v2 import main

if __name__ == "__main__":
    sys.exit(main())
