#!/usr/bin/env python3
"""Runs the shared vectors against the PYTHON code (PY/CODE). Usage (from the ecosystem root):
    python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py
PASS = matches the contract. KNOWN = differs, and the case lists a known_divergence for py. FAIL = differs with no known divergence (exit 1).
Needs only the standard library: the 'groq' import inside app.ai_assistant is stubbed here because the vectors never call the network."""
import json, os, sys, tempfile, types
from pathlib import Path

here = Path(__file__).resolve().parent
root = here.parents[2]
os.environ["KSM_CONFIG_DIR"] = tempfile.mkdtemp(prefix="ksm-vec-")
os.environ["KSM_DISABLE_KEYRING"] = "1"
sys.path.insert(0, str(root / "PY" / "CODE"))
for name in ("groq", "dotenv", "keyring"):
    try:
        __import__(name)
    except Exception:
        sys.modules[name] = types.ModuleType(name)
        if name == "dotenv":
            sys.modules[name].load_dotenv = lambda *a, **k: None
from app import ai_assistant as ai  # noqa: E402

fn = None
for _, obj in vars(ai).items():
    if isinstance(obj, type) and hasattr(obj, "reply_contains_trigger"):
        fn = obj.reply_contains_trigger
        break
if fn is None:
    sys.exit("could not find reply_contains_trigger in PY/CODE/app/ai_assistant.py")

bad = 0
data = json.loads((here / "trigger_phrase.json").read_text(encoding="utf-8"))
for c in data["cases"]:
    got = fn(c["reply"])
    if got == c["expect"]:
        status = "PASS "
    elif "py" in c.get("known_divergence", {}):
        status = "KNOWN"
    else:
        status, bad = "FAIL ", bad + 1
    print(f"{status} {c['id']} expect={c['expect']} got={got} {c.get('known_divergence', {}).get('py', '')} {c.get('note', '')}")
# ---- task_ext_read.json (PY T003): the tolerant reader of task extension modules ----
from app import task_ext  # noqa: E402
data = json.loads((here / "task_ext_read.json").read_text(encoding="utf-8"))
for c in data["cases"]:
    got = task_ext.module_of(c["record"], c["module"], c["known_version"])
    if got == c["expect"]:
        status = "PASS "
    elif "py" in c.get("known_divergence", {}):
        status = "KNOWN"
    else:
        status, bad = "FAIL ", bad + 1
    print(f"{status} task_ext_read {c['id']} expect={c['expect']} got={got} {c.get('note', '')}")
# ---- completion_efficiency.json (PY T006): formula f1 of review/math ----
from app import task_review  # noqa: E402
data = json.loads((here / "completion_efficiency.json").read_text(encoding="utf-8"))
for c in data["cases"]:
    got = task_review.compute_math(**c["input"])
    if got == c["expect"]:
        status = "PASS "
    elif "py" in c.get("known_divergence", {}):
        status = "KNOWN"
    else:
        status, bad = "FAIL ", bad + 1
    print(f"{status} completion_efficiency {c['id']} {c.get('note', '')}" + ("" if status == "PASS " else f" expect={c['expect']} got={got}"))
# ---- compat_matrix.json (PY T011): mixed-version compatibility (review currency, the old whole-task move, new writers) ----
import copy  # noqa: E402
from app import cloud_tasks  # noqa: E402
from app.cloud_sync import MemoryTreeCloud, TransactionAbort  # noqa: E402


def _canon(v):
    return json.dumps(v, sort_keys=True)


def _leaves(v, prefix=""):
    if isinstance(v, dict):
        out = {}
        for k, x in v.items():
            out.update(_leaves(x, f"{prefix}{k}/"))
        return out
    return {prefix.rstrip("/"): v}


def _get_path(rec, path):
    node = rec
    for part in path.split("/"):
        if not isinstance(node, dict) or part not in node:
            return "<absent>"
        node = node[part]
    return node


def _old_move(cloud, node, imp, urg):
    """The 6C-4 whole-task move transaction (copies the stored record), as the contract describes it."""
    def raise_to(cur):
        if not isinstance(cur, dict) or "title" not in cur or cur.get("deleted") is True:
            raise TransactionAbort()
        new = json.loads(json.dumps(cur))
        new["imp"], new["urg"] = max(int(cur.get("imp") or 1), imp), max(int(cur.get("urg") or 1), urg)
        new["updated_at"] = {".sv": "timestamp"}
        new.setdefault("history", {})["hvec1"] = {"at_ms": 1, "line": "moved"}
        return new
    cloud.transaction(node, raise_to)


def _run_compat(c):
    """Returns (got, expected) for one case; equal = PASS."""
    node = "ksm/tasks/t1"
    kind = c["kind"]
    if kind == "review_current":
        return task_ext.review_is_current(c["record"]), c["expect"]
    cloud = MemoryTreeCloud(clock=lambda: 1793700000000)
    cloud.set("ksm/meta/schema", 2)
    cloud.set(node, c["record"])
    before = cloud.get(node)
    ex = c["expect"]
    if kind == "move":
        _old_move(cloud, node, c["op"]["imp"], c["op"]["urg"])
        after = cloud.get(node)
        got = {"imp": after["imp"], "urg": after["urg"],
               "unchanged": [k for k in ex["unchanged"] if _canon(after.get(k)) == _canon(before.get(k))],
               "history_added": len(after["history"]) - len(before.get("history") or {})}
        return got, ex
    ctr = iter(range(1793700001000, 1793700099000))
    ops = cloud_tasks.TaskOps(cloud, clock=lambda: next(ctr))
    op = c["op"]
    if op["kind"] == "set_ext":
        res = ops.set_ext("t1", op["module"], op["version"], op["fields"])
    elif op["kind"] == "set_fields":
        res = ops.set_fields("t1", title=op.get("title"), expected_at=op.get("expected_at", "unchanged"), line=op.get("line", ""))
    else:
        e = op.get("ext")
        fields = task_ext.ext_paths(e["module"], e["version"], e["fields"]) if e else None
        res = ops.set_done("t1", op["done"], fields=fields, at_ms=op.get("at_ms"))
    after = cloud.get(node)
    a, b = _leaves(before), _leaves(after)
    paths = sorted(p for p in set(a) | set(b) if a.get(p, "<absent>") != b.get(p, "<absent>"))
    got = {"refused": not res.ok,
           "changed": [p for p in paths if not p.startswith("history/")],
           "history_added": len({p.split("/")[1] for p in paths if p.startswith("history/")}),
           "old_attrs": {"title": after.get("title"), "imp": after.get("imp"), "urg": after.get("urg"), "expected_at": after.get("expected_at"),
                         "done": after.get("done") is True, "done_at": after.get("done_at")}}
    if "unchanged" in ex:
        got["unchanged"] = [p for p in ex["unchanged"] if _canon(_get_path(after, p)) == _canon(_get_path(before, p))]
    return got, ex


data = json.loads((here / "compat_matrix.json").read_text(encoding="utf-8"))
for c in data["cases"]:
    try:
        got, want = _run_compat(c)
    except Exception as e:  # noqa: BLE001 - a crash is a FAIL, never a silent pass
        got, want = f"crash {type(e).__name__}: {e}", c["expect"]
    if got == want:
        status = "PASS "
    elif "py" in c.get("known_divergence", {}):
        status = "KNOWN"
    else:
        status, bad = "FAIL ", bad + 1
    print(f"{status} compat_matrix {c['id']} {c.get('note', '')[:70]}" + ("" if status == "PASS " else f" expect={want} got={got}"))
print("py vectors:", "FAILED" if bad else "OK")
sys.exit(1 if bad else 0)
