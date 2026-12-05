# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A13.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/settings_tests.py lines 1-241
```python
"""
settings_tests.py
-----------------
The "Test" buttons of the Settings tab. Each test checks one service with the
values you give it (the saved ones, or unsaved ones you just typed), and
returns a small result dict:

    {"service": "groq", "status": "pass" | "fail" | "warn" | "skip",
     "message": "...", "detail": "...", "ms": 412}

Rules:
* Tests only READ: they list models or read a shallow database key. They send
  no prompt text and use no tokens.
* The key never appears in a result: messages go through redact_text().
* Network clients are created by small factory functions, so tests can swap in
  fakes (see tests/test_settings_tests.py).
"""

from __future__ import annotations

import json
import time
from pathlib import Path
from typing import Callable

from app.logger import get_logger
from app.settings_store import SECRET_KEYS, SettingsStore, redact_text

log = get_logger(__name__)

try:
    from groq import Groq
except ImportError:  # pragma: no cover - optional dependency
    Groq = None

try:
    from google import genai
except ImportError:  # pragma: no cover - optional dependency
    genai = None

try:
    import firebase_admin
    from firebase_admin import credentials, db
except ImportError:  # pragma: no cover - optional dependency
    firebase_admin = None
    credentials = None
    db = None

SERVICES = ("groq", "gemini", "firebase")

Getter = Callable[[str], str]


def scrub(text, secrets=()) -> str:
    """Removes saved secrets AND any extra values (such as a key typed but not saved yet)."""
    text = redact_text(text)
    for secret in secrets:
        if secret and len(secret) >= 4:
            text = text.replace(secret, "***")
    return text


def _result(service: str, status: str, message: str, detail: str = "", t0: float | None = None) -> dict:
    return {
        "service": service,
        "status": status,
        "message": message,
        "detail": detail,
        "ms": int((time.time() - t0) * 1000) if t0 else 0,
    }


def explain_error(service: str, err: Exception) -> str:
    """Turns an SDK exception into a one-line, human reason (no secrets)."""
    msg = str(err)
    low = msg.lower()
    name = {"groq": "Groq", "gemini": "Gemini", "firebase": "Firebase"}.get(service, service)
    if "401" in msg or "403" in msg or "invalid api key" in low or "api_key_invalid" in low or "permission" in low \
            or "unauthorized" in low or "unauthenticated" in low:
        return f"{name} rejected the key. Check it was copied completely and is still active."
    if "429" in msg or "rate limit" in low or "resource_exhausted" in low or "quota" in low:
        return f"{name} says you are over the rate limit or quota. The key itself may be fine; try again later."
    if "404" in msg or "not found" in low or "not_found" in low:
        return f"{name} could not find that model. Check the model name."
    if any(w in low for w in ("connection", "timed out", "timeout", "name or service", "network", "getaddrinfo", "ssl")):
        return f"Could not reach {name}. Check your internet connection (or proxy)."
    return f"{name} test failed: {msg[:200]}"


# ----------------------------------------------------------------------------
# Groq
# ----------------------------------------------------------------------------


def _make_groq(api_key: str):
    return Groq(api_key=api_key, timeout=15.0, max_retries=0)


def test_groq(get: Getter, client_factory: Callable = None) -> dict:
    t0 = time.time()
    key = get("GROQ_API_KEY")
    if not key:
        return _result("groq", "skip", "No Groq key yet. Paste one first.")
    factory = client_factory or (_make_groq if Groq is not None else None)
    if factory is None:
        return _result("groq", "fail", "The 'groq' package is not installed (pip install -r requirements.txt).")
    model = get("GROQ_MODEL_ID")
    try:
        client = factory(key)
        listing = client.models.list()
        ids = [getattr(m, "id", "") for m in getattr(listing, "data", listing) or []]
    except Exception as e:  # noqa: BLE001
        log.info("Groq test failed (%s)", type(e).__name__)
        return _result("groq", "fail", explain_error("groq", e), str(e)[:300], t0)
    if model and ids and model not in ids:
        return _result(
            "groq", "warn",
            f"Key works, but model '{model}' is not in your list. Chat will fail until you change the model.",
            "Available examples: " + ", ".join(sorted(ids)[:6]), t0,
        )
    return _result("groq", "pass", f"Key works. Model '{model}' is available." if ids else "Key works.", "", t0)


# ----------------------------------------------------------------------------
# Gemini
# ----------------------------------------------------------------------------


def _make_gemini(api_key: str):
    return genai.Client(api_key=api_key)


def _gemini_has(client, model_id: str) -> bool:
    try:
        client.models.get(model=model_id)
        return True
    except Exception as e:  # noqa: BLE001
        low = str(e).lower()
        if "404" in low or "not_found" in low or "not found" in low:
            return False
        raise


def test_gemini(get: Getter, client_factory: Callable = None) -> dict:
    t0 = time.time()
    key = get("GEMINI_API_KEY")
    if not key:
        return _result("gemini", "skip", "No Gemini key yet. Paste one first.")
    factory = client_factory or (_make_gemini if genai is not None else None)
    if factory is None:
        return _result("gemini", "fail", "The 'google-genai' package is not installed (pip install -r requirements.txt).")
    try:
        client = factory(key)
        missing = []
        for label, setting in (("Strategy model", "GEMINI_MODEL_ID"), ("Screen scan model", "SCREEN_MODEL_ID")):
            model_id = get(setting)
            if model_id and not _gemini_has(client, model_id):
                missing.append(f"{label} '{model_id}'")
    except Exception as e:  # noqa: BLE001
        log.info("Gemini test failed (%s)", type(e).__name__)
        return _result("gemini", "fail", explain_error("gemini", e), str(e)[:300], t0)
    if missing:
        return _result("gemini", "warn", "Key works, but not found: " + "; ".join(missing) + ". Fix the model name.", "", t0)
    return _result("gemini", "pass", "Key works. Both models are available.", "", t0)


# ----------------------------------------------------------------------------
# Firebase
# ----------------------------------------------------------------------------


def _firebase_online_check(path: Path, database_url: str) -> None:
    """Connects with a throwaway named app and reads one shallow key. Always cleans up."""
    app = None
    try:
        cred = credentials.Certificate(str(path))
        app = firebase_admin.initialize_app(cred, {"databaseURL": database_url}, name="ksm-settings-test")
        db.reference("/", app=app).get(shallow=True)
    finally:
        if app is not None:
            try:
                firebase_admin.delete_app(app)
            except Exception:  # noqa: BLE001
                pass


def test_firebase(get: Getter, online_check: Callable = None) -> dict:
    t0 = time.time()
    path_text = get("FIREBASE_SERVICE_ACCOUNT_PATH")
    url = get("FIREBASE_DATABASE_URL")
    path = Path(path_text).expanduser() if path_text else None
    if path is None or not path.is_absolute():
        # a relative path means the old project-folder layout
        from app import config
        path = config.BASE_DIR / (path_text or "serviceAccountKey.json")
    if not path.exists():
        return _result("firebase", "fail", "No service account file found. Use 'Import file' to add it.")
    try:
        info = SettingsStore.check_firebase_json(path.read_text(encoding="utf-8"))
    except Exception as e:  # noqa: BLE001
        return _result("firebase", "fail", str(e), "", t0)
    if not url:
        return _result("firebase", "warn", f"Service account is valid (project {info.get('project_id')}), "
                       "but the Database URL is empty.", "", t0)
    if not url.lower().startswith("https://"):
        return _result("firebase", "fail", "The Database URL must start with https://", "", t0)
    check = online_check or (_firebase_online_check if firebase_admin is not None else None)
    if check is None:
        return _result("firebase", "warn", "File and URL look right, but 'firebase-admin' is not installed, "
                       "so the connection was not tested.", "", t0)
    try:
        check(path, url)
    except Exception as e:  # noqa: BLE001
        log.info("Firebase test failed (%s)", type(e).__name__)
        return _result("firebase", "fail", explain_error("firebase", e), str(e)[:300], t0)
    return _result("firebase", "pass", f"Connected to project '{info.get('project_id')}'.", "", t0)


# ----------------------------------------------------------------------------


def run_test(service: str, store: SettingsStore, overrides: dict | None = None, **factories) -> dict:
    """Runs one test. `overrides` are unsaved values typed in the form; they win over saved ones."""
    overrides = {k: str(v).strip() for k, v in (overrides or {}).items() if str(v).strip()}

    def get(key: str) -> str:
        return overrides[key] if key in overrides else store.get(key)

    if service == "groq":
        result = test_groq(get, factories.get("groq_factory"))
    elif service == "gemini":
        result = test_gemini(get, factories.get("gemini_factory"))
    elif service == "firebase":
        result = test_firebase(get, factories.get("firebase_check"))
    else:
        return _result(service, "fail", f"Unknown service: {service}")
    # last line of defence: no key (saved or typed) may leave this module
    secrets = [get(k) for k in SECRET_KEYS]
    result["message"] = scrub(result["message"], secrets)
    result["detail"] = scrub(result["detail"], secrets)
    return result
```

## app/gui/web_api.py lines 682-712
```python
    def settings_get(self) -> str:
        data = self._settings.describe()
        with self._settings_lock:
            data["restart_pending"] = list(self._restart_keys)
        data["shared"] = self.config_status()          # Phase 5E: badges, this device, edits that lost, status (never raises)
        return json.dumps(data)

    def settings_set(self, key, value) -> dict:
        key = str(key)
        defn = settings_store.BY_KEY.get(key)
        if defn is None:
            return {"ok": False, "error": f"Unknown setting: {key}"}
        res = self._settings.set(key, value)
        if not res.ok:
            return {"ok": False, "error": res.error}
        return {"ok": True, "warning": res.warning, "restart": defn.restart,
                "conflict": self._settings.stored_source_conflict(key)}

    def settings_delete(self, key) -> dict:
        res = self._settings.delete(str(key))
        return {"ok": res.ok, "error": res.error}

    def settings_reveal(self, key) -> dict:
        try:
            return {"ok": True, "value": self._settings.reveal(str(key))}
        except settings_store.SettingsError as e:
            return {"ok": False, "error": str(e)}

    def settings_history(self) -> str:
        return json.dumps({"lines": self._settings.history(60)})

```

## app/gui/web_api.py lines 823-870
```python
    def settings_test(self, service, overrides=None) -> dict:
        service = str(service)
        if service not in settings_tests.SERVICES:
            return {"ok": False, "error": f"Unknown service: {service}"}
        if isinstance(overrides, str):
            try:
                overrides = json.loads(overrides or "{}")
            except ValueError:
                overrides = {}
        overrides = {k: v for k, v in (overrides or {}).items() if k in settings_store.BY_KEY}
        with self._settings_lock:
            if self._tests.get(service, {}).get("running"):
                return {"ok": False, "error": "A test for this service is already running."}
            self._tests[service] = {"running": True, "result": None}
        threading.Thread(target=self._run_settings_test, args=(service, overrides), daemon=True).start()
        return {"ok": True}

    def _run_settings_test(self, service: str, overrides: dict) -> None:
        try:
            result = settings_tests.run_test(service, self._settings, overrides, **getattr(self, "_test_factories", {}))
        except Exception as e:  # noqa: BLE001
            log.exception("Settings test crashed")
            result = {"service": service, "status": "fail",
                      "message": self._redact(f"Test crashed: {e}"), "detail": "", "ms": 0}
        with self._settings_lock:
            self._tests[service] = {"running": False, "result": result}

    def settings_test_status(self) -> str:
        with self._settings_lock:
            return json.dumps(self._tests)

    # -- Phase 5E: prompts and shared configuration -------------------------------------------------------------------
    # Methods only (RULEBOOK section 7). Every method answers with a plain dict, never raises, and never carries a key:
    # error text goes through `_redact`. The page never reaches the stores themselves, only these answers.
    _ROLE_LABELS = {"chat": "AI chat", "task_extraction": "Task extraction", "audit": "Strategy audit",
                    "screen_scan": "Screen scan"}

    def _ps(self):
        return self._prompts_obj or prompt_store.get_store()

    def _sh(self):
        return self._shared_obj or shared_settings.get_shared()

    def _hb(self):
        return self._hub_obj or config_sync.get_hub()

    def _changes(self, raw):
        """The editor sends {block id: {text?, enabled?, title?, order?} | null} as a JSON string (or a dict)."""
```

## app/gui/webui/app.js lines 565-780
```python
  // ---- settings tab --------------------------------------------------------------------
  var setEls = {
    groups: document.getElementById("ksm-set-groups"),
    storage: document.getElementById("ksm-set-storage"),
    status: document.getElementById("ksm-set-status"),
    legacy: document.getElementById("ksm-set-legacy"),
    restart: document.getElementById("ksm-set-restart"),
    search: document.getElementById("ksm-set-search"),
    importCard: document.getElementById("ksm-set-import"),
    importText: document.getElementById("ksm-set-import-text"),
    importOver: document.getElementById("ksm-set-import-over"),
    importResult: document.getElementById("ksm-set-import-result"),
    history: document.getElementById("ksm-set-history"),
    shared: document.getElementById("ksm-set-shared")
  };
  var settingsData = null;     // last answer of settings_get
  var drafts = {};             // key -> text typed in an open editor (survives re-draw)
  var editing = {};            // key -> true while its editor is open
  var fieldErrors = {};        // key -> last validation error
  var testResults = {};        // service -> {running, result}
  var testTimer = null;
  var fbPasteOpen = false;
  var confirmKey = null;       // key waiting for its second "Confirm?" click
  var confirmTimer = null;

  function setStatus(text, cls) {
    setEls.status.textContent = text || "";
    setEls.status.className = cls || "";
  }

  var SCOPE_LABEL = {
    common: ["COMMON", "One value for every computer and app. Kept in your Firebase when 'Keep settings online' is on."],
    per_device: ["THIS DEVICE", "A value for this computer only. Kept in your Firebase under this device, so you can see it elsewhere."],
    local_only: ["LOCAL ONLY", "Stays on this computer. It is needed before the app can reach Firebase, so it is never stored there."],
    secret: ["SECRET", "An API key. Never stored in Firebase."]
  };
  var SOURCE_LABEL = { store: "SAVED", env: "ENVIRONMENT", dotenv: ".ENV FILE", "default": "DEFAULT" };

  function loadSettings() {
    if (!api) return Promise.resolve();
    return api.settings_get().then(function (raw) {
      settingsRaw = raw;
      settingsData = JSON.parse(raw);
      renderSettings();
    });
  }

  // Values can change while the page is open (another computer, or Firebase catching up after being offline).
  // Re-read every few seconds, but only while the SETTINGS tab shows, no field is open for editing, and something changed.
  var settingsRaw = "";
  function refreshSettingsLive() {
    if (!api || activeTab !== "settings" || settingsBusy()) return;
    api.settings_get().then(function (raw) {
      if (raw === settingsRaw || activeTab !== "settings" || settingsBusy()) return;
      settingsRaw = raw;
      settingsData = JSON.parse(raw);
      renderSettings();
    }).catch(function () {});
  }
  function settingsBusy() {
    return Object.keys(editing).length > 0 || Object.keys(drafts).length > 0;
  }

  function renderStorage(d) {
    setEls.storage.innerHTML = "";
    var k = el("span", "ksm-chip2 " + (d.backend_secure ? "ok" : "warn"));
    k.appendChild(el("span", null, d.backend_secure ? "Keys stored in: " + d.backend : "Keys stored in a protected file"));
    k.title = d.backend_secure
      ? "Your API keys are kept by the operating system, not in a file."
      : "No OS keychain was found, so keys are kept in a file only you can read. Install the 'keyring' package for better protection.";
    setEls.storage.appendChild(k);
    var f = el("span", "ksm-chip2");
    f.appendChild(el("span", null, "Folder:"));
    f.appendChild(el("span", "path", d.folder));
    f.title = d.folder;
    setEls.storage.appendChild(f);
    if (d.load_problem) {
      setEls.storage.appendChild(el("span", "ksm-chip2 warn", d.load_problem));
    }
  }

  function renderNotices(d) {
    var lg = d.legacy || {};
    var offer = !lg.dismissed && ((lg.dotenv_keys || []).length || lg.firebase_file);
    setEls.legacy.hidden = !offer;
    setEls.legacy.innerHTML = "";
    if (offer) {
      var parts = [];
      if ((lg.dotenv_keys || []).length) parts.push(lg.dotenv_keys.length + " value(s) from your old .env file");
      if (lg.firebase_file) parts.push("your serviceAccountKey.json");
      setEls.legacy.appendChild(el("span", "grow", "Found " + parts.join(" and ") +
        " in the project folder. Import them once into the common settings folder, and you will never need to copy them again."));
      var go = el("button", "ksm-btn", "Import now");
      go.addEventListener("click", function () {
        api.settings_import_legacy().then(function (r) {
          setStatus("Imported " + r.imported.length + " item(s)" + (r.problems.length ? "; problems: " + r.problems.join(" | ") : "") + ".", r.problems.length ? "warn" : "ok");
          loadSettings();
        });
      });
      var no = el("button", "ksm-btn ghost", "Not now");
      no.addEventListener("click", function () { api.settings_dismiss_legacy().then(loadSettings); });
      setEls.legacy.appendChild(go);
      setEls.legacy.appendChild(no);
    }
    var rp = d.restart_pending || [];
    setEls.restart.hidden = !rp.length;
    setEls.restart.textContent = rp.length ? "Restart the app to apply: " + rp.join(", ") + "." : "";
  }

  function entryDisplay(e) {
    if (e.kind === "secret") return e.is_set ? e.shown : "";
    if (e.kind === "bool") return e.value === "true" ? "On" : "Off";
    return e.value;
  }

  function makeBadge(e) {
    var cls, txt;
    if (!e.is_set && e.kind === "secret") { cls = "unset"; txt = "NOT SET"; }
    else { cls = e.source; txt = SOURCE_LABEL[e.source] || e.source.toUpperCase(); }
    var b = el("span", "ksm-badge " + cls, txt);
    if (e.source === "env") b.title = "Set by a real environment variable. It wins over anything saved here.";
    if (e.source === "dotenv") b.title = "Read from the old .env file. Save it here to move it to the common folder.";
    return b;
  }

  function saveSetting(e, value, done) {
    api.settings_set(e.key, value).then(function (res) {
      if (!res.ok) {
        fieldErrors[e.key] = res.error || "Could not save.";
        setStatus(e.label + ": " + fieldErrors[e.key], "err");
        renderSettings();
        return;
      }
      delete fieldErrors[e.key]; delete drafts[e.key]; delete editing[e.key];
      var msg = e.label + " saved" + (res.restart ? " (restart needed to apply)." : " and applied.");
      if (res.conflict) msg += " " + res.conflict;
      setStatus(res.warning ? msg + " " + res.warning : msg, res.warning || res.conflict ? "warn" : "ok");
      if (done) done();
      loadSettings();
    });
  }

  function askDelete(e, btn) {
    if (confirmKey !== e.key) {
      confirmKey = e.key;
      btn.textContent = "Confirm?";
      btn.classList.add("danger");
      clearTimeout(confirmTimer);
      confirmTimer = setTimeout(function () { confirmKey = null; renderSettings(); }, 3500);
      return;
    }
    confirmKey = null;
    clearTimeout(confirmTimer);
    api.settings_delete(e.key).then(function (res) {
      if (!res.ok) { setStatus(res.error || "Could not delete.", "err"); return; }
      delete drafts[e.key]; delete editing[e.key]; delete fieldErrors[e.key];
      setStatus(e.label + " removed from saved settings" + (e.kind === "secret" ? "." : "; the default applies."), "ok");
      loadSettings();
    });
  }

  function buildValueCell(e) {
    var cell = el("div", "ksm-set-value");
    var btns = el("div", "ksm-set-btns");

    if (e.kind === "bool") {
      var sw = el("label", "ksm-switch");
      var cb = document.createElement("input");
      cb.type = "checkbox";
      cb.checked = e.value === "true";
      cb.setAttribute("aria-label", e.label);
      var track = el("span", "track");
      sw.appendChild(cb); sw.appendChild(track);
      sw.appendChild(el("span", null, cb.checked ? "On" : "Off"));
      cb.addEventListener("change", function () { saveSetting(e, cb.checked ? "true" : "false"); });
      cell.appendChild(sw);
      cell.appendChild(makeBadge(e));
    } else if (e.kind === "choice") {
      var sel = document.createElement("select");
      sel.setAttribute("aria-label", e.label);
      e.choices.forEach(function (c) {
        var o = document.createElement("option");
        o.value = c; o.textContent = c; o.selected = c === e.value;
        sel.appendChild(o);
      });
      sel.addEventListener("change", function () { saveSetting(e, sel.value); });
      cell.appendChild(sel);
      cell.appendChild(makeBadge(e));
    } else if (e.key === "FIREBASE_SERVICE_ACCOUNT_PATH") {
      var fb = settingsData.firebase_file;
      cell.appendChild(el("span", fb ? "val" : "val empty", fb ? (fb.in_store ? "Imported file in the config folder" : fb.path) : "No file imported"));
      cell.appendChild(makeBadge(e));
    } else if (editing[e.key]) {
      var inp = document.createElement("input");
      inp.type = e.kind === "secret" ? "password" : "text";
      inp.value = drafts[e.key] !== undefined ? drafts[e.key] : (e.kind === "secret" ? "" : e.value);
      inp.autocomplete = "off"; inp.spellcheck = false;
      inp.placeholder = e.kind === "secret" ? (e.placeholder || "Paste new key") : (e.placeholder || e.default || "");
      inp.setAttribute("aria-label", e.label);
      if (fieldErrors[e.key]) inp.classList.add("bad");
      inp.addEventListener("input", function () { drafts[e.key] = inp.value; });
      inp.addEventListener("keydown", function (ev) {
        if (ev.key === "Enter") { ev.preventDefault(); saveSetting(e, inp.value); }
        if (ev.key === "Escape") { delete editing[e.key]; delete drafts[e.key]; delete fieldErrors[e.key]; renderSettings(); }
      });
      cell.appendChild(inp);
      if (e.kind === "secret") {
        var eye = el("button", "ksm-btn ghost", "Show");
        eye.type = "button";
        eye.addEventListener("click", function () {
          inp.type = inp.type === "password" ? "text" : "password";
          eye.textContent = inp.type === "password" ? "Show" : "Hide";
        });
        btns.appendChild(eye);
        if (e.stored) {
          var rev = el("button", "ksm-btn ghost", "Reveal current");
```

## tests/test_settings_api.py lines 1-328
```python
"""Phase 3B-3D: the Settings methods of WebAPI and live apply without restart."""
import json
import logging
import time

import pytest

from app import config, settings_store
from app.ai_assistant import AIAssistant
from tests.taskhelpers import make_store
from app.gui.web_api import WebAPI
from app.logger import RedactSecretsFilter
from app.screen_analyzer import ScreenAnalyzer
from app.settings_store import FileBackend, SettingsStore
from app.strategy_officer import StrategyOfficer

GROQ = "gsk_abcdefghijklmnop1234"
GEMINI = "AIzaSyABCDEFGHIJKLMNOP9876"
FB = {"type": "service_account", "project_id": "demo", "private_key": "-----BEGIN PRIVATE KEY-----\nx\n-----END PRIVATE KEY-----\n",
      "client_email": "b@demo.iam.gserviceaccount.com"}


@pytest.fixture
def env(tmp_path, monkeypatch):
    proj = tmp_path / "proj"
    proj.mkdir()
    st = SettingsStore(directory=tmp_path / "cfg", dotenv_path=proj / ".env", environ={},
                       secret_backend=FileBackend(tmp_path / "cfg" / "secrets.json"))
    config.reload(st)
    api = WebAPI(make_store(tmp_path), AIAssistant(), StrategyOfficer(), ScreenAnalyzer(), settings=st)
    return api, st, proj


def last_chat(api):
    return json.loads(api.get_chat_updates(0))["messages"][-1]["text"]


def test_saving_a_groq_key_turns_chat_on_without_a_restart(env):
    api, st, _ = env
    assert json.loads(api.get_snapshot())["groq_available"] is False
    res = api.settings_set("GROQ_API_KEY", GROQ)
    assert res["ok"] and res["restart"] is False
    assert json.loads(api.get_snapshot())["groq_available"] is True
    assert config.GROQ_API_KEY == GROQ and api._assistant.available
    assert "Chat is ready" in last_chat(api)


def test_deleting_the_key_turns_chat_off_again(env):
    api, st, _ = env
    api.settings_set("GROQ_API_KEY", GROQ)
    assert api.settings_delete("GROQ_API_KEY")["ok"]
    assert api._assistant.available is False and config.GROQ_API_KEY == ""
    assert "Chat is off" in last_chat(api)


def test_gemini_key_enables_strategy_and_screen_scan(env):
    api, st, _ = env
    api.settings_set("GEMINI_API_KEY", GEMINI)
    assert api._officer.available and api._screen.problem() == ""  # needs google-genai + Pillow installed
    assert json.loads(api.get_snapshot())["gemini_available"] is True


def test_model_and_tuning_changes_apply_live(env):
    api, st, _ = env
    api.settings_set("GROQ_MODEL_ID", "my-model")
    api.settings_set("SCREEN_MAX_WIDTH", "1280")
    api.settings_set("USER_NAME", "Ravi")
    assert (config.GROQ_MODEL_ID, config.SCREEN_MAX_WIDTH, config.USER_NAME) == ("my-model", 1280, "Ravi")
    assert json.loads(api.get_snapshot())["user_name"] == "Ravi"


def test_bad_values_are_refused_and_nothing_changes(env):
    api, st, _ = env
    r = api.settings_set("SCREEN_MAX_WIDTH", "99999")
    assert r["ok"] is False and "at most" in r["error"] and config.SCREEN_MAX_WIDTH == 1920
    assert api.settings_set("NOPE", "x")["ok"] is False


def test_restart_needed_settings_are_listed_not_applied_silently(env):
    api, st, _ = env
    assert json.loads(api.get_snapshot())["restart_pending"] is False
    r = api.settings_set("ENABLE_FIREBASE", "true")
    assert r["restart"] is True
    assert json.loads(api.get_snapshot())["restart_pending"] is True
    assert "Enable mobile sync" in json.loads(api.settings_get())["restart_pending"]


def test_settings_get_masks_secrets(env):
    api, st, _ = env
    api.settings_set("GROQ_API_KEY", GROQ)
    raw = api.settings_get()
    assert GROQ not in raw
    groq = [e for e in json.loads(raw)["entries"] if e["key"] == "GROQ_API_KEY"][0]
    assert groq["shown"] == "gsk_…1234" and groq["value"] == "" and groq["is_set"]


def test_reveal_is_available_for_secrets_only_and_is_logged(env):
    api, st, _ = env
    api.settings_set("GROQ_API_KEY", GROQ)
    assert api.settings_reveal("GROQ_API_KEY") == {"ok": True, "value": GROQ}
    assert api.settings_reveal("USER_NAME")["ok"] is False
    assert any("reveal" in line for line in json.loads(api.settings_history())["lines"])


def test_legacy_offer_flag_import_and_dismiss(env):
    api, st, proj = env
    (proj / ".env").write_text(f"GROQ_API_KEY={GROQ}\n", encoding="utf-8")
    (proj / "serviceAccountKey.json").write_text(json.dumps(FB))
    st.reload_from_disk()
    api._refresh_legacy_offer()
    assert json.loads(api.get_snapshot())["legacy_offer"] is True
    r = api.settings_import_legacy()
    assert r["ok"] and "GROQ_API_KEY" in r["imported"]
    assert api._assistant.available                      # live, thanks to notify_all
    assert json.loads(api.get_snapshot())["legacy_offer"] is False


def test_dismiss_hides_the_offer(env):
    api, st, proj = env
    (proj / ".env").write_text(f"GROQ_API_KEY={GROQ}\n", encoding="utf-8")
    st.reload_from_disk()
    api._refresh_legacy_offer()
    assert api._legacy_offer is True
    api.settings_dismiss_legacy()
    assert api._legacy_offer is False


def test_import_env_text_and_firebase_text_through_the_api(env):
    api, st, _ = env
    r = api.settings_import_env_text(f"GEMINI_API_KEY={GEMINI}")
    assert r["ok"] and r["imported"] == ["GEMINI_API_KEY"] and api._officer.available
    assert api.settings_import_env_text("junk")["ok"] is False
    fb = api.settings_import_firebase_text(json.dumps(FB))
    assert fb["ok"] and fb["project_id"] == "demo"
    assert api.settings_import_firebase_text("{}")["ok"] is False
    assert json.loads(api.settings_get())["firebase_file"]["in_store"] is True
    assert api.settings_remove_firebase_file()["ok"]


def test_file_dialogs_fail_politely_without_a_window(env):
    api, st, _ = env
    for call in (api.settings_pick_firebase_file, api.settings_pick_env_file, api.settings_save_backup, api.settings_pick_restore):
        assert call() == {"ok": False, "cancelled": True}


def test_backup_text_roundtrip_through_the_api(env):
    api, st, _ = env
    api.settings_set("USER_NAME", "Ravi")
    api.settings_set("GROQ_API_KEY", GROQ)
    text = api.settings_backup_text()
    assert GROQ not in text
    api.settings_delete("USER_NAME")
    r = api.settings_restore_text(text)
    assert r["ok"] and config.USER_NAME == "Ravi"


def _wait_for_test(api, service, seconds=3):
    end = time.time() + seconds
    while time.time() < end:
        state = json.loads(api.settings_test_status()).get(service, {})
        if state and not state["running"]:
            return state["result"]
        time.sleep(0.02)
    raise AssertionError("test did not finish")


def test_connection_test_runs_in_background_and_reports(env):
    from types import SimpleNamespace
    api, st, _ = env
    api._test_factories = {"groq_factory": lambda k: SimpleNamespace(models=SimpleNamespace(
        list=lambda: SimpleNamespace(data=[SimpleNamespace(id=config.GROQ_MODEL_ID)])))}
    assert api.settings_test("groq", json.dumps({"GROQ_API_KEY": GROQ}))["ok"]
    result = _wait_for_test(api, "groq")
    assert result["status"] == "pass" and GROQ not in json.dumps(result)
    assert api.settings_test("bogus")["ok"] is False


def test_a_crashing_test_becomes_a_failed_result(env):
    api, st, _ = env
    api._test_factories = {"groq_factory": lambda k: (_ for _ in ()).throw(RuntimeError(f"boom {GROQ}"))}
    api.settings_set("GROQ_API_KEY", GROQ)
    api.settings_test("groq")
    result = _wait_for_test(api, "groq")
    assert result["status"] == "fail" and GROQ not in json.dumps(result)


# ------------------------------------------------------------------ keys never reach the log
def test_log_filter_removes_secrets_from_messages_and_tracebacks(tmp_path):
    st = SettingsStore(directory=tmp_path / "cfg", environ={}, secret_backend=FileBackend(tmp_path / "s.json"))
    st.set("GROQ_API_KEY", GROQ)
    settings_store._store = st
    try:
        f = RedactSecretsFilter()
        rec = logging.LogRecord("ksm.x", logging.ERROR, __file__, 1, "request failed with key %s", (GROQ,), None)
        assert f.filter(rec) and GROQ not in rec.getMessage() and "***" in rec.getMessage()
        try:
            raise RuntimeError("401 for " + GROQ)
        except RuntimeError:
            import sys
            rec2 = logging.LogRecord("ksm.x", logging.ERROR, __file__, 2, "boom", (), sys.exc_info())
        f.filter(rec2)
        assert GROQ not in rec2.getMessage() and rec2.exc_info is None
    finally:
        settings_store._store = config.SETTINGS


def test_chat_and_bridge_errors_are_redacted(env):
    api, st, _ = env
    api.settings_set("GROQ_API_KEY", GROQ)
    api.bridge_log(f"[ERROR] failed {GROQ}")
    assert GROQ not in json.loads(api.get_bridge_log(0))["entries"][-1]


def test_only_the_api_methods_are_exposed_to_the_page(env):
    """pywebview walks every PUBLIC attribute of js_api and exposes what it finds.
    A public `settings`/`store`/... attribute once exposed hundreds of functions
    (including keychain get/delete) and broke the whole UI. Keep them private."""
    import inspect
    api, _, _ = env
    public = [n for n in dir(api) if not n.startswith("_")]
    for n in public:
        assert inspect.ismethod(getattr(api, n)), f"public non-method attribute on WebAPI: {n}"


# ------------------------------------------------------------------ Phase 4F-2: online-copy switches act at once
@pytest.fixture
def live(tmp_path, env):
    """WebAPI wired to real TaskSync/ChatSync/RecordSync that use the REAL settings switches, on one fake cloud.
    The engine starts disabled and both switches are saved as off first, as at start-up when the owner turned them off
    (6C-3: never-set switches are ON, so these tests state the off start explicitly)."""
    from app import cloud_sync as cs
    from app.chat_sync import ChatSync
    from app.record_sync import RecordSync

    api0, st, proj = env
    for k in ("SYNC_CHAT", "SYNC_AUDITS_SCANS"):
        st.set(k, "false")
    config.reload(st)
    cloud = cs.MemoryCloud()
    engine = cs.SyncEngine(cloud, state_path=tmp_path / "sync_state.json", enabled=False)
    store = make_store(tmp_path, name="live")
    chat = ChatSync(engine, background=False)
    rec = RecordSync(engine, background=False)
    api = WebAPI(store, AIAssistant(), StrategyOfficer(), ScreenAnalyzer(), settings=st,
                 chat_sync=chat, record_sync=rec)
    yield SimpleNs(api=api, cloud=cloud, store=store, rec=rec, chat=chat)
    for k in ("SYNC_CHAT", "SYNC_AUDITS_SCANS"):
        st.set(k, "false")
    config.reload(st)


class SimpleNs:
    def __init__(self, **kw):
        self.__dict__.update(kw)


def paths(cloud, root):
    return [p for p in cloud.data if p.startswith(root + "/")]


def test_switch_settings_do_not_ask_for_a_restart(env):
    api, st, _ = env
    for key in ("SYNC_CHAT", "SYNC_AUDITS_SCANS"):
        r = api.settings_set(key, "true")
        assert r["ok"] and r["restart"] is False, key
    assert json.loads(api.get_snapshot())["restart_pending"] is False
    assert json.loads(api.settings_get())["restart_pending"] == []


def test_audits_switch_off_sends_nothing_and_on_resumes_without_restart(live):
    from app import cloud_sync as cs
    live.rec.record_audit("first audit")
    assert paths(live.cloud, cs.AUDIT_ROOT) == []                       # switch off at start: nothing sent
    assert live.api.settings_set("SYNC_AUDITS_SCANS", "true")["ok"]
    live.rec.record_audit("second audit")                               # engine was disabled at start; switch works live
    assert len(paths(live.cloud, cs.AUDIT_ROOT)) == 1
    assert live.api.settings_set("SYNC_AUDITS_SCANS", "false")["ok"]
    live.rec.record_audit("third audit")
    assert len(paths(live.cloud, cs.AUDIT_ROOT)) == 1                   # off again: nothing more goes out
    live.api.settings_set("SYNC_AUDITS_SCANS", "true")
    live.rec.record_audit("fourth audit")
    assert len(paths(live.cloud, cs.AUDIT_ROOT)) == 2                   # resumes


def test_chat_switch_off_sends_nothing_and_on_resumes_without_restart(live):
    from app import cloud_sync as cs
    live.chat.record("user", "hello while off")
    assert paths(live.cloud, cs.CHAT_ROOT) == []
    live.api.settings_set("SYNC_CHAT", "true")
    live.chat.record("user", "hello while on")
    assert len(paths(live.cloud, cs.CHAT_ROOT)) == 1
    live.api.settings_set("SYNC_CHAT", "false")
    live.chat.record("user", "hello off again")
    assert len(paths(live.cloud, cs.CHAT_ROOT)) == 1


def test_tasks_are_always_online_and_the_old_tasks_switch_is_refused(live):
    """6B-2: tasks live in Firebase. 6C-2: the old 'Keep tasks online' switch is gone; setting it is refused, not a crash."""
    r = live.api.settings_set("SYNC_TASKS", "false")
    assert r["ok"] is False and "Unknown setting" in json.dumps(r)
    assert "SYNC_TASKS" not in {e["key"] for e in json.loads(live.api.settings_get())["entries"]}
    live.store.add_task("Existing task", 2, 2, "2030-01-01 09:00:00")
    assert len(live.store.all_tasks()) == 1
    assert len(live.store._cloud.keys("ksm/tasks")) == 1


def test_a_broken_sync_object_never_breaks_saving_a_switch(env):
    api, st, _ = env

    class Broken:
        def sync_now(self):
            raise RuntimeError("boom")

    api._chat_sync = api._record_sync = Broken()
    for key in ("SYNC_CHAT", "SYNC_AUDITS_SCANS"):
        assert api.settings_set(key, "true")["ok"] is True
    for key in ("SYNC_CHAT", "SYNC_AUDITS_SCANS"):
        api.settings_set(key, "false")


def test_settings_tab_shows_the_two_online_copy_switches_on_when_never_set(env):
    """6C-3: SETTINGS (describe) shows the chat and audit/scan switches on, and no tasks switch."""
    api, st, _ = env
    for key in ("SYNC_CHAT", "SYNC_AUDITS_SCANS"):
        st.delete(key)
    entries = {e["key"]: e for e in json.loads(api.settings_get())["entries"]}
    assert entries["SYNC_CHAT"]["value"] == "true" and entries["SYNC_AUDITS_SCANS"]["value"] == "true"
    assert "SYNC_TASKS" not in entries
```
