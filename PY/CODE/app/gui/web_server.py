"""web_server.py — Cloud-ready HTTP bridge for KSM_Fortify.

Serves app/gui/webui/ and exposes WebAPI methods at POST /api/<method>.
- Binds to 0.0.0.0:$PORT when PORT is set (cloud hosts), or 127.0.0.1:8789 locally.
- Enforces password authentication via KSM_ACCESS_PASSWORD when set.
- Supports FIREBASE_SERVICE_ACCOUNT_JSON env var for secret-safe cloud deploys.
- Does not require pywebview or a desktop display.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import mimetypes
import os
import secrets
import tempfile
import threading
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote

from app import cloud_sync, config
from app.ai_assistant import AIAssistant
from app.chat_sync import start_chat_sync
from app.config_sync import start_config_sync
from app.data_store import TaskStore
from app.firebase_bridge import FirebaseBridge, run_bridge_safely
from app.gui.web_api import WebAPI
from app.logger import get_logger, setup_logging
from app.record_sync import start_record_sync
from app.screen_analyzer import ScreenAnalyzer
from app.strategy_officer import StrategyOfficer

log = get_logger(__name__)

WEBUI_DIR = Path(__file__).resolve().parent / "webui"
DEFAULT_PORT = 8789
_COOKIE_NAME = "ksm_session"

_LOGIN_HTML = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<title>KSM_Fortify — Sign In</title>
<style>
  * { box-sizing: border-box; }
  body {
    margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
    background: #080D0B; color: #E7F0EA;
    font-family: 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
  }
  .card {
    width: 360px; max-width: 92vw; background: #111C16;
    border: 1px solid rgba(100, 160, 120, 0.22); border-radius: 14px; padding: 28px;
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.45);
  }
  .brand { display: flex; align-items: center; gap: 10px; margin-bottom: 18px; }
  .mark {
    width: 34px; height: 34px; border-radius: 8px; display: flex; align-items: center; justify-content: center;
    background: rgba(40, 185, 135, 0.14); border: 1px solid rgba(40, 185, 135, 0.35);
    color: #34D399; font-weight: 700; font-family: monospace;
  }
  h1 { margin: 0; font-size: 16px; }
  .sub { margin: 2px 0 0; font-size: 11px; color: #91A69A; }
  label { display: block; font-size: 12px; color: #91A69A; margin-bottom: 6px; }
  input {
    width: 100%; padding: 10px 12px; border-radius: 6px;
    background: #080D0B; border: 1px solid rgba(100, 160, 120, 0.22);
    color: #E7F0EA; font-size: 13px; margin-bottom: 12px;
  }
  input:focus { outline: none; border-color: #28B987; }
  button {
    width: 100%; padding: 10px 14px; border: 0; border-radius: 6px;
    background: #28B987; color: #05120D; font-weight: 700; font-size: 13px; cursor: pointer;
  }
  button:hover { filter: brightness(1.08); }
  .err { color: #FF7B78; font-size: 12px; margin-top: 10px; min-height: 16px; }
</style>
</head>
<body>
  <form class="card" id="login-form">
    <div class="brand">
      <div class="mark">KF</div>
      <div>
        <h1>KSM_Fortify</h1>
        <div class="sub">Personal Operating System</div>
      </div>
    </div>
    <label for="pw">Access Password</label>
    <input type="password" id="pw" autocomplete="current-password" required autofocus />
    <button type="submit">Unlock Command Centre</button>
    <div class="err" id="err"></div>
  </form>
  <script>
    document.getElementById("login-form").addEventListener("submit", async function (e) {
      e.preventDefault();
      var err = document.getElementById("err");
      err.textContent = "";
      try {
        var r = await fetch("/api/login", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ password: document.getElementById("pw").value })
        });
        var d = await r.json();
        if (r.ok && d.ok) { window.location.href = "/index.html"; return; }
        err.textContent = (d && d.error) || "Invalid password.";
      } catch (ex) {
        err.textContent = "Connection failed.";
      }
    });
  </script>
</body>
</html>
"""


def _prepare_firebase_env() -> None:
    """If FIREBASE_SERVICE_ACCOUNT_JSON is provided, materialize it to a 0600 file
    and point FIREBASE_SERVICE_ACCOUNT_PATH at it before config/Firebase initializes."""
    raw_json = (os.environ.get("FIREBASE_SERVICE_ACCOUNT_JSON") or "").strip()
    if not raw_json:
        return
    existing_path = (os.environ.get("FIREBASE_SERVICE_ACCOUNT_PATH") or "").strip()
    if existing_path and Path(existing_path).is_file():
        return
    try:
        json.loads(raw_json)
    except json.JSONDecodeError:
        log.error("FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON")
        return
    sa_file = Path(tempfile.gettempdir()) / "ksm_fortify_service_account.json"
    sa_file.write_text(raw_json, encoding="utf-8")
    try:
        os.chmod(sa_file, 0o600)
    except OSError:
        pass
    os.environ["FIREBASE_SERVICE_ACCOUNT_PATH"] = str(sa_file)
    config.reload()


def _sign_token(secret_key: bytes, payload: str = "ksm-auth") -> str:
    sig = hmac.new(secret_key, payload.encode("utf-8"), hashlib.sha256).hexdigest()
    return f"{payload}.{sig}"


def _verify_token(secret_key: bytes, token: str) -> bool:
    if not token or "." not in token:
        return False
    payload, sig = token.rsplit(".", 1)
    expected = hmac.new(secret_key, payload.encode("utf-8"), hashlib.sha256).hexdigest()
    return hmac.compare_digest(sig, expected)


def _start_headless_online_copy():
    try:
        engine = cloud_sync.engine_from_config()
    except Exception:  # noqa: BLE001
        log.exception("Could not prepare the online copy")
        return None, None
    return start_chat_sync(engine), start_record_sync(engine)


def _start_headless_bridge(api: WebAPI, bridges: list) -> None:
    if not config.ENABLE_FIREBASE:
        api.bridge_log("Firebase sync is disabled. Turn it on in SETTINGS to sync.")
        return

    def on_mobile_message(text: str):
        api.bridge_log(f"[MOBILE] {text}")
        api.receive_external_message(text)
        return None

    bridge = FirebaseBridge(on_message=on_mobile_message, report=api.bridge_log)
    bridges.append(bridge)
    api.set_reply_sink(bridge.push_reply)
    api.bridge_log("Starting Firebase listener...")
    threading.Thread(target=run_bridge_safely, args=(bridge, api.bridge_log), daemon=True).start()


def make_handler(api: WebAPI, access_password: str = "", signing_key: bytes | None = None):
    key = signing_key or secrets.token_bytes(32)
    auth_enabled = bool(access_password)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            pass

        def _send_bytes(self, status: int, content_type: str, data: bytes, extra_headers: dict | None = None) -> None:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            for hk, hv in (extra_headers or {}).items():
                self.send_header(hk, hv)
            self.end_headers()
            self.wfile.write(data)

        def _is_authenticated(self) -> bool:
            if not auth_enabled:
                return True
            auth_hdr = self.headers.get("Authorization") or ""
            if auth_hdr.startswith("Bearer "):
                candidate = auth_hdr[7:].strip()
                if hmac.compare_digest(candidate, access_password):
                    return True
            cookie_hdr = self.headers.get("Cookie") or ""
            if cookie_hdr:
                c = SimpleCookie()
                try:
                    c.load(cookie_hdr)
                    if _COOKIE_NAME in c and _verify_token(key, c[_COOKIE_NAME].value):
                        return True
                except Exception:  # noqa: BLE001
                    return False
            return False

        def do_GET(self):
            raw_path = unquote(self.path.split("?", 1)[0])
            if raw_path == "/healthz":
                self._send_bytes(200, "application/json", b'{"ok":true}')
                return
            if raw_path == "/login":
                self._send_bytes(200, "text/html; charset=utf-8", _LOGIN_HTML.encode("utf-8"))
                return
            if not self._is_authenticated():
                self.send_response(302)
                self.send_header("Location", "/login")
                self.end_headers()
                return
            if raw_path in ("/", ""):
                raw_path = "/index.html"
            rel = raw_path.lstrip("/")
            target = (WEBUI_DIR / rel).resolve()
            if not str(target).startswith(str(WEBUI_DIR.resolve())) or not target.is_file():
                self._send_bytes(404, "text/plain; charset=utf-8", b"Not found")
                return
            ctype, _ = mimetypes.guess_type(str(target))
            self._send_bytes(200, ctype or "application/octet-stream", target.read_bytes())

        def do_POST(self):
            raw_path = unquote(self.path.split("?", 1)[0])
            length = int(self.headers.get("Content-Length") or 0)
            body = self.rfile.read(length) if length > 0 else b"{}"
            try:
                payload = json.loads(body.decode("utf-8")) if body else {}
            except json.JSONDecodeError:
                self._send_bytes(400, "application/json", b'{"ok":false,"error":"Invalid JSON"}')
                return

            if raw_path == "/api/login":
                pw = str((payload or {}).get("password") or "")
                if not auth_enabled or hmac.compare_digest(pw, access_password):
                    token = _sign_token(key)
                    cookie = f"{_COOKIE_NAME}={token}; Path=/; HttpOnly; SameSite=Lax"
                    self._send_bytes(200, "application/json", b'{"ok":true}', {"Set-Cookie": cookie})
                else:
                    self._send_bytes(401, "application/json", b'{"ok":false,"error":"Incorrect password."}')
                return

            if raw_path == "/api/logout":
                cookie = f"{_COOKIE_NAME}=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0"
                self._send_bytes(200, "application/json", b'{"ok":true}', {"Set-Cookie": cookie})
                return

            if not self._is_authenticated():
                self._send_bytes(401, "application/json", b'{"ok":false,"error":"Authentication required"}')
                return

            if not raw_path.startswith("/api/"):
                self._send_bytes(404, "application/json", b'{"ok":false,"error":"Not found"}')
                return
            method_name = raw_path[len("/api/"):].strip("/")
            if not method_name or method_name.startswith("_"):
                self._send_bytes(403, "application/json", b'{"ok":false,"error":"Forbidden"}')
                return
            fn = getattr(api, method_name, None)
            if not callable(fn):
                self._send_bytes(404, "application/json", b'{"ok":false,"error":"Unknown API method"}')
                return

            try:
                args = payload.get("args", []) if isinstance(payload, dict) else []
                if not isinstance(args, list):
                    args = []
                result = fn(*args)
                out = json.dumps({"ok": True, "result": result}).encode("utf-8")
                self._send_bytes(200, "application/json; charset=utf-8", out)
            except Exception as exc:  # noqa: BLE001
                log.exception("HTTP WebAPI call %s failed", method_name)
                out = json.dumps({"ok": False, "error": str(exc)}).encode("utf-8")
                self._send_bytes(500, "application/json; charset=utf-8", out)

    return Handler


def run_web_server(host: str | None = None, port: int | None = None) -> None:
    setup_logging()
    _prepare_firebase_env()

    resolved_port = port if port is not None else int(os.environ.get("PORT", str(DEFAULT_PORT)))
    resolved_host = host if host is not None else os.environ.get(
        "KSM_HOST", "0.0.0.0" if "PORT" in os.environ else "127.0.0.1"
    )
    access_password = (os.environ.get("KSM_ACCESS_PASSWORD") or "").strip()
    if resolved_host == "0.0.0.0" and not access_password:
        log.warning("Binding to 0.0.0.0 without KSM_ACCESS_PASSWORD set; set KSM_ACCESS_PASSWORD before public exposure.")

    log.info("Starting %s (Web Server mode on http://%s:%d)", config.ASSISTANT_NAME, resolved_host, resolved_port)
    store = TaskStore()
    store.start()
    online = _start_headless_online_copy()
    live_config = start_config_sync()
    assistant = AIAssistant()
    officer = StrategyOfficer()
    screen = ScreenAnalyzer()
    api = WebAPI(store, assistant, officer, screen, chat_sync=online[0], record_sync=online[1])

    bridges: list = []
    threading.Thread(target=_start_headless_bridge, args=(api, bridges), daemon=True).start()

    server = ThreadingHTTPServer((resolved_host, resolved_port), make_handler(api, access_password=access_password))
    print(f"KSM_Fortify running at http://{resolved_host}:{resolved_port}/index.html", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        try:
            api.shutdown_work()
        except Exception:  # noqa: BLE001
            log.exception("Could not stop work session")
        try:
            store.stop()
        except Exception:  # noqa: BLE001
            log.exception("Could not stop TaskStore")
        for b in list(bridges):
            b.stop()
        if live_config is not None:
            live_config.stop()


if __name__ == "__main__":
    run_web_server()
