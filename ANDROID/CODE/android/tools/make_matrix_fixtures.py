"""Makes matrix_cases.json for the Android phase A4 tests, from the REAL desktop code:
  * the visible tasks and their displayed urgency/history come from Python's TaskStore.all_tasks(),
  * the chip texts (remaining time, overdue, auto look, URGENT NOW or TO-DO) come from the chip code of app.js (renderMatrix),
    copied word for word into a small Node script and run on those tasks.
The computer's zone is fixed to India (Asia/Kolkata) so the local texts are the same on every machine.

Run:  python make_matrix_fixtures.py <path to KSM_PROJECT/CODE> <output folder, normally ../app/src/test/resources>
"""
import json
import os
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

CODE = Path(sys.argv[1]).resolve()
OUT = Path(sys.argv[2]).resolve()
os.environ["TZ"] = "Asia/Kolkata"
time.tzset()
os.environ["KSM_CONFIG_DIR"] = tempfile.mkdtemp(prefix="ksm-fixture-config-")
os.environ["KSM_DISABLE_KEYRING"] = "1"
sys.path.insert(0, str(CODE))

from app.cloud_sync import MemoryTreeCloud   # noqa: E402
from app.data_store import TaskStore         # noqa: E402

BASE = datetime(2026, 11, 3, 10, 0, 0, tzinfo=timezone.utc)
NOW_MS = 1793700000000


def iso(dt):
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def rec(title, imp, urg, due=None, created=None, **extra):
    r = {"title": title, "imp": imp, "urg": urg, "created_at": iso(created or BASE - timedelta(days=10)), "updated_at": NOW_MS}
    if due is not None:
        r["expected_at"] = iso(BASE + due)
    r.update(extra)
    return r


def h(at, line):
    return {"at_ms": at, "line": line}


records = {
    "a": rec("Due in 30 minutes", 2, 1, timedelta(minutes=30), history={"h1793600000000-aaaa": h(1793600000000, "Created.")}),
    "b": rec("Due in 5 days", 2, 1, timedelta(days=5), created=BASE - timedelta(days=9)),
    "c": rec("Due in a month", 1, 1, timedelta(days=30)),
    "d": rec("No deadline", 3, 3),
    "e": rec("Overdue two days", 3, 2, -timedelta(days=2)),
    "f": rec("Finished", 2, 3, timedelta(hours=2), done=True, done_at=NOW_MS),
    "g": rec("Deleted", 2, 3, timedelta(hours=2), deleted=True),
    "h": rec("Auto escalated yesterday", 1, 3, timedelta(hours=20), history={
        "h1793600000000-aaaa": h(1793600000000, "Created."),
        "auto-24h": h(1793690000000, "[AUTO] Urgency raised to 3: 24 hours or less left.")}),
    "i": {"title": "Broken level", "imp": "x", "urg": 2, "created_at": iso(BASE), "updated_at": NOW_MS},
    "j1": rec("Same time A", 2, 2, None, created=BASE - timedelta(days=1)),
    "j2": rec("Same time B", 2, 2, None, created=BASE - timedelta(days=1)),
    "k": rec("History out of order", 3, 3, timedelta(days=2), history={
        "h1793600005000-bbbb": h(1793600005000, "second"), "h1793600001000-aaaa": h(1793600001000, "first"),
        "L001": h(1793600001000, "same time, key order"), "auto-1w": h(1793600003000, "[AUTO] Urgency raised to 2: 7 days or less left.")}),
    "l": rec("Exactly 24 hours", 1, 1, timedelta(hours=24)),
    "m": rec("Urgent by importance", 3, 2, timedelta(days=20)),
    "n": rec("Emoji \U0001F600 and \u0939\u093f\u0928\u094d\u0926\u0940", 2, 3, timedelta(days=3, hours=4, minutes=5, seconds=6)),
}

NODE_JS = r"""
// The chip code of app.js (renderMatrix), word for word, run on tasks from Python's all_tasks().
function parseServerTime(s) {
  var m = /^(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})$/.exec(s);
  if (!m) return null;
  return new Date(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]);
}
function chip(task, nowStr) {
  var now = parseServerTime(nowStr) || new Date();
  var expDt = parseServerTime(task.expected_at);
  var overdue = false, remText = "";
  if (expDt) {
    var totalSec = Math.floor((expDt - now) / 1000);
    if (totalSec > 0) {
      var d = Math.floor(totalSec / 86400);
      var h = Math.floor((totalSec % 86400) / 3600);
      var m = Math.floor((totalSec % 3600) / 60);
      remText = d > 0 ? (d + "d " + h + "h " + m + "m") : (h + "h " + m + "m");
    } else {
      overdue = true;
      remText = "OVERDUE";
    }
  }
  var isAuto = task.history && task.history.length && /\[AUTO\]/.test(task.history[task.history.length - 1]);
  var isUrgentNow = (task.urg === 3 && task.imp >= 2) || (task.urg === 2 && task.imp === 3);
  return { remaining: remText, overdue: overdue, auto: !!(isAuto && !overdue), urgent_now: isUrgentNow };
}
var input = JSON.parse(require('fs').readFileSync(0, 'utf8'));
console.log(JSON.stringify(input.map(function (c) { return c.tasks.map(function (t) { return chip(t, c.now); }); })));
"""

scenarios = []
for label, delta in [("base", timedelta(0)), ("plus 1 hour", timedelta(hours=1)), ("plus 26 hours", timedelta(hours=26)),
                     ("plus 8 days", timedelta(days=8)), ("plus 40 days", timedelta(days=40)), ("plus 5 seconds", timedelta(seconds=5))]:
    now = BASE + delta
    cloud = MemoryTreeCloud()
    cloud.set("ksm/meta/schema", 2)
    cloud.set("ksm/tasks", records)
    store = TaskStore(cloud=cloud, queue_path=Path(tempfile.mkdtemp()) / "q.json", cache_path=Path(tempfile.mkdtemp()) / "c.json",
                      background=False, retry_s=None, watch_s=None)
    store.start()
    store._utc_now = lambda now=now: now
    tasks = store.all_tasks()
    now_local = now.astimezone().strftime("%Y-%m-%d %H:%M:%S")      # what get_snapshot() sends as "now"
    scenarios.append({"label": label, "now_utc": iso(now), "now_local": now_local, "tasks": tasks})

p = subprocess.run(["node", "-e", NODE_JS], input=json.dumps([{"now": s["now_local"], "tasks": s["tasks"]} for s in scenarios]),
                   capture_output=True, text=True, timeout=60, env=dict(os.environ, TZ="Asia/Kolkata"))
if p.returncode != 0:
    sys.exit("Node failed: " + p.stderr)
chips = json.loads(p.stdout)
for s, cs in zip(scenarios, chips):
    for t, c in zip(s["tasks"], cs):
        t.update(c)
OUT.mkdir(parents=True, exist_ok=True)
(OUT / "matrix_cases.json").write_text(json.dumps({"zone": "Asia/Kolkata", "records": records, "scenarios": scenarios}, indent=1,
                                                 ensure_ascii=False) + "\n", encoding="utf-8")
print("wrote matrix_cases.json:", len(scenarios), "scenarios,", sum(len(s["tasks"]) for s in scenarios), "visible tasks in total")
