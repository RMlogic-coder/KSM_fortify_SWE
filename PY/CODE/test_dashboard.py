#!/usr/bin/env python3
"""
Local KSM_ECOSYSTEM test dashboard.

Place this file in KSM_ECOSYSTEM/PY/CODE and run:
    python3 test_dashboard.py

The dashboard only runs a fixed allowlist of test commands. It binds to
127.0.0.1 and does not accept arbitrary shell commands from the browser.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import json
import os
import subprocess
import sys
import threading
import time
import urllib.parse

ROOT = Path(__file__).resolve().parent
FIREBASE_TESTS = ROOT / "firebase" / "rules_tests"
HOST = "127.0.0.1"
PORT = 8765

TESTS = {
    "feature5": {
        "name": "Feature 5 — Targeted Python tests",
        "description": "Sync, busy guard, cloud tasks, settings and chat tests",
        "command": [
            sys.executable, "-m", "pytest", "-v",
            "tests/test_bridge_and_busy_guard.py",
            "tests/test_cloud_sync.py",
            "tests/test_cloud_tasks.py",
            "tests/test_config_sync.py",
            "tests/test_chat_sync.py",
        ],
        "cwd": ROOT,
    },
    "python_all": {
        "name": "Complete Python test suite",
        "description": "Runs the full pytest suite",
        "command": [sys.executable, "-m", "pytest", "-v"],
        "cwd": ROOT,
    },
    "firebase_sim": {
        "name": "Firebase rules simulator",
        "description": "Runs the 134 local security-rule scenarios",
        "command": ["node", "run_sim.js"],
        "cwd": FIREBASE_TESTS,
    },
    "firebase_emulator": {
        "name": "Firebase Database Emulator tests",
        "description": "Runs npm test; requires JDK 21+",
        "command": ["npm", "test"],
        "cwd": FIREBASE_TESTS,
    },
}

STATE = {
    "running": False,
    "test_id": None,
    "test_name": None,
    "started_at": None,
    "finished_at": None,
    "returncode": None,
    "log": "",
}
LOCK = threading.Lock()
MAX_LOG_CHARS = 250_000


def append_log(chunk):
    with LOCK:
        STATE["log"] = (STATE["log"] + chunk)[-MAX_LOG_CHARS:]


def run_test(test_id):
    test = TESTS[test_id]
    cwd = test["cwd"]
    append_log(f"$ {' '.join(test['command'])}\n")
    append_log(f"Working directory: {cwd}\n\n")

    if not cwd.is_dir():
        append_log(f"ERROR: Expected directory not found: {cwd}\n")
        rc = 2
    else:
        try:
            proc = subprocess.Popen(
                test["command"],
                cwd=str(cwd),
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
                env=os.environ.copy(),
            )
            assert proc.stdout is not None
            for line in proc.stdout:
                append_log(line)
            rc = proc.wait()
        except FileNotFoundError as exc:
            append_log(f"ERROR: Could not start command: {exc}\n")
            append_log("Check that Python/Node.js/npm are installed and available in PATH.\n")
            rc = 127
        except Exception as exc:
            append_log(f"ERROR: {type(exc).__name__}: {exc}\n")
            rc = 1

    with LOCK:
        STATE["running"] = False
        STATE["returncode"] = rc
        STATE["finished_at"] = time.time()
    append_log(f"\n--- Finished with exit code {rc} ---\n")


PAGE = r"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>KSM Ecosystem — Test Dashboard</title>
<style>
:root{color-scheme:light;--ink:#172033;--muted:#65728a;--line:#dce3ed;--teal:#087f78;--bg:#f4f7fb;--card:#fff}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif}
main{max-width:1040px;margin:36px auto;padding:0 20px}
header{margin-bottom:24px}
.kicker{color:var(--teal);font-weight:800;letter-spacing:.12em;text-transform:uppercase;font-size:12px}
h1{font-size:clamp(27px,4vw,38px);line-height:1.15;margin:8px 0}
.sub{color:var(--muted);max-width:720px}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:14px}
.card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:18px;box-shadow:0 4px 18px #1720330a;display:flex;flex-direction:column;min-height:190px}
.card h2{font-size:17px;margin:0 0 7px}
.card p{color:var(--muted);font-size:13px;margin:0 0 18px;flex:1}
button{border:0;border-radius:9px;padding:11px 14px;background:var(--teal);color:white;font-weight:700;cursor:pointer}
button:hover{filter:brightness(.94)}
button:disabled{opacity:.45;cursor:not-allowed}
.secondary{background:#e8eef5;color:#25334a}
.panel{margin-top:18px;background:#101827;border-radius:14px;overflow:hidden;color:#e5edf8}
.panelhead{padding:14px 17px;border-bottom:1px solid #344054;display:flex;justify-content:space-between;align-items:center;gap:12px}
.panelhead strong{font-size:15px}
.status{font-size:12px;color:#aab8ca}
#output{padding:17px;margin:0;min-height:260px;max-height:480px;overflow:auto;white-space:pre-wrap;overflow-wrap:anywhere;font:12px/1.6 ui-monospace,SFMono-Regular,Menlo,monospace;color:#d7e2f0}
.actions{display:flex;gap:8px;flex-wrap:wrap}
.note{margin-top:16px;color:var(--muted);font-size:13px}
.pill{display:inline-block;border-radius:99px;padding:3px 9px;background:#e7f5f2;color:#087f78;font-size:11px;font-weight:800}
@media(max-width:560px){main{margin:22px auto}.panelhead{align-items:flex-start;flex-direction:column}}
</style>
</head>
<body>
<main>
<header>
 <div class="kicker">KSM Ecosystem · Member 5</div>
 <h1>Offline / Online Sync — Test Dashboard</h1>
 <p class="sub">Run your Feature 5 tests and Firebase rule checks from one local interface. Select a test below, then watch its terminal output here.</p>
 <span class="pill">LOCAL ONLY · 127.0.0.1</span>
</header>

<section class="grid">
 <article class="card">
  <h2>Feature 5 — Targeted tests</h2>
  <p>Tests sync, busy guard, cloud tasks, settings and chat. Best choice for your presentation demo.</p>
  <button data-test="feature5">Run Feature 5 tests</button>
 </article>
 <article class="card">
  <h2>Complete Python suite</h2>
  <p>Runs all Python tests in the project. Previously reported: 990 passed, 1 skipped.</p>
  <button data-test="python_all">Run all Python tests</button>
 </article>
 <article class="card">
  <h2>Firebase rules simulator</h2>
  <p>Runs the local security-rule scenarios in loose and strict modes. Previously reported: 134 passed.</p>
  <button data-test="firebase_sim">Run Firebase simulator</button>
 </article>
 <article class="card">
  <h2>Firebase Emulator tests</h2>
  <p>Runs the real Database Emulator tests. Requires Java / JDK 21 or newer.</p>
  <button data-test="firebase_emulator">Run Emulator tests</button>
 </article>
</section>

<section class="panel">
 <div class="panelhead">
  <div><strong id="current">No test selected</strong><div class="status" id="status">Ready</div></div>
  <div class="actions">
   <button class="secondary" id="clear">Clear output</button>
   <button class="secondary" id="copy">Copy output</button>
  </div>
 </div>
 <pre id="output">Welcome! Choose a test above to start.
Tip: Keep this page open while a test is running.</pre>
</section>
<p class="note">This dashboard runs a fixed set of commands from your local project folder. It does not provide a textbox for arbitrary commands. Close the terminal running the dashboard to stop the server.</p>
</main>
<script>
const output=document.getElementById('output');
const statusEl=document.getElementById('status');
const current=document.getElementById('current');
const buttons=[...document.querySelectorAll('[data-test]')];
let poller=null, lastLog='';
async function refresh(){
  try{
    const r=await fetch('/api/status'); const s=await r.json();
    if(s.test_name) current.textContent=s.test_name;
    statusEl.textContent=s.running?'RUNNING…':(s.returncode===null?'Ready':(s.returncode===0?'PASSED · exit code 0':'FAILED · exit code '+s.returncode));
    if(s.log!==lastLog){output.textContent=s.log||'No output yet.';output.scrollTop=output.scrollHeight;lastLog=s.log;}
    buttons.forEach(b=>b.disabled=s.running);
    if(!s.running && poller){clearInterval(poller);poller=null;}
  }catch(e){statusEl.textContent='Dashboard connection lost';}
}
buttons.forEach(b=>b.addEventListener('click',async()=>{
  if(poller) clearInterval(poller);
  const id=b.dataset.test;
  try{
    const r=await fetch('/api/run/'+encodeURIComponent(id),{method:'POST'});
    const data=await r.json();
    if(!r.ok) throw new Error(data.error||'Could not start test');
    lastLog=''; output.textContent='Starting test…'; current.textContent=data.name;
    statusEl.textContent='RUNNING…'; buttons.forEach(x=>x.disabled=true);
    poller=setInterval(refresh,700); refresh();
  }catch(e){statusEl.textContent=e.message;}
}));
document.getElementById('clear').addEventListener('click',async()=>{
  await fetch('/api/clear',{method:'POST'});lastLog='';output.textContent='Output cleared.';refresh();
});
document.getElementById('copy').addEventListener('click',async()=>{
  try{await navigator.clipboard.writeText(output.textContent);statusEl.textContent='Output copied';}
  catch(e){statusEl.textContent='Clipboard unavailable in this browser';}
});
refresh();
</script>
</body>
</html>
"""


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        # Keep routine browser polling out of the terminal.
        pass

    def send_json(self, status, payload):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path == "/":
            body = PAGE.encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif path == "/api/status":
            with LOCK:
                snapshot = dict(STATE)
            self.send_json(200, snapshot)
        else:
            self.send_json(404, {"error": "Not found"})

    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        if path.startswith("/api/run/"):
            test_id = path.rsplit("/", 1)[-1]
            if test_id not in TESTS:
                self.send_json(404, {"error": "Unknown test"})
                return
            with LOCK:
                if STATE["running"]:
                    self.send_json(409, {"error": "A test is already running"})
                    return
                STATE.update({
                    "running": True,
                    "test_id": test_id,
                    "test_name": TESTS[test_id]["name"],
                    "started_at": time.time(),
                    "finished_at": None,
                    "returncode": None,
                    "log": "",
                })
            thread = threading.Thread(target=run_test, args=(test_id,), daemon=True)
            thread.start()
            self.send_json(202, {"started": True, "name": TESTS[test_id]["name"]})
        elif path == "/api/clear":
            with LOCK:
                if STATE["running"]:
                    self.send_json(409, {"error": "Cannot clear while a test is running"})
                    return
                STATE["log"] = ""
                STATE["returncode"] = None
                STATE["test_name"] = None
                STATE["test_id"] = None
            self.send_json(200, {"cleared": True})
        else:
            self.send_json(404, {"error": "Not found"})


if __name__ == "__main__":
    print("KSM test dashboard starting…")
    print(f"Project root: {ROOT}")
    print(f"Open http://{HOST}:{PORT} in your browser")
    print("Press Ctrl+C in this terminal to stop.")
    try:
        ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
    except OSError as exc:
        print(f"Could not start dashboard on port {PORT}: {exc}")
        print("If port 8765 is busy, stop the other process and try again.")
