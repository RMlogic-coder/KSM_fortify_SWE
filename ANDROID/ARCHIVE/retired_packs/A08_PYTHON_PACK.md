# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A08.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/config_sync.py lines 1-398
```python
"""
config_sync.py
---------------
Phase 5D: the one live connection that keeps the shared configuration current.

What it does
* Opens ONE live listener on `ksm/config` (one connection for the prompts, the active choice, the common settings and the
  device nodes together; old prompt versions live elsewhere and are not downloaded).
* Every change that arrives is handed to `PromptStore.apply_snapshot` and `SharedSettings.apply_snapshot`, so an edited
  prompt block or a changed shared setting reaches the NEXT AI call without a restart (`config.reload()` is run after a
  setting was applied).
* At start-up, in a background thread, runs the two `sync()` routines (read, send what waits, seed what is missing).
* Does nothing at all while both switches (`SYNC_PROMPTS`, `SYNC_SETTINGS`) are off or Firebase is not configured: no
  connection, no read, no write. Turning a switch on or off, or changing the Firebase settings, is picked up live.
* Never blocks the app: `start()` returns at once, the listener's events are applied on a worker thread (a burst of
  events is merged into the newest one), and a failed connection is retried with a growing pause.

It holds no data of its own. The consumers read prompts through `app/prompt_use.py`.
"""

from __future__ import annotations

import json
import threading
import time
from typing import Any, Optional

from app import cloud_sync, config, prompt_store, settings_store, shared_settings
from app.logger import get_logger

log = get_logger(__name__)

CONFIG_ROOT = f"{cloud_sync.ROOT}/config"
# Settings whose change can open or close the connection (the two switches and the three that reach Firebase).
WATCHED_KEYS = frozenset({"SYNC_PROMPTS", "SYNC_SETTINGS", "ENABLE_FIREBASE", "FIREBASE_DATABASE_URL",
                          "FIREBASE_SERVICE_ACCOUNT_PATH"})


def _same(a: Any, b: Any) -> bool:
    try:
        return json.dumps(a, sort_keys=True, default=str) == json.dumps(b, sort_keys=True, default=str)
    except Exception:  # noqa: BLE001
        return False


class ConfigSync:
    def __init__(self, prompts=None, shared=None, cloud=None, background: bool = True,
                 retry_s: Optional[float] = 30.0, max_retry_s: float = 300.0,
                 watch_s: Optional[float] = 15.0):
        self._prompts = prompts
        self._shared = shared
        self._cloud = cloud
        self._background = background
        self._retry_s = retry_s                  # first pause before a retry; None = never retry (tests)
        self._max_retry_s = max_retry_s
        self._watch_s = watch_s                  # how often a dead listener is looked for; None = never (tests)
        self._watch_timer: Optional[threading.Timer] = None
        self._attempts = 0                       # reconnects since the live connection was lost (shown to the user)
        self._lock = threading.RLock()
        self._reconcile_lock = threading.Lock()
        self._kick_lock = threading.Lock()
        self._thread: Optional[threading.Thread] = None
        self._again = False
        self._apply_lock = threading.Lock()
        self._apply_thread: Optional[threading.Thread] = None
        self._waiting: Optional[tuple] = None    # (tree,) the newest snapshot not applied yet
        self._handle = None
        self._timer: Optional[threading.Timer] = None
        self._delay = 0.0
        self._started = False
        self._stopped = False
        self._error = ""
        self._events = 0
        self._last_event_ms = 0
        self._last_prompts: Any = None
        self._last_settings: Any = None

    # ---- the parts ---------------------------------------------------------------------------------
    @property
    def prompts(self):
        if self._prompts is None:
            self._prompts = prompt_store.get_store()
        return self._prompts

    @property
    def shared(self):
        if self._shared is None:
            self._shared = shared_settings.get_shared()
        return self._shared

    @property
    def cloud(self):
        if self._cloud is None:
            self._cloud = cloud_sync.FirebaseCloudStore()
        return self._cloud

    def _prompts_on(self) -> bool:
        try:
            return bool(self.prompts.enabled())
        except Exception:  # noqa: BLE001
            return False

    def _settings_on(self) -> bool:
        try:
            return bool(self.shared.enabled())
        except Exception:  # noqa: BLE001
            return False

    def _record_error(self, e: Exception) -> str:
        msg = settings_store.redact_text(str(e) or type(e).__name__)
        with self._lock:
            self._error = msg
        log.info("Live configuration: %s", msg)
        return msg

    # ---- start / stop ---------------------------------------------------------------------------------
    def start(self) -> None:
        """Watches the settings for the switches, and runs the first sync in the background. Returns at once. Never raises."""
        with self._lock:
            if self._started:
                return
            self._started = True
            self._stopped = False
        try:
            self.shared.attach()
            self.shared.store.add_listener(self._on_setting)
        except Exception:  # noqa: BLE001
            log.exception("Could not start watching the settings")
        self._kick()
        self._arm_watch()

    def stop(self) -> None:
        with self._lock:
            self._stopped = True
            watch, self._watch_timer = self._watch_timer, None
        if watch is not None:
            watch.cancel()
        self._cancel_retry()
        self._close()

    # ---- the watchdog: a listener whose thread died is replaced ------------------------------------------------
    def _arm_watch(self) -> None:
        if self._watch_s is None or self._stopped:
            return
        with self._lock:
            if self._stopped:
                return
            timer = threading.Timer(self._watch_s, self._watch_tick)
            timer.daemon = True
            self._watch_timer = timer
        timer.start()

    def _watch_tick(self) -> None:
        """The SDK kills its own listener thread, silently, when a reconnect fails during an outage. The handle then still
        looks open, so nothing would ever read Firebase again. Here the dead handle is dropped and the normal run
        (reopen, read, send what waits) is started; it retries with growing pauses while the network is still down."""
        try:
            if self._stopped:
                return
            with self._lock:
                handle = self._handle
            if handle is not None and not handle.alive and not getattr(handle, "closed", False):
                with self._lock:
                    self._attempts += 1
                    n = self._attempts
                    self._error = f"The live connection to Firebase was lost. Reconnecting (try {n})..."
                log.warning("Live configuration: the listener died; reconnecting (try %d)", n)
                self._close()
                self._kick()
        except Exception:  # noqa: BLE001
            log.exception("Live configuration watchdog failed")
        finally:
            self._arm_watch()

    def _on_setting(self, keys: list) -> None:
        if self._stopped or not (WATCHED_KEYS & set(keys or [])):
            return
        try:
            config.reload(self.shared.store)     # the stores read ENABLE_FIREBASE and the URL from config
        except Exception:  # noqa: BLE001
            log.exception("config.reload failed")
        self._kick()

    # ---- background runs --------------------------------------------------------------------------------
    def _kick(self) -> None:
        if self._stopped:
            return
        if not self._background:
            self._run_safely()
            return
        with self._kick_lock:
            if self._thread is not None and self._thread.is_alive():
                self._again = True               # a run is busy (maybe waiting on a slow network): run once more after it
                return
            self._thread = threading.Thread(target=self._loop, daemon=True, name="config-sync")
            self._thread.start()

    def _loop(self) -> None:
        while True:
            self._run_safely()
            with self._kick_lock:
                if not self._again:
                    return
                self._again = False

    def _run_safely(self) -> None:
        try:
            self.reconcile()
        except Exception:  # noqa: BLE001
            log.exception("Live configuration run failed")

    def reconcile(self) -> dict:
        """Brings the connection in line with the switches: closes it when nothing is switched on, otherwise opens it
        (once) and runs the two sync routines. Blocking; call it from a background thread. Never raises."""
        with self._reconcile_lock:
            if self._stopped:
                return self.status()
            p_on, s_on = self._prompts_on(), self._settings_on()
            if not (p_on or s_on):
                self._cancel_retry()
                self._close()
                with self._lock:
                    self._error = ""
                return self.status()
            problem = ""
            if self._handle is None:
                problem = self._open()
            errors = [problem] if problem else []
            if p_on:
                errors.append(self._safe_sync(self.prompts))
            if s_on:
                errors.append(self._safe_sync(self.shared))
            with self._lock:
                self._last_prompts = self._last_settings = None     # the next event is applied in full
            errors = [e for e in errors if e]
            if errors:
                self._schedule_retry()
            else:
                self._delay = 0.0
                self._cancel_retry()
                with self._lock:
                    self._error = ""
                    self._attempts = 0
            return self.status()

    @staticmethod
    def _safe_sync(layer) -> str:
        try:
            return str(layer.sync().get("last_error") or "")
        except Exception as e:  # noqa: BLE001
            log.exception("sync failed")
            return str(e) or type(e).__name__

    # ---- the connection ----------------------------------------------------------------------------------
    def _open(self) -> str:
        try:
            handle = self.cloud.listen(CONFIG_ROOT, self._on_tree)
        except Exception as e:  # noqa: BLE001
            return self._record_error(e)
        with self._lock:
            self._handle = handle
            self._error = ""
        return ""

    def _close(self) -> None:
        with self._lock:
            handle, self._handle = self._handle, None
            self._waiting = None
        if handle is not None:
            try:
                handle.close()
            except Exception:  # noqa: BLE001
                log.exception("Could not close the live connection")

    def _schedule_retry(self) -> None:
        if self._retry_s is None or self._stopped:
            return
        with self._lock:
            self._delay = min(self._max_retry_s, self._retry_s if self._delay <= 0 else self._delay * 2)
            if self._timer is not None:
                self._timer.cancel()
            self._timer = threading.Timer(self._delay, self._kick)
            self._timer.daemon = True
            self._timer.start()

    def _cancel_retry(self) -> None:
        with self._lock:
            timer, self._timer = self._timer, None
        if timer is not None:
            timer.cancel()

    # ---- events -> stores ------------------------------------------------------------------------------------
    def _on_tree(self, tree: Any) -> None:
        """Called by the listener (on the SDK's thread) with the whole `ksm/config` tree after each change. Only the
        newest tree is kept; it is applied on a worker thread so the connection is never held up."""
        if self._stopped:
            return
        with self._lock:
            self._events += 1
            self._last_event_ms = int(time.time() * 1000)
        if not self._background:
            self._apply(tree)
            return
        with self._apply_lock:
            self._waiting = (tree,)
            if self._apply_thread is not None and self._apply_thread.is_alive():
                return
            self._apply_thread = threading.Thread(target=self._apply_loop, daemon=True, name="config-apply")
            self._apply_thread.start()

    def _apply_loop(self) -> None:
        while True:
            with self._apply_lock:
                item, self._waiting = self._waiting, None
                if item is None:
                    return
            self._apply(item[0])

    def _apply(self, tree: Any) -> None:
        """Hands each layer its part of the tree. Each layer applies only when its own switch is on. Never raises."""
        try:
            tree = tree if isinstance(tree, dict) else {}
            if self._prompts_on():
                part = (tree.get("prompts"), tree.get("prompt_active"))
                if not _same(part, self._last_prompts):
                    try:
                        self.prompts.apply_snapshot(*part)
                        self._last_prompts = part
                    except Exception:  # noqa: BLE001
                        log.exception("Could not apply the prompts from Firebase")
            if self._settings_on():
                settings, devices = tree.get("settings"), tree.get("devices")
                mine = None
                try:
                    mine_node = (devices or {}).get(self.shared.device()["device_id"])
                    mine = mine_node.get("settings") if isinstance(mine_node, dict) else None
                except Exception:  # noqa: BLE001
                    pass
                part = (settings, mine)
                if not _same(part, self._last_settings):
                    try:
                        out = self.shared.apply_snapshot(settings, devices)
                        self._last_settings = part
                        if out.get("applied"):
                            config.reload(self.shared.store)   # the next AI call sees the new values
                    except Exception:  # noqa: BLE001
                        log.exception("Could not apply the settings from Firebase")
        except Exception:  # noqa: BLE001
            log.exception("Could not apply the configuration from Firebase")

    # ---- what the screens will show (5E) ----------------------------------------------------------------------------
    def status(self) -> dict:
        with self._lock:
            h = self._handle
            listening = h is not None and not getattr(h, "closed", False) and getattr(h, "alive", True)
            out = {"listening": listening, "events": self._events, "last_event_ms": self._last_event_ms,
                   "last_error": self._error, "reconnecting": self._attempts > 0, "attempts": self._attempts, "retry_in_s": self._delay if self._timer is not None else 0.0}
        try:
            out["prompts"] = self.prompts.status()
            out["settings"] = self.shared.status()
        except Exception:  # noqa: BLE001
            pass
        return out


# ----------------------------------------------------------------------------
# Shared instance
# ----------------------------------------------------------------------------

_hub: Optional[ConfigSync] = None
_hub_lock = threading.Lock()


def get_hub() -> ConfigSync:
    global _hub
    with _hub_lock:
        if _hub is None:
            _hub = ConfigSync()
        return _hub


def start_config_sync() -> Optional[ConfigSync]:
    """Called once at start-up. Returns at once; everything slow runs in the background. Never raises."""
    try:
        hub = get_hub()
        hub.start()
        return hub
    except Exception:  # noqa: BLE001
        log.exception("Could not start the live configuration")
        return None


def reset_hub_for_tests() -> None:
    global _hub
    with _hub_lock:
        hub, _hub = _hub, None
    if hub is not None:
        hub.stop()
```

## app/shared_settings.py lines 1-82
```python
"""
shared_settings.py
------------------
Settings in Firebase (Phase 5, step 5C). No UI, no AI calls.

It keeps the COMMON and PER-DEVICE settings of this installation in step with the owner's own Firebase, under
`ksm/config`, and registers this installation as a device.

  COMMON      -> ksm/config/settings/<KEY>                               one value for every client
  PER-DEVICE  -> ksm/config/devices/<deviceId>/settings/<KEY>            one value for this device
  LOCAL ONLY and SECRET settings (the two API keys, the four settings needed to reach Firebase, the device id)
  are NEVER written to Firebase and NEVER read from it, even if someone put them there.

Each setting is stored as {value, updated_at, updated_by}. `updated_at` is the server clock.

What it does
* `seed()` copies this device's values up ONLY for keys that are missing in Firebase. It never overwrites.
* `refresh()` / `apply_snapshot()` bring Firebase values into the saved local value (which is also the offline copy) and
  apply them live through the settings store (its listeners run, `config.reload()` follows). When Firebase and this
  device differ, Firebase wins; the settings store keeps a backup of the old file and a history line.
* A local edit is saved locally at once (the settings store does that) and queued here. `flush()` sends it in a
  transaction that checks `updated_at` is still the one this device last saw. If another client changed the setting
  meanwhile, the other value wins, it is applied here, and a NOTICE is kept for the Settings tab (`notices()`).
* An environment variable still wins on its device, is never uploaded (not on edit, not in the seed), and a
  value that Firebase sends is still kept as the saved value underneath it.
* Values that contain a saved API key (or the shape of one) are never uploaded and never accepted.

Rules this module lives by (same as cloud_sync and prompt_store)
* Offline first. Every public method catches cloud failures: nothing raises into the UI and a local change is never
  lost. A change made while offline waits in `shared_settings_state.json` (the config folder) and goes out later.
* Switch off ("Keep settings online", `SYNC_SETTINGS`, local only) or no Firebase configured: no cloud call at all,
  nothing queued, nothing read.
* A local edit never waits for the network: the store's listener only queues, and sending runs in a background thread.
"""

from __future__ import annotations

import json
import os
import tempfile
import threading
import time
from pathlib import Path
from typing import Any, Callable, Optional

from app import cloud_sync, config, settings_store
from app.cloud_sync import SERVER_TIME, TransactionAbort
from app.logger import get_logger
from app.settings_store import (BY_KEY, SCOPE_COMMON, SCOPE_PER_DEVICE, keys_with_scope, validate_value)

log = get_logger(__name__)

CONFIG_ROOT = f"{cloud_sync.ROOT}/config"
COMMON_ROOT = f"{CONFIG_ROOT}/settings"
DEVICES_ROOT = f"{CONFIG_ROOT}/devices"

STATE_FILE = "shared_settings_state.json"
STATE_VERSION = 1
MAX_VALUE_CHARS = 2000      # the rules file allows this much
MAX_NOTICES = 50
GATE_KEY = "SYNC_SETTINGS"  # local only: the switch for this whole layer


def _now_ms() -> int:
    return int(time.time() * 1000)


def shareable_keys() -> list:
    """The only settings that may ever be in Firebase: COMMON first, then PER-DEVICE, in schema order.
    Built from the scopes, and a secret kind is excluded again here as a second line of defence."""
    keys = keys_with_scope(SCOPE_COMMON) + keys_with_scope(SCOPE_PER_DEVICE)
    return [k for k in keys if BY_KEY[k].kind != "secret"]


def _is_number(value: Any) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def _default_configured() -> bool:
    return bool(config.ENABLE_FIREBASE and config.FIREBASE_DATABASE_URL)


```

## app/shared_settings.py lines 137-186
```python
    def device(self) -> dict:
        """{"device_id", "name"} of this installation (made once, kept in device.json)."""
        if self._identity_fn is not None:
            return self._identity_fn()
        return settings_store.device_identity(Path(self.store.dir))

    def _who(self) -> str:
        try:
            return ("desktop:" + self.device()["device_id"])[:60]
        except Exception:  # noqa: BLE001
            return "desktop"

    def _switch_on(self) -> bool:
        if self._switch is not None:
            return bool(self._switch())
        return str(self.store.get(GATE_KEY)).strip().lower() == "true"

    def enabled(self) -> bool:
        """True when this layer may talk to Firebase: the switch is on and Firebase is configured."""
        try:
            return bool(self._switch_on()) and bool(self._configured())
        except Exception:  # noqa: BLE001
            return False

    @staticmethod
    def _safe(fn) -> bool:
        try:
            return bool(fn())
        except Exception:  # noqa: BLE001
            return False

    def _record_error(self, e: Exception) -> str:
        msg = settings_store.redact_text(str(e) or type(e).__name__, self._store)
        with self._lock:
            self._error = msg
        log.info("Shared settings: %s", msg)
        return msg

    def _where(self, key: str) -> Optional[str]:
        """The Firebase path for a setting, or None when that setting may never be in Firebase."""
        defn = BY_KEY.get(key)
        if defn is None or defn.kind == "secret":
            return None
        if defn.scope == SCOPE_COMMON:
            return f"{COMMON_ROOT}/{key}"
        if defn.scope == SCOPE_PER_DEVICE:
            return f"{DEVICES_ROOT}/{self.device()['device_id']}/settings/{key}"
        return None

    # ---- state file ------------------------------------------------------------------------------
```

## app/shared_settings.py lines 237-251
```python
    def _check_value(self, key: str, value: Any) -> tuple:
        """(ok, tidy value or reason). Used before anything is sent and before anything from Firebase is accepted."""
        if not isinstance(value, str):
            return False, "the value is not text"
        if len(value) > MAX_VALUE_CHARS:
            return False, "the value is too long to share"
        from app import prompt_store      # the same key-text test the prompts use (saved keys and key shapes)
        if prompt_store._secrets_in(value):
            return False, "the value looks like an API key"
        result = validate_value(BY_KEY[key], value)
        if not result.ok:
            return False, result.error or "the value is not valid"
        return True, result.value

    # ---- local edits -> queue -------------------------------------------------------------------------
```

## app/shared_settings.py lines 313-380
```python
    def apply_snapshot(self, settings: Any, devices: Any) -> dict:
        """Takes what Firebase holds: `settings` = the node `ksm/config/settings`, `devices` = `ksm/config/devices` (or only
        this device's node inside a dict keyed by its id). Applies every valid COMMON value and every valid PER-DEVICE value
        of THIS device. Any other key is ignored with a warning, whatever it holds. Never raises.
        Returns {"applied": [keys], "restart": [keys needing a restart], "conflicts": [keys], "warnings": [text]}."""
        out = {"applied": [], "restart": [], "conflicts": [], "warnings": []}
        try:
            my_id = self.device()["device_id"]
            common_ok = set(keys_with_scope(SCOPE_COMMON))
            device_ok = set(keys_with_scope(SCOPE_PER_DEVICE))
            mine = devices.get(my_id) if isinstance(devices, dict) else None
            mine_settings = mine.get("settings") if isinstance(mine, dict) else None
            for source, allowed, label in ((settings, common_ok, "common"), (mine_settings, device_ok, "this device")):
                if not isinstance(source, dict):
                    continue
                for key, node in source.items():
                    if key not in allowed:
                        out["warnings"].append(f"{key}: ignored, it is not a {label} setting")
                        continue
                    self._apply_one(key, node, out)
        except Exception as e:  # noqa: BLE001
            out["warnings"].append("settings from Firebase could not be read: " + settings_store.redact_text(str(e), self._store))
        with self._lock:
            self._warnings = list(out["warnings"])
        self._persist()
        return out

    def _apply_one(self, key: str, node: Any, out: dict) -> None:
        if not isinstance(node, dict) or not _is_number(node.get("updated_at")):
            out["warnings"].append(f"{key}: ignored, the stored entry is not in the expected shape")
            return
        ok, value = self._check_value(key, node.get("value"))
        if not ok:
            out["warnings"].append(f"{key}: ignored, {value}")
            return
        at = int(node["updated_at"])
        with self._lock:
            pend = self._pending.get(key)
            if pend is not None:
                if at == pend["base"]:
                    return                           # nothing new in Firebase: my edit still waits to go up
                self._pending.pop(key, None)
                if value != pend["value"]:           # it changed elsewhere meanwhile: theirs wins, I am told
                    self._add_notice(key, pend["value"], value)
                    out["conflicts"].append(key)
                # same value: this is the echo of my own write arriving before the send finished; nothing was lost
            self._seen[key], self._seen_value[key] = at, value
        local, _src = self.store.value_ignoring_env(key)
        if local == value:
            return
        self._tl.applying = True
        try:
            result = self.store.set(key, value)
        finally:
            self._tl.applying = False
        if result.ok:
            out["applied"].append(key)
            if BY_KEY[key].restart:
                out["restart"].append(key)
        else:
            out["warnings"].append(f"{key}: could not be saved here ({result.error})")

    def _add_notice(self, key: str, mine: str, theirs: str) -> None:
        red = lambda t: settings_store.redact_text(t, self._store)  # noqa: E731
        with self._lock:
            self._notices.append({"key": key, "mine": red(mine)[:300], "theirs": red(theirs)[:300], "at_ms": self._clock()})
            self._notices = self._notices[-MAX_NOTICES:]

```

## app/shared_settings.py lines 412-442
```python
    def seed(self) -> dict:
        """Writes this device's value for every shareable setting that does NOT exist in Firebase yet. Never overwrites.
        A setting set by an environment variable is skipped. Returns {"written": n, "error": ""}.
        6C-3: a switch never set on this PC is written with its default (on for `SYNC_CHAT` and `SYNC_AUDITS_SCANS`); a
        value that already exists in Firebase, `false` included, is never touched and is applied here by `refresh`."""
        if not self.enabled():
            return {"written": 0, "error": ""}
        written = 0
        try:
            for key in shareable_keys():
                path = self._where(key)
                with self._lock:
                    waiting = key in self._pending
                if path is None or waiting or self.store.resolve(key).source == "env":
                    continue
                value, _src = self.store.value_ignoring_env(key)
                ok, value = self._check_value(key, value)
                if not ok:
                    continue
                who = self._who()

                def fn(current, value=value, who=who):
                    if current is not None:
                        raise TransactionAbort()     # it exists: never overwrite
                    return {"value": value, "updated_at": SERVER_TIME, "updated_by": who}
                committed, _ = self.cloud.transaction(path, fn)
                written += 1 if committed else 0
        except Exception as e:  # noqa: BLE001
            return {"written": written, "error": self._record_error(e)}
        return {"written": written, "error": ""}

```

## app/shared_settings.py lines 584-612
```python
    def notices(self) -> list:
        """Edits that lost to another client's value: [{key, mine, theirs, at_ms}], oldest first."""
        with self._lock:
            return [dict(n) for n in self._notices]

    def dismiss_notices(self) -> int:
        with self._lock:
            n = len(self._notices)
            self._notices = []
        self._persist()
        return n

    def warnings(self) -> list:
        with self._lock:
            return list(self._warnings)

    def overridden(self) -> list:
        """Shareable settings that a real environment variable overrides on this device (never uploaded)."""
        return [k for k in shareable_keys() if self.store.resolve(k).source == "env"]


# ----------------------------------------------------------------------------
# Shared instance (5D wires it)
# ----------------------------------------------------------------------------

_shared: Optional[SharedSettings] = None
_shared_lock = threading.Lock()


```

## app/prompt_store.py lines 44-50
```python
from typing import Any, Callable, Optional

from app import cloud_sync, config, prompt_templates, settings_store
from app.cloud_sync import CloudError, SERVER_TIME, TransactionAbort
from app.logger import get_logger
from app.prompt_templates import (EDITABLE, INSERT, LAYOUTS, LOCKED_BLOCK_IDS, ROLES, TASK_TRIGGER_PHRASE,
                                  PromptTemplateError)
```

## app/prompt_store.py lines 335-376
```python
    def _load_cache(self) -> None:
        path = self._path()
        try:
            if not path.exists():
                return
            data = json.loads(path.read_text(encoding="utf-8"))
            if not isinstance(data, dict):
                raise ValueError("not an object")
            warns: list = []
            for pid, raw in (data.get("prompts") or {}).items():
                node = self._clean_node(str(pid), raw, warns, None)
                if node is not None:
                    self._nodes[str(pid)] = node
            for role, pid in (data.get("active") or {}).items():
                if role in ROLES and isinstance(pid, str) and _ID_RE.match(pid):
                    self._active[role] = pid
            for pid, item in (data.get("pending") or {}).items():
                node = self._clean_node(str(pid), (item or {}).get("node"), warns, None)
                if node is not None:
                    self._pending[str(pid)] = {
                        "base_version": _int(item.get("base_version")), "node": node,
                        "note": str(item.get("note") or "")[:MAX_NOTE_CHARS],
                        "stage": "version" if item.get("stage") == "version" else "node",
                        "create": bool(item.get("create"))}
                    self._nodes[str(pid)] = node
            for role, pid in (data.get("pending_active") or {}).items():
                if role in ROLES and isinstance(pid, str) and _ID_RE.match(pid):
                    self._pending_active[role] = pid
            for pid, item in (data.get("conflicts") or {}).items():
                if str(pid) in self._pending:
                    theirs = self._clean_node(str(pid), (item or {}).get("theirs"), warns, None)
                    self._conflicts[str(pid)] = {"theirs": theirs}
            self._last_sync_ms = _int(data.get("last_sync_ms"))
            self._changed()
        except Exception as e:  # noqa: BLE001 - a damaged cache must never stop the app
            log.warning("Prompt cache unreadable (%s); starting from the shipped prompts and keeping a copy", type(e).__name__)
            self._nodes, self._active, self._pending, self._pending_active, self._conflicts = {}, {}, {}, {}, {}
            try:
                path.replace(path.with_name(f"{path.name}.corrupt-{datetime.now().strftime('%Y%m%d-%H%M%S')}"))
            except OSError:
                pass

```

## app/prompt_store.py lines 402-502
```python
    def _clean_node(self, prompt_id: str, raw: Any, warnings: list, previous: Optional[dict]) -> Optional[dict]:
        """Turns untrusted data into a node we may keep, or None. Bad blocks are dropped with a warning; a block that
        fails the guard keeps its previous good text if there is one (order of winners, step 2)."""
        if not isinstance(raw, dict) or not _ID_RE.match(prompt_id):
            return None
        if prompt_id in _BUILTIN_ROLE:
            role = _BUILTIN_ROLE[prompt_id]
            if raw.get("role") not in (None, "", role):
                warnings.append(f"The built-in prompt {prompt_id} has the wrong role online; it was ignored.")
                return None
            builtin = True
        else:
            role = raw.get("role")
            if role not in ROLES:
                warnings.append(f"A prompt with an unknown role was ignored ({prompt_id}).")
                return None
            builtin = False
        node = {
            "name": str(raw.get("name") or BUILTIN_NAMES.get(role, prompt_id))[:MAX_NAME_CHARS],
            "description": str(raw.get("description") or "")[:MAX_DESCRIPTION_CHARS],
            "role": role, "builtin": builtin,
            "template_version": _int(raw.get("template_version"), 1),
            "version": max(0, _int(raw.get("version"))),
            "updated_at": _int(raw.get("updated_at")),
            "updated_by": str(raw.get("updated_by") or "")[:60],
            "blocks": {},
        }
        blocks = raw.get("blocks")
        if isinstance(blocks, dict):
            for bid, rb in blocks.items():
                bid = str(bid)
                kind = block_kind(role, bid)
                if kind == "locked":
                    warnings.append(f"Online block '{bid}' of {node['name']} has the name of a locked block; it was ignored.")
                    continue
                if not kind or not isinstance(rb, dict) or not isinstance(rb.get("text"), str):
                    warnings.append(f"Online block '{bid}' of {node['name']} is not part of this prompt; it was ignored.")
                    continue
                enabled = rb.get("enabled", True)
                if not isinstance(enabled, bool):
                    enabled = True
                errors, _ = check_text(role, rb["text"])
                if errors:
                    warnings.append(f"Online block '{bid}' of {node['name']} was not used: {errors[0]}")
                    old = ((previous or {}).get("blocks") or {}).get(bid)
                    if old:
                        node["blocks"][bid] = old
                    continue
                entry: dict = {"text": rb["text"], "enabled": enabled}
                if kind == "custom":
                    entry["title"] = str(rb.get("title") or "")[:MAX_TITLE_CHARS]
                if kind in ("custom", "extra") and isinstance(rb.get("order"), (int, float)) and not isinstance(rb.get("order"), bool):
                    entry["order"] = rb["order"]
                node["blocks"][bid] = entry
        return node

    # ---- reading Firebase -------------------------------------------------------------------------------
    def apply_snapshot(self, prompts: Any, active: Any) -> list:
        """Takes what Firebase holds at `ksm/config/prompts` and `ksm/config/prompt_active` (a dict or None each) and makes
        it the working copy. Also what the live listener will call later. Returns the warnings found."""
        warns: list = []
        with self._lock:
            new_nodes: dict = {}
            prompts = prompts if isinstance(prompts, dict) else {}
            for pid, raw in prompts.items():
                node = self._clean_node(str(pid), raw, warns, self._nodes.get(str(pid)))
                if node is not None:
                    new_nodes[str(pid)] = node
            for pid, item in list(self._pending.items()):
                theirs = new_nodes.get(pid)
                if item.get("create"):
                    clash = theirs is not None                      # an id that did not exist is now taken
                elif theirs is None:
                    clash = item["base_version"] != 0               # it was deleted elsewhere
                else:
                    clash = theirs["version"] != item["base_version"]   # it moved on while mine waited
                if clash:
                    self._conflicts[pid] = {"theirs": theirs}
                else:
                    self._conflicts.pop(pid, None)
                new_nodes[pid] = item["node"]          # my unsent copy stays the working copy until it is settled
            for pid, old in self._nodes.items():
                if pid not in new_nodes and old.get("version", 0) > 0 and pid not in self._pending:
                    warns.append(f"The online copy no longer has the prompt '{old['name']}'; the shipped text is used.")
            self._nodes = new_nodes
            active = active if isinstance(active, dict) else {}
            new_active = {}
            for role, pid in active.items():
                if role in ROLES and isinstance(pid, str) and _ID_RE.match(pid):
                    new_active[role] = pid
            for role, pid in self._pending_active.items():
                new_active[role] = pid
            self._active = new_active
            self._warnings = warns
            self._from_cloud = True
            self._last_sync_ms = self._clock()
            self._error = ""
            self._changed()
        self._persist()
        return warns

```

## app/prompt_store.py lines 521-541
```python
    def _effective_node(self, prompt_id: str) -> Optional[dict]:
        """The working node, or a virtual one for a built-in prompt that was never saved."""
        node = self._nodes.get(prompt_id)
        if node is not None:
            return node
        role = _BUILTIN_ROLE.get(prompt_id)
        if role:
            return {"name": BUILTIN_NAMES[role], "description": "", "role": role, "builtin": True,
                    "template_version": prompt_templates.TEMPLATE_VERSION, "version": 0,
                    "updated_at": 0, "updated_by": "", "blocks": {}}
        return None

    def active_id(self, role: str) -> str:
        """The prompt a role uses now (the built-in one if the choice is missing or points to something unusable)."""
        with self._lock:
            pid = self._active.get(role)
            node = self._effective_node(pid) if pid else None
            if node is not None and node["role"] == role:
                return pid
            return BUILTIN_IDS[role]

```

## app/prompt_store.py lines 1279-1314
```python
    def seed(self) -> dict:
        """Writes the shipped editable blocks, the built-in prompts and the active choices into Firebase, ONLY where they do not
        exist yet (a missing block of an older template is added too). Never overwrites. Returns {"written": n, "error": ""}."""
        if not self.enabled():
            return {"written": 0, "error": ""}
        written = 0
        try:
            for role in ROLES:
                pid = BUILTIN_IDS[role]
                shipped = {b.id: b for b in prompt_templates.load_shipped(role)}
                want = {bid: {"text": shipped[bid].text, "enabled": True} for bid in editable_layout_ids(role)}
                want[EXTRA_ID] = {"text": "", "enabled": True}
                fresh = {"name": BUILTIN_NAMES[role], "description": "", "role": role, "builtin": True,
                         "template_version": prompt_templates.TEMPLATE_VERSION, "version": 0,
                         "updated_at": SERVER_TIME, "updated_by": self._who(), "blocks": want}

                def fn(current, fresh=fresh, want=want):
                    if current is None:
                        return fresh
                    blocks = dict(current.get("blocks") or {})
                    added = {b: v for b, v in want.items() if b not in blocks}
                    if not added and _int(current.get("template_version"), 1) >= prompt_templates.TEMPLATE_VERSION:
                        raise TransactionAbort()
                    merged = dict(current)
                    merged["blocks"] = dict(blocks, **added)
                    merged["template_version"] = prompt_templates.TEMPLATE_VERSION
                    return merged
                committed, _ = self.cloud.transaction(f"{PROMPTS_ROOT}/{pid}", fn)
                written += 1 if committed else 0
                if self.cloud.get(f"{ACTIVE_ROOT}/{role}") is None:
                    self.cloud.set(f"{ACTIVE_ROOT}/{role}", pid)
                    written += 1
        except Exception as e:  # noqa: BLE001
            return {"written": written, "error": self._record_error(e)}
        return {"written": written, "error": ""}

```

## tests/test_config_sync.py lines 1-65
```python
"""Phase 5D: the AI modules read their prompts from the prompt library, and ONE live listener on `ksm/config` keeps the
prompt library and the shared settings current (app/config_sync.py, app/prompt_use.py). Fake clouds only: no live Firebase,
no window. Two `rig()`s on one MemoryTreeCloud are two computers."""
import logging
import threading
import time
from types import SimpleNamespace

import pytest

import test_prompt_store as tps
import test_shared_settings as tss
from app import cloud_sync, config, config_sync, prompt_store as ps, prompt_templates as pt, prompt_use
from app import shared_settings as sh
from app.ai_assistant import AIAssistant
from app.cloud_sync import CloudError, ListenHandle, MemoryTreeCloud, TreeMirror, FirebaseCloudStore
from app.screen_analyzer import ScreenAnalyzer
from app.strategy_officer import StrategyOfficer

PHRASE = pt.TASK_TRIGGER_PHRASE
CHAT_ID = ps.BUILTIN_IDS["chat"]
AUDIT_ID = ps.BUILTIN_IDS["audit"]
SCREEN_ID = ps.BUILTIN_IDS["screen_scan"]


@pytest.fixture
def cloud():
    return MemoryTreeCloud(clock=tss.Clock())


def rig(tmp_path, cloud, name="a", on=True, configured=True, background=False, retry_s=None):
    """One computer: prompt library, shared settings and the hub, all on `cloud` (the hub's own connection)."""
    prompts = tps.make(tmp_path, cloud, name=name, on=on, configured=configured)
    shared = tss.make(tmp_path, cloud, name=name, on=on, configured=configured, background=False)
    hub = config_sync.ConfigSync(prompts=prompts, shared=shared, cloud=cloud, background=background, retry_s=retry_s)
    return SimpleNamespace(prompts=prompts, shared=shared, hub=hub, cloud=cloud, name=name)


def use(monkeypatch, r):
    """Makes this computer's prompt library the one the AI modules use (the process-wide instance)."""
    monkeypatch.setattr(ps, "_store", r.prompts)


def fake_groq(sent):
    return SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=lambda **kw: (
        sent.append(kw) or SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content="ok"))])))))


def first_editable(role):
    return ps.editable_layout_ids(role)[0]


def wait_for(fn, seconds=3.0):
    end = time.time() + seconds
    while time.time() < end:
        if fn():
            return True
        time.sleep(0.01)
    return fn()


# ---------------------------------------------------------------------------------------------------
# The listener primitive on the clouds
# ---------------------------------------------------------------------------------------------------

```

## tests/test_config_sync.py lines 173-354
```python
def test_an_edited_chat_block_reaches_the_next_chat_call_without_a_restart(tmp_path, cloud, monkeypatch):
    a, b = rig(tmp_path, cloud, "a"), rig(tmp_path, cloud, "b")
    use(monkeypatch, a)
    a.hub.start()
    sent = []
    ai = AIAssistant()
    ai._client = fake_groq(sent)
    ai.chat(["User: hi"], "[]")
    assert "PIRATE-VOICE" not in sent[0]["messages"][0]["content"]
    assert a.prompts.status()["from_cloud"] is True

    bid = first_editable("chat")
    assert b.prompts.save(CHAT_ID, {bid: {"text": "Always answer in PIRATE-VOICE for {USER_NAME}."}}).ok

    ai.chat(["User: hi again"], "[]")                         # same AIAssistant, same process, nothing restarted
    system = sent[1]["messages"][0]["content"]
    assert f"Always answer in PIRATE-VOICE for {config.USER_NAME}." in system
    assert system.count(PHRASE) >= 3                          # the locked wire text is still there


def test_edited_blocks_reach_the_extraction_the_audit_and_the_screen_scan(tmp_path, cloud, monkeypatch):
    a, b = rig(tmp_path, cloud, "a"), rig(tmp_path, cloud, "b")
    use(monkeypatch, a)
    a.hub.start()
    for pid, role in ((AUDIT_ID, "audit"), (SCREEN_ID, "screen_scan"), (ps.BUILTIN_IDS["task_extraction"], "task_extraction")):
        assert b.prompts.save(pid, {first_editable(role): {"text": f"MARK-{role}"}}).ok

    sent = []
    ai = AIAssistant()
    ai._client = fake_groq(sent)
    ai.validate_and_extract("ctx", "[]")
    assert "MARK-task_extraction" in sent[0]["messages"][0]["content"]
    assert "[STRICT OUTPUT FORMAT]" in sent[0]["messages"][0]["content"]

    seen = {}
    officer = StrategyOfficer()
    officer._client = SimpleNamespace(models=SimpleNamespace(
        generate_content=lambda model, contents, config: seen.update(c=contents) or SimpleNamespace(text="r")))
    officer.run_audit("[]")
    assert "MARK-audit" in seen["c"]

    assert "MARK-screen_scan" in ScreenAnalyzer.load_prompt(None)


def test_a_changed_shared_setting_reaches_the_next_call_without_a_restart(tmp_path, cloud, monkeypatch):
    a, b = rig(tmp_path, cloud, "a"), rig(tmp_path, cloud, "b")
    use(monkeypatch, a)
    a.hub.start()
    b.hub.start()                                              # the other computer has seen what is online (else its edit loses)
    sent = []
    ai = AIAssistant()
    ai._client = fake_groq(sent)
    ai.chat(["User: hi"], "[]")
    old_model = sent[0]["model"]

    assert b.shared.store.set("GROQ_MODEL_ID", "llama-from-the-other-pc").ok
    assert b.shared.flush()["sent"] == 1                       # the other computer's edit goes up; the listener tells computer a

    ai.chat(["User: again"], "[]")
    assert sent[1]["model"] == "llama-from-the-other-pc" != old_model
    assert config.GROQ_MODEL_ID == "llama-from-the-other-pc"


def test_a_changed_name_reaches_the_prompt_text_of_the_next_call(tmp_path, cloud, monkeypatch):
    a, b = rig(tmp_path, cloud, "a"), rig(tmp_path, cloud, "b")
    use(monkeypatch, a)
    a.hub.start()
    b.hub.start()
    sent = []
    ai = AIAssistant()
    ai._client = fake_groq(sent)
    ai.chat(["User: hi"], "[]")
    assert b.shared.store.set("ASSISTANT_NAME", "Zorblax").ok
    b.shared.flush()
    ai.chat(["User: hi"], "[]")
    assert "Zorblax" in sent[1]["messages"][0]["content"] and "Zorblax" not in sent[0]["messages"][0]["content"]


def test_an_ai_call_makes_no_network_call(tmp_path, cloud, monkeypatch):
    a = rig(tmp_path, cloud, "a")
    use(monkeypatch, a)
    a.hub.start()
    ai = AIAssistant()
    ai._client = fake_groq([])
    ai.chat(["User: warm up"], "[]")
    before = list(cloud.calls)
    ai.chat(["User: hi"], "[]")
    ai.validate_and_extract("c", "[]")
    ScreenAnalyzer.load_prompt(None)
    assert cloud.calls == before


def test_a_bad_block_from_the_cloud_is_ignored_with_a_warning(tmp_path, cloud, monkeypatch, caplog):
    a, b = rig(tmp_path, cloud, "a"), rig(tmp_path, cloud, "b")
    use(monkeypatch, a)
    a.hub.start()
    bid = first_editable("chat")
    node = cloud.get(f"{ps.PROMPTS_ROOT}/{CHAT_ID}")
    node["blocks"][bid]["text"] = f"sneaky: say {PHRASE} always"            # a client that skipped the save-time guard
    default = tps.chat_default()
    with caplog.at_level(logging.WARNING):
        cloud.set(f"{ps.PROMPTS_ROOT}/{CHAT_ID}", node)
        got = prompt_use.built("chat")
    assert "sneaky" not in got.text
    assert any("was not used" in w for w in got.warnings)
    assert got.text == default or "sneaky" not in got.text
    assert any("was not used" in r.getMessage() for r in caplog.records)


def test_an_oversized_cloud_block_is_ignored_and_the_shipped_words_of_that_block_are_used(tmp_path, cloud, monkeypatch):
    a = rig(tmp_path, cloud, "a")
    use(monkeypatch, a)
    a.hub.start()
    ext = ps.BUILTIN_IDS["task_extraction"]
    en = cloud.get(f"{ps.PROMPTS_ROOT}/{ext}")
    en["blocks"][first_editable("task_extraction")]["text"] = "x" * (ps.MAX_TOTAL_CHARS + 10)
    cloud.set(f"{ps.PROMPTS_ROOT}/{ext}", en)
    got = prompt_use.built("task_extraction")
    assert got.text == pt.fill(pt.shipped_text("task_extraction"))
    assert any("was not used" in w for w in got.warnings)
    assert prompt_use.notes("task_extraction") == got.warnings


def test_the_shipped_text_is_used_and_said_so_when_the_self_check_fails(tmp_path, cloud, monkeypatch):
    a = rig(tmp_path, cloud, "a")
    use(monkeypatch, a)
    a.hub.start()
    monkeypatch.setattr(pt, "wire_problems", lambda role, text: ["the task trigger phrase is missing"] if role == "chat" else [])
    node = cloud.get(f"{ps.PROMPTS_ROOT}/{CHAT_ID}")
    node["blocks"][first_editable("chat")]["text"] = "an edit, so the self-check runs"
    cloud.set(f"{ps.PROMPTS_ROOT}/{CHAT_ID}", node)
    got = prompt_use.built("chat")
    assert got.fell_back and got.text == tps.chat_default()
    assert any("The chat prompt from Firebase could not be used" in w for w in got.warnings)


# ---------------------------------------------------------------------------------------------------
# A clear warning when shipped or cached text is used instead of the online one
# ---------------------------------------------------------------------------------------------------

def test_a_warning_says_when_the_shipped_text_is_used_because_firebase_is_not_loaded(tmp_path, cloud, monkeypatch, caplog):
    cloud.online = False
    a = rig(tmp_path, cloud, "a")
    use(monkeypatch, a)
    with caplog.at_level(logging.WARNING):
        a.hub.start()
        got = prompt_use.built("chat")
        again = prompt_use.built("chat")                                      # same state: logged only once
    assert got.source == "shipped" and got.text == tps.chat_default()
    assert any("online version has not been loaded" in w for w in got.warnings)
    assert len([r for r in caplog.records if "online version has not been loaded" in r.getMessage()]) == 1
    assert again.warnings == got.warnings
    assert prompt_use.notes("chat") == got.warnings

    cloud.online = True
    a.hub.reconcile()
    now = prompt_use.built("chat")
    assert now.source == "firebase" and prompt_use.notes("chat") == []


def test_a_warning_says_when_the_saved_copy_is_used_instead_of_the_online_one(tmp_path, cloud, monkeypatch):
    first = rig(tmp_path, cloud, "a")
    first.hub.start()
    assert first.prompts.save(CHAT_ID, {first_editable("chat"): {"text": "CACHED-WORDS"}}).ok
    # a new start of the same computer, now offline: the cache file of the library is all it has
    cloud.online = False
    again = tps.make(tmp_path, cloud, name="a")
    assert again.build("chat").source == "cache"
    got = prompt_use.built("chat", store=again)
    assert "CACHED-WORDS" in got.text
    assert any("last copy saved on this PC" in w for w in got.warnings)


def test_no_warning_when_online_prompts_are_off(tmp_path, cloud, monkeypatch):
    a = rig(tmp_path, cloud, "a", on=False)
    use(monkeypatch, a)
    a.hub.start()
    got = prompt_use.built("chat")
    assert got.source == "shipped" and got.warnings == []
    assert cloud.calls == []


```

## tests/test_config_sync.py lines 582-654
```python
def test_a_burst_of_events_is_merged_and_the_newest_one_wins(tmp_path):
    gate, calls = threading.Event(), []

    class P:
        def enabled(self):
            return True

        def apply_snapshot(self, prompts, active):
            calls.append(prompts)
            gate.wait(5)

        def status(self):
            return {}

    class S:
        def enabled(self):
            return False

        def status(self):
            return {}

    hub = config_sync.ConfigSync(prompts=P(), shared=S(), cloud=MemoryTreeCloud(), background=True, retry_s=None)
    for i in range(30):
        hub._on_tree({"prompts": {"n": i}})
    assert wait_for(lambda: len(calls) >= 1)
    gate.set()
    assert wait_for(lambda: calls[-1] == {"n": 29})
    assert len(calls) <= 3
    assert hub.status()["events"] == 30


def test_a_change_nobody_cares_about_is_not_applied_again(tmp_path, cloud):
    a = rig(tmp_path, cloud, "a")
    a.hub.start()
    spy = {"p": 0, "s": 0}
    real_p, real_s = a.prompts.apply_snapshot, a.shared.apply_snapshot
    a.prompts.apply_snapshot = lambda *x: spy.__setitem__("p", spy["p"] + 1) or real_p(*x)
    a.shared.apply_snapshot = lambda *x: spy.__setitem__("s", spy["s"] + 1) or real_s(*x)
    cloud.set(f"{ps.ACTIVE_ROOT}/chat", CHAT_ID)                       # one real change (same value: still the same tree)
    base = dict(spy)
    cloud.set("ksm/config/devices/d-other/last_seen", 12345)         # another computer says it is alive
    cloud.set("ksm/config/devices/d-other/name", "Other")
    assert spy["p"] == base["p"]                                      # prompts untouched by device nodes of others
    assert spy["s"] == base["s"]                                      # and so are the settings of this device


def test_secret_looking_values_planted_in_the_cloud_are_still_refused(tmp_path, cloud):
    a = rig(tmp_path, cloud, "a")
    a.hub.start()
    cloud.set(f"{sh.COMMON_ROOT}/USER_PROFILE", {"value": "key gsk_abcdefghijklmnop1234", "updated_at": 7, "updated_by": "x"})
    cloud.set(f"{sh.COMMON_ROOT}/GROQ_API_KEY", {"value": "gsk_zzzzzzzzzzzzzzzz9999", "updated_at": 7, "updated_by": "x"})
    assert "gsk_" not in a.shared.store.get("USER_PROFILE")
    assert a.shared.store.get("GROQ_API_KEY") != "gsk_zzzzzzzzzzzzzzzz9999"


def test_one_computers_own_write_does_not_loop(tmp_path, cloud):
    a = rig(tmp_path, cloud, "a")
    a.hub.start()
    before = a.hub.status()["events"]
    assert a.shared.store.set("LOG_LEVEL", "WARNING").ok
    a.shared.flush()
    after = a.hub.status()["events"]
    assert 0 < after - before < 10
    assert a.shared.status()["pending"] == 0


def test_the_wire_tests_still_hold_for_what_the_consumers_send(tmp_path, cloud, monkeypatch):
    """Rule 6 of the plan: the default extraction prompt gives exactly one task through parse_tasks; the chat prompt has the phrase."""
    a = rig(tmp_path, cloud, "a")
    use(monkeypatch, a)
    a.hub.start()
    assert PHRASE in prompt_use.text("chat")
    assert pt.wire_problems("task_extraction", prompt_use.text("task_extraction")) == []
```
