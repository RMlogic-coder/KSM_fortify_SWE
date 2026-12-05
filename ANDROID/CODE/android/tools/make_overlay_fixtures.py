"""Makes the golden file for the Android phase A6 overlay test (waiting operations shown on top of the last snapshot). It is
produced by the REAL Python function `apply_op` of the desktop (data_store.py), never typed by hand.

Run from anywhere:
    python make_overlay_fixtures.py <path to KSM_PROJECT/CODE> <output folder, normally ../app/src/test/resources>

Writes: overlay_cases.json  ([{name, snap, ops, expected}]; expected = the snapshot after applying `ops` in order)
Touches no network, no real settings folder, no real data.
"""
import copy
import json
import os
import sys
import tempfile
from pathlib import Path

CODE = Path(sys.argv[1]).resolve()
OUT = Path(sys.argv[2]).resolve()
os.environ["KSM_CONFIG_DIR"] = tempfile.mkdtemp(prefix="ksm-fixture-config-")
os.environ["KSM_DISABLE_KEYRING"] = "1"
sys.path.insert(0, str(CODE))

from app.data_store import apply_op  # noqa: E402

OUT.mkdir(parents=True, exist_ok=True)
T0 = 1793600000000


def task(title="T", imp=2, urg=2, **extra):
    r = {"title": title, "imp": imp, "urg": urg, "created_at": "2026-11-02T10:00:00Z", "updated_at": T0 - 5000,
         "history": {"h1793599990000-aaaa": {"at_ms": T0 - 10000, "line": "[MANUAL] Created."}}}
    r.update(extra)
    return r


def op(kind, tid, key=None, **extra):
    o = {"op": kind, "id": tid, "at_ms": T0 + 1000, "op_id": "x"}
    if key is not None:
        o["key"] = key
    o.update(extra)
    return o


K1, K2, K3 = "h1793600001000-bbbb", "h1793600002000-cccc", "h1793600003000-dddd"
new_task = {"title": "Made offline", "imp": 1, "urg": 1, "created_at": "2026-11-03T08:00:00Z", "expected_at": "2026-11-04T18:29:59Z"}

cases = [
    ("add to empty", {}, [op("add", "p1", K1, task=new_task, line="[MANUAL] Created.")]),
    ("add without line", {}, [op("add", "p1", K1, task=new_task)]),
    ("add without key", {}, [op("add", "p1", None, task=new_task, line="Created.")]),
    ("add when already there keeps the stored task", {"p1": task("Stored")}, [op("add", "p1", K1, task=new_task, line="x")]),
    ("add twice", {}, [op("add", "p1", K1, task=new_task), op("add", "p1", K1, task=new_task)]),
    ("move up both", {"a": task(imp=1, urg=1)}, [op("move", "a", K1, imp=2, urg=3, line="[MANUAL] Migrated: 1,1 -> 2,3")]),
    ("move urgency only", {"a": task(imp=2, urg=1)}, [op("move", "a", K1, imp=2, urg=3)]),
    ("move never lowers", {"a": task(imp=3, urg=3)}, [op("move", "a", K1, imp=1, urg=1, line="down")]),
    ("move mixed keeps the higher of each", {"a": task(imp=3, urg=1)}, [op("move", "a", K1, imp=2, urg=3, line="mixed")]),
    ("move to same cell is nothing", {"a": task(imp=2, urg=2)}, [op("move", "a", K1, imp=2, urg=2, line="same")]),
    ("move without line gets the default text", {"a": task(imp=1, urg=1)}, [op("move", "a", K1, imp=3, urg=2)]),
    ("move of a missing task", {"a": task()}, [op("move", "zzz", K1, imp=3, urg=3)]),
    ("move of a deleted task", {"a": task(deleted=True)}, [op("move", "a", K1, imp=3, urg=3)]),
    ("move twice", {"a": task(imp=1, urg=1)}, [op("move", "a", K1, imp=2, urg=2), op("move", "a", K1, imp=2, urg=2)]),
    ("auto escalation key", {"a": task(imp=2, urg=1)}, [op("move", "a", "auto-24h", imp=1, urg=3, line="[AUTO] Urgency raised to 3: 24 hours or less left.")]),
    ("move on a task without history", {"a": {"title": "T", "imp": 1, "urg": 1}}, [op("move", "a", K1, imp=2, urg=2, line="m")]),
    ("move on a task with a broken history", {"a": {"title": "T", "imp": 1, "urg": 1, "history": "oops"}}, [op("move", "a", K1, imp=2, urg=2, line="m")]),
    ("delete", {"a": task()}, [op("delete", "a")]),
    ("delete of a missing task", {"a": task()}, [op("delete", "zzz")]),
    ("delete twice", {"a": task()}, [op("delete", "a"), op("delete", "a")]),
    ("anything after a delete is ignored", {"a": task()}, [op("delete", "a"), op("move", "a", K1, imp=3, urg=3), op("history", "a", K2, line="late"), op("done", "a", K3, done=True)]),
    ("done", {"a": task()}, [op("done", "a", K1, done=True)]),
    ("reopen", {"a": task(done=True, done_at=T0 - 1)}, [op("done", "a", K1, done=False)]),
    ("history entry", {"a": task()}, [op("history", "a", K1, line="[MANUAL] a note")]),
    ("history entry with empty line", {"a": task()}, [op("history", "a", K1, line="")]),
    ("set title and deadline", {"a": task(expected_at="2026-11-05T00:00:00Z")}, [op("set", "a", K1, fields={"title": "New", "expected_at": "2026-11-09T10:00:00Z"}, line="[MANUAL] edit")]),
    ("set clears the deadline", {"a": task(expected_at="2026-11-05T00:00:00Z")}, [op("set", "a", K1, fields={"expected_at": None}, line="")]),
    ("set without line writes no history", {"a": task()}, [op("set", "a", K1, fields={"title": "Only title"})]),
    ("unknown operation changes nothing", {"a": task()}, [op("frobnicate", "a", K1)]),
    ("operation on a record without a title", {"a": {"imp": 1, "urg": 1}}, [op("delete", "a")]),
    ("sequence add move delete", {}, [op("add", "p1", K1, task=new_task, line="c"), op("move", "p1", K2, imp=2, urg=3, line="m"), op("delete", "p1")]),
    ("two tasks and a mix", {"a": task("A", 1, 1), "b": task("B", 2, 2)},
     [op("move", "a", K1, imp=2, urg=1, line="a up"), op("delete", "b"), op("add", "c", K2, task=new_task)]),
    ("op id given as a number", {"7": task()}, [{"op": "delete", "id": 7, "at_ms": T0, "op_id": "y"}]),
]

out = []
for name, snap, ops in cases:
    work = copy.deepcopy(snap)
    for o in ops:
        apply_op(work, copy.deepcopy(o))
    out.append({"name": name, "snap": snap, "ops": ops, "expected": work})
(OUT / "overlay_cases.json").write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
print("wrote overlay_cases.json with", len(out), "cases")
