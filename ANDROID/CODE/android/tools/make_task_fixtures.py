"""Makes the golden files that the Android phase A3 tests compare against. They are produced by the REAL Python code of the
desktop (cloud_tasks.py, cloud_sync.py, data_store.py) and by the local rules simulator, never typed by hand.

Run from anywhere (Node.js is needed for rules_cases.json):
    python make_task_fixtures.py <path to KSM_PROJECT/CODE> <output folder, normally ../app/src/test/resources>

Writes: time_cases.json, escalation_cases.json, key_cases.json, ops_golden.json, rules_cases.json
Touches no network, no real settings folder, no real data.
"""
import json
import os
import random
import subprocess
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

CODE = Path(sys.argv[1]).resolve()
OUT = Path(sys.argv[2]).resolve()
os.environ["KSM_CONFIG_DIR"] = tempfile.mkdtemp(prefix="ksm-fixture-config-")
os.environ["KSM_DISABLE_KEYRING"] = "1"
sys.path.insert(0, str(CODE))

from app import cloud_sync as cs                      # noqa: E402
from app.cloud_sync import CloudError, MemoryTreeCloud  # noqa: E402
from app.cloud_tasks import TaskOps, history_key, push_id, utc_text  # noqa: E402
from app.data_store import escalation_for             # noqa: E402

OUT.mkdir(parents=True, exist_ok=True)
START = 1793600000000


def dump(name, data):
    (OUT / name).write_text(json.dumps(data, indent=1, ensure_ascii=False, sort_keys=False) + "\n", encoding="utf-8")
    print("wrote", name)


# ---- time_cases ---------------------------------------------------------------------------------------------------------
time_inputs = [
    "2026-11-03T18:29:59Z", "2026-11-03T00:00:00Z", "2028-02-29T12:00:00Z", "  2026-11-03T18:29:59Z  ",
    "2026-13-45T10:00:00Z", "2027-02-29T10:00:00Z", "2026-11-03T25:00:00Z", "2026-11-03T10:61:00Z",
    "2026-11-03 23:59:59", "2026-11-03T23:59:59", "2026-11-04 00:00:00", "2026-01-01 00:00:00", "2026-11-03 05:29:59",
    "2026-11-03 23:59:59.789", "2026-11-03T23:59:59+05:30", "2026-11-03T23:59:59.000Z",
    "2026-1-5 1:2:3", "2026-11-3 9:5:0", "2028-02-29 00:00:00", "2027-02-29 00:00:00",
    "", "   ", "tomorrow", "12345", "None", "2026-11-03", "23:59:59", "2026/11/03 10:00:00", "2026-11-03T10:00Z",
    "0000-01-01 00:00:00", "9999-12-31 23:59:59",
]
dump("time_cases.json", [{"in": t, "out": utc_text(t)} for t in time_inputs])

# ---- escalation_cases ---------------------------------------------------------------------------------------------------
NOW = datetime(2026, 11, 2, 12, 0, 0, tzinfo=timezone.utc)


def iso(dt):
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def rec(left, urg=1, imp=2, **extra):
    r = {"title": "t", "imp": imp, "urg": urg, "created_at": iso(NOW - timedelta(days=30)), "expected_at": iso(NOW + left)}
    r.update(extra)
    return r


cases = []
for left in (timedelta(hours=24), timedelta(hours=24, seconds=1), timedelta(hours=3), timedelta(days=7),
             timedelta(days=7, seconds=1), timedelta(days=3), timedelta(hours=1), -timedelta(days=40), timedelta(seconds=0),
             timedelta(days=30)):
    for urg in (1, 2, 3):
        cases.append(rec(left, urg=urg))
soon = timedelta(hours=2)
cases += [rec(soon, done=True), rec(soon, done=True, done_at=1), rec(soon, deleted=True), rec(soon, done=False),
          rec(soon, expected_at=""), rec(soon, expected_at="tomorrow"), rec(soon, expected_at="2026-11-03 18:29:59"),
          rec(soon, expected_at="2026-11-03T18:29:59"), rec(soon, expected_at=12345), rec(soon, expected_at=None),
          rec(soon, urg="x"), rec(soon, urg="2"), rec(soon, urg=2.0), rec(soon, urg=1.9), rec(soon, urg=None), rec(soon, urg=True),
          rec(timedelta(days=3), urg="1"), "not a record", None, 5, []]
nodl = rec(soon)
del nodl["expected_at"]
cases.append(nodl)
dump("escalation_cases.json", {"now": iso(NOW), "cases": [
    {"rec": c, "out": (lambda r: None if r is None else {"urg": r[0], "key": r[1], "line": r[2]})(escalation_for(c, NOW))}
    for c in cases]})

# ---- key_cases ----------------------------------------------------------------------------------------------------------
rng = random.Random(20261103)
push = []
for ms in (START, START + 1, 0, 1, 63, 64, 4095, 1793600123456, 281474976710655):
    rands = [rng.random() for _ in range(12)]
    it = iter(rands)
    push.append({"now_ms": ms, "rands": rands, "out": push_id(ms, lambda: next(it))})
hist = []
for ms in (START, START + 7, 1, 1793600123456):
    rands = [rng.random() for _ in range(4)]
    it = iter(rands)
    hist.append({"at_ms": ms, "rands": rands, "out": history_key(ms, lambda: next(it))})
whens = ["2026-11-02T09:30:00Z", "2026-11-02T23:59:59Z", "2026-12-31T23:59:59Z", "2027-01-01T00:00:00Z", "2026-02-28T23:59:59Z",
         "2028-02-28T23:59:59Z"]
devs = ["d-1a2b3c4d", "d-00000000", "d-ffffffff"]
rk = []
for w in whens:
    dt = datetime.strptime(w, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    rk.append({"when": w, "device": devs[len(rk) % 3], "stamp": cs.utc_stamp(dt), "iso": cs.utc_iso(dt),
               "key": cs.record_key(dt, devs[len(rk) % 3])})
uniq = []
for last, now in [(None, "2026-11-02T09:30:00Z"), ("2026-11-02T09:30:00Z", "2026-11-02T09:30:00Z"),
                  ("2026-11-02T09:30:05Z", "2026-11-02T09:30:00Z"), ("2026-11-02T09:30:00Z", "2026-11-02T09:30:01Z"),
                  ("2026-11-02T09:30:00Z", "2026-11-02T09:30:02Z"), ("2026-11-02T23:59:59Z", "2026-11-02T23:59:59Z")]:
    p = lambda s: None if s is None else datetime.strptime(s, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
    uniq.append({"last": last, "now": now, "out": cs.utc_iso(cs.unique_utc(p(last), p(now)))})
sess = ["20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-0a0a0a0a", "20261101T235959Z-d-ffffffff", "2026-10-27_06:13:00",
        "2026-10-26_23:00:00", "20270101T000000Z-d-00000000", "weird key", "2026-10-27_06:13:00x"]
dump("key_cases.json", {"push": push, "history": hist, "record": rk, "unique": uniq,
                        "sessions": {"input": sess, "sorted": sorted(sess, key=cs.session_sort_key)}})

# ---- ops_golden: a scripted run of the Python TaskOps; Java replays the same steps and must end with the same tree -------------


class OpsClock:
    def __init__(self, start):
        self.t = start

    def __call__(self):
        self.t += 1000
        return self.t


RANDS = [0.0, 0.11, 0.37, 0.52, 0.73, 0.99, 0.25, 0.61, 0.88, 0.05, 0.43, 0.77, 0.19]


def make_rand():
    state = {"i": 0}

    def rnd():
        v = RANDS[state["i"] % len(RANDS)]
        state["i"] += 1
        return v
    return rnd


STEPS = [
    {"call": "add", "title": "Submit lab report", "imp": 2, "urg": 2, "expected_at": "2026-11-03 23:59:59"},
    {"call": "add", "title": "No deadline", "imp": 1, "urg": 1, "task_id": "101"},
    {"call": "add", "title": "  Padded title  ", "imp": 3, "urg": 1, "expected_at": "2026-12-01T10:00:00Z", "created_at": "2026-11-01 08:00:00"},
    {"call": "add", "title": "", "imp": 1, "urg": 1},
    {"call": "add", "title": "x" * 501, "imp": 1, "urg": 1},
    {"call": "add", "title": "Bad level", "imp": 4, "urg": 1},
    {"call": "add", "title": "Bad deadline", "imp": 1, "urg": 1, "expected_at": "tomorrow"},
    {"call": "add", "title": "Bad id", "imp": 1, "urg": 1, "task_id": "a/b"},
    {"call": "move", "id": "@0", "imp": 3, "urg": 3},
    {"call": "move", "id": "@0", "imp": 1, "urg": 1},
    {"call": "move", "id": "@1", "imp": 2, "urg": 1, "line": "Moved by hand."},
    {"call": "move", "id": "@1", "imp": 1, "urg": 3},
    {"call": "move", "id": "zzz", "imp": 2, "urg": 2},
    {"call": "move", "id": "a/b", "imp": 2, "urg": 2},
    {"call": "set_fields", "id": "@0", "title": "Submit final lab report", "line": "Renamed."},
    {"call": "set_fields", "id": "@0", "expected_at": "2026-12-01T10:00:00Z"},
    {"call": "set_fields", "id": "@0", "expected_at": None},
    {"call": "set_fields", "id": "@0"},
    {"call": "append_history", "id": "@0", "line": "Called the lab."},
    {"call": "append_history", "id": "@0", "line": "Same event.", "key": "h1793600999999-aaaa"},
    {"call": "append_history", "id": "@0", "line": "Same event again.", "key": "h1793600999999-aaaa"},
    {"call": "set_done", "id": "@0", "done": True},
    {"call": "set_done", "id": "@0", "done": False},
    {"call": "escalate", "id": "@2", "urg": 3, "key": "auto-24h", "line": "[AUTO] Urgency raised to 3: 24 hours or less left."},
    {"call": "escalate", "id": "@2", "urg": 3, "key": "auto-24h", "line": "[AUTO] Urgency raised to 3: 24 hours or less left."},
    {"call": "escalate", "id": "@2", "urg": 2, "key": "bad-key", "line": ""},
    {"call": "delete", "id": "@1"},
    {"call": "move", "id": "@1", "imp": 3, "urg": 3},
    {"call": "append_history", "id": "@1", "line": "note after delete"},
    {"call": "set_done", "id": "nope", "done": True},
    {"call": "offline", "value": True},
    {"call": "add", "title": "Made offline", "imp": 2, "urg": 3},
    {"call": "move", "id": "@2", "imp": 3, "urg": 3},
    {"call": "delete", "id": "@2"},
    {"call": "flush"},
    {"call": "offline", "value": False},
    {"call": "flush"},
    {"call": "add", "title": "After reconnect", "imp": 1, "urg": 2},
]


def run_steps(steps, cloud_factory):
    cloud = cloud_factory()
    ops = TaskOps(cloud, clock=OpsClock(START), rand=make_rand())
    results, ids = [], []
    for s in steps:
        c = s["call"]
        ref = lambda v: ids[int(v[1:])] if isinstance(v, str) and v.startswith("@") else v   # noqa: E731
        res = None
        if c == "offline":
            cloud.online = not s["value"]
        elif c == "flush":
            f = ops.flush()
            results.append({"call": c, "sent": f["sent"], "left": f["left"]})
            ids.append("")
            continue
        else:
            if c == "add":
                res = ops.add_task(s["title"], s["imp"], s["urg"], expected_at=s.get("expected_at"), created_at=s.get("created_at"),
                                   task_id=s.get("task_id"))
            elif c == "move":
                res = ops.move_task(ref(s["id"]), s["imp"], s["urg"], s.get("line", ""))
            elif c == "set_fields":
                kw = {}
                if "title" in s:
                    kw["title"] = s["title"]
                if "expected_at" in s:
                    kw["expected_at"] = s["expected_at"]
                res = ops.set_fields(ref(s["id"]), line=s.get("line", ""), **kw)
            elif c == "append_history":
                res = ops.append_history(ref(s["id"]), s["line"], key=s.get("key"))
            elif c == "set_done":
                res = ops.set_done(ref(s["id"]), s["done"])
            elif c == "delete":
                res = ops.delete_task(ref(s["id"]))
            elif c == "escalate":
                res = ops.escalate_task(ref(s["id"]), s["urg"], s["key"], line=s["line"])
        if res is not None:
            results.append({"call": c, "ok": res.ok, "state": res.state, "task_id": res.task_id})
            ids.append(res.task_id)
        else:
            results.append({"call": c})
            ids.append("")
    cloud.online = True
    return cloud, ops, results


cloud, ops, results = run_steps(STEPS, lambda: MemoryTreeCloud(clock=lambda: 1793700000000))
st = ops.status()
dump("ops_golden.json", {"start": START, "rands": RANDS, "steps": STEPS, "results": results, "tree": cloud.tree, "pending": ops.pending_count(),
                         "rejected": st["rejected"], "state": st["state"]})

# ---- rules_cases: every write the layer makes, plus deliberately bad variants, judged by the real rules simulator (Node) --------
RULES_JS = r"""
const path = require('path');
const dir = process.argv[1];
const { RulesSim, loadRules } = require(path.join(dir, 'rules_sim.js'));
const rules = loadRules(path.join(dir, '..', 'database.rules.json'));
let s = '';
process.stdin.on('data', d => s += d).on('end', () => {
  const cases = JSON.parse(s);
  const out = cases.map(c => {
    const r = {};
    for (const mode of ['loose', 'strict']) r[mode] = new RulesSim(rules, { mode }).tryWrite(c.tree, c.updates, { uid: 'xrjnpc7fcCNxCKzqwdwXze94ds02' });
    return { loose: r.loose.allowed, strict: r.strict.allowed, reason: r.strict.reason || r.loose.reason || '' };
  });
  console.log(JSON.stringify(out));
});
"""


class Recorder(MemoryTreeCloud):
    def __init__(self):
        super().__init__(clock=lambda: 1793700000000)
        self.rec = []

    def update(self, path, mapping):
        self.rec.append({"tree": json.loads(json.dumps(self.tree)) or None, "updates": {f"{path}/{k}": v for k, v in mapping.items()}})
        super().update(path, mapping)

    def transaction(self, path, fn):
        before = json.loads(json.dumps(self.tree)) or None
        seen = {}

        def spy(current):
            seen["new"] = json.loads(json.dumps(fn(current)))     # the value as the client sends it (server clock still a marker)
            return seen["new"]
        committed, value = super().transaction(path, spy)
        if committed:
            self.rec.append({"tree": before, "updates": {path: seen["new"]}})
        return committed, value


rcloud, rops, _ = run_steps([s for s in STEPS if s["call"] not in ("offline", "flush")], Recorder)
good = rcloud.rec
cases = [dict(c, label="made by TaskOps") for c in good]
SV = {".sv": "timestamp"}
T = "ksm/tasks"
base = {"ksm": {"tasks": {"abc": {"title": "T", "imp": 2, "urg": 2, "created_at": "2026-11-01T00:00:00Z", "updated_at": 5,
                                  "history": {"h1793600000001-aaaa": {"at_ms": 5, "line": "Created."}}},
                          "gone": {"title": "G", "imp": 1, "urg": 1, "created_at": "2026-11-01T00:00:00Z", "updated_at": 5, "deleted": True}}}}
new_ok = {"title": "N", "imp": 1, "urg": 1, "created_at": "2026-11-01T00:00:00Z", "updated_at": SV}


def bad(label, updates, tree=base):
    cases.append({"label": label, "tree": tree, "updates": updates})


bad("lower urgency", {f"{T}/abc/urg": 1, f"{T}/abc/updated_at": SV})
bad("higher urgency", {f"{T}/abc/urg": 3, f"{T}/abc/updated_at": SV})
bad("same urgency", {f"{T}/abc/urg": 2, f"{T}/abc/updated_at": SV})
bad("lower importance", {f"{T}/abc/imp": 1, f"{T}/abc/updated_at": SV})
bad("no server clock", {f"{T}/abc/title": "x"})
bad("plain number as updated_at", {f"{T}/abc/title": "x", f"{T}/abc/updated_at": 123})
bad("extra field", {f"{T}/abc/extra": 1, f"{T}/abc/updated_at": SV})
bad("empty title", {f"{T}/abc/title": "", f"{T}/abc/updated_at": SV})
bad("title 500", {f"{T}/abc/title": "x" * 500, f"{T}/abc/updated_at": SV})
bad("title 501", {f"{T}/abc/title": "x" * 501, f"{T}/abc/updated_at": SV})
bad("title not text", {f"{T}/abc/title": 5, f"{T}/abc/updated_at": SV})
bad("importance 4", {f"{T}/abc/imp": 4, f"{T}/abc/updated_at": SV})
bad("importance 2.5", {f"{T}/abc/imp": 2.5, f"{T}/abc/updated_at": SV})
bad("urgency text", {f"{T}/abc/urg": "3", f"{T}/abc/updated_at": SV})
bad("good history key", {f"{T}/abc/history/h1793600000002-zz09": {"at_ms": 6, "line": "x"}, f"{T}/abc/updated_at": SV})
bad("auto history key", {f"{T}/abc/history/auto-24h": {"at_ms": 6, "line": "x"}, f"{T}/abc/updated_at": SV})
bad("old history key", {f"{T}/abc/history/L001": {"at_ms": 6, "line": "x"}, f"{T}/abc/updated_at": SV})
bad("bad history key", {f"{T}/abc/history/x1": {"at_ms": 6, "line": "x"}, f"{T}/abc/updated_at": SV})
bad("history key with capital", {f"{T}/abc/history/h1793600000002-ZZ09": {"at_ms": 6, "line": "x"}, f"{T}/abc/updated_at": SV})
bad("history line empty", {f"{T}/abc/history/auto-1w": {"at_ms": 6, "line": ""}, f"{T}/abc/updated_at": SV})
bad("history line 1001", {f"{T}/abc/history/auto-1w": {"at_ms": 6, "line": "y" * 1001}, f"{T}/abc/updated_at": SV})
bad("history line 1000", {f"{T}/abc/history/auto-1w": {"at_ms": 6, "line": "y" * 1000}, f"{T}/abc/updated_at": SV})
bad("history extra child", {f"{T}/abc/history/auto-1w": {"at_ms": 6, "line": "x", "who": "me"}, f"{T}/abc/updated_at": SV})
bad("history at_ms zero", {f"{T}/abc/history/auto-1w": {"at_ms": 0, "line": "x"}, f"{T}/abc/updated_at": SV})
bad("history missing line", {f"{T}/abc/history/auto-1w": {"at_ms": 6}, f"{T}/abc/updated_at": SV})
bad("done true with done_at", {f"{T}/abc/done": True, f"{T}/abc/done_at": 99, f"{T}/abc/updated_at": SV})
bad("done true without done_at", {f"{T}/abc/done": True, f"{T}/abc/updated_at": SV})
bad("done false", {f"{T}/abc/done": False, f"{T}/abc/updated_at": SV})
bad("done text", {f"{T}/abc/done": "yes", f"{T}/abc/updated_at": SV})
bad("done_at zero", {f"{T}/abc/done": True, f"{T}/abc/done_at": 0, f"{T}/abc/updated_at": SV})
bad("delete marker", {f"{T}/abc/deleted": True, f"{T}/abc/updated_at": SV})
bad("delete marker false", {f"{T}/abc/deleted": False, f"{T}/abc/updated_at": SV})
bad("change a deleted task", {f"{T}/gone/title": "back", f"{T}/gone/updated_at": SV})
bad("undelete", {f"{T}/gone/deleted": None, f"{T}/gone/updated_at": SV})
bad("history on deleted task", {f"{T}/gone/history/auto-24h": {"at_ms": 6, "line": "x"}, f"{T}/gone/updated_at": SV})
bad("remove whole task", {f"{T}/abc": None})
bad("remove title", {f"{T}/abc/title": None, f"{T}/abc/updated_at": SV})
bad("clear deadline", {f"{T}/abc/expected_at": None, f"{T}/abc/updated_at": SV})
bad("deadline ok", {f"{T}/abc/expected_at": "2026-12-01T10:00:00Z", f"{T}/abc/updated_at": SV})
bad("deadline old format", {f"{T}/abc/expected_at": "2026-12-01 10:00:00", f"{T}/abc/updated_at": SV})
bad("created_at bad", {f"{T}/abc/created_at": "yesterday", f"{T}/abc/updated_at": SV})
bad("new task ok", {f"{T}/new1": dict(new_ok, history={"h1793600000003-abcd": {"at_ms": 7, "line": "Created."}})})
bad("new task with old id", {f"{T}/101": new_ok})
bad("new task id 40", {f"{T}/" + "a" * 40: new_ok})
bad("new task id 41", {f"{T}/" + "a" * 41: new_ok})
bad("new task id with dot", {f"{T}/a.b": new_ok})
bad("new task missing created_at", {f"{T}/new2": {"title": "N", "imp": 1, "urg": 1, "updated_at": SV}})
bad("new task missing urg", {f"{T}/new3": {"title": "N", "imp": 1, "created_at": "2026-11-01T00:00:00Z", "updated_at": SV}})
bad("new task no clock", {f"{T}/new4": {"title": "N", "imp": 1, "urg": 1, "created_at": "2026-11-01T00:00:00Z", "updated_at": 5}})
bad("new task extra field", {f"{T}/new5": dict(new_ok, note="x")})
bad("new task done true no done_at", {f"{T}/new6": dict(new_ok, done=True)})
bad("overwrite existing with lower values", {f"{T}/abc": dict(new_ok, imp=1, urg=1)})
bad("overwrite existing with higher values", {f"{T}/abc": dict(new_ok, imp=3, urg=3)})
bad("two tasks at once", {f"{T}/abc/updated_at": SV, f"{T}/abc/urg": 3, f"{T}/new7": new_ok})
bad("two tasks, one bad", {f"{T}/abc/updated_at": SV, f"{T}/abc/urg": 1, f"{T}/new8": new_ok})
bad("first task on an empty database", {f"{T}/first": new_ok}, tree=None)

p = subprocess.run(["node", "-e", RULES_JS, str(CODE / "firebase" / "rules_tests")], input=json.dumps(cases), capture_output=True, text=True, timeout=300)
if p.returncode != 0:
    sys.exit("Node rules simulator failed: " + p.stderr)
judged = json.loads(p.stdout)
final = []
for c, j in zip(cases, judged):
    allowed = j["loose"] and j["strict"]
    final.append({"label": c["label"], "tree": c["tree"], "updates": c["updates"], "allowed": allowed, "reason": j["reason"]})
dump("rules_cases.json", final)
print("rules cases:", len(final), "allowed:", sum(1 for f in final if f["allowed"]))
