# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A14.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/shared_settings.py lines 1-624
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


class SharedSettings:
    def __init__(self, store=None, cloud=None, state_path: Optional[Path] = None,
                 switch: Optional[Callable[[], bool]] = None,
                 configured: Optional[Callable[[], bool]] = None,
                 identity: Optional[Callable[[], dict]] = None,
                 clock: Optional[Callable[[], int]] = None,
                 background: bool = True,
                 retry_s: Optional[float] = 30.0, max_retry_s: float = 300.0):
        self._retry_s = retry_s              # first pause before re-sending after a failure; None = never retry (tests)
        self._max_retry_s = max_retry_s
        self._retry_delay = 0.0
        self._retry_timer: Optional[threading.Timer] = None
        self._store = store
        self._cloud = cloud
        self._state_path = Path(state_path) if state_path else None
        self._switch = switch
        self._configured = configured or _default_configured
        self._identity_fn = identity
        self._clock = clock or _now_ms
        self._background = background
        self._lock = threading.RLock()
        self._sync_lock = threading.Lock()
        self._kick_lock = threading.Lock()
        self._thread: Optional[threading.Thread] = None
        self._again = ""                     # "" | "flush" | "sync": work asked for while a background run was busy
        self._tl = threading.local()         # .applying is True while WE write a value into the settings store
        self._attached = False
        self._seq = 0
        self._seen: dict[str, int] = {}      # key -> updated_at of the Firebase value this device last saw
        self._seen_value: dict[str, str] = {}
        self._pending: dict[str, dict] = {}  # key -> {"value", "base", "seq"}: saved locally, not in Firebase yet
        self._notices: list[dict] = []
        self._warnings: list[str] = []
        self._last_sync_ms = 0
        self._error = ""
        self._from_cloud = False
        self._load_state()

    # ---- plumbing --------------------------------------------------------------------------------
    @property
    def store(self):
        if self._store is None:
            self._store = settings_store.get_store()
        return self._store

    @property
    def cloud(self):
        if self._cloud is None:
            self._cloud = cloud_sync.FirebaseCloudStore()
        return self._cloud

    def _path(self) -> Path:
        return self._state_path or (Path(self.store.dir) / STATE_FILE)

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
    def _load_state(self) -> None:
        try:
            path = self._path()
            if not path.exists():
                return
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError) as e:
            log.warning("Shared settings state could not be read (%s); starting clean", type(e).__name__)
            return
        if not isinstance(data, dict):
            return
        allowed = set(shareable_keys())
        seen = data.get("seen") if isinstance(data.get("seen"), dict) else {}
        seen_value = data.get("seen_value") if isinstance(data.get("seen_value"), dict) else {}
        self._seen = {k: int(v) for k, v in seen.items() if k in allowed and _is_number(v)}
        self._seen_value = {k: v for k, v in seen_value.items() if k in allowed and isinstance(v, str)}
        pending = data.get("pending") if isinstance(data.get("pending"), dict) else {}
        for k, e in pending.items():
            if k in allowed and isinstance(e, dict) and isinstance(e.get("value"), str) and _is_number(e.get("base")):
                self._seq += 1
                self._pending[k] = {"value": e["value"], "base": int(e["base"]), "seq": self._seq}
        notices = data.get("notices") if isinstance(data.get("notices"), list) else []
        self._notices = [n for n in notices if isinstance(n, dict) and n.get("key") in allowed][-MAX_NOTICES:]
        if _is_number(data.get("last_sync_ms")):
            self._last_sync_ms = int(data["last_sync_ms"])

    def _persist(self) -> None:
        with self._lock:
            payload = json.dumps({
                "version": STATE_VERSION, "seen": self._seen, "seen_value": self._seen_value,
                "pending": {k: {"value": e["value"], "base": e["base"]} for k, e in self._pending.items()},
                "notices": self._notices, "last_sync_ms": self._last_sync_ms,
            }, ensure_ascii=False)
        path = self._path()
        try:
            path.parent.mkdir(parents=True, exist_ok=True)
            fd, tmp = tempfile.mkstemp(dir=str(path.parent), prefix=".shared-settings-", suffix=".tmp")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    f.write(payload)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp, path)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)
        except OSError as e:
            log.warning("Could not save the shared settings state (%s)", type(e).__name__)

    # ---- is a value allowed to travel? -------------------------------------------------------------------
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
    def attach(self) -> None:
        """Starts watching the settings store for edits made in this app. Safe to call twice."""
        if not self._attached:
            self._attached = True
            self.store.add_listener(self._on_change)

    def _on_change(self, keys: list) -> None:
        if getattr(self._tl, "applying", False):
            return                                   # our own write of a value that came from Firebase
        try:
            if GATE_KEY in keys and self.enabled():
                self._kick("sync")                   # the owner just switched it on: catch up now
                return
            if not self.enabled():
                return                               # off: nothing queued, nothing sent
            allowed = set(shareable_keys())
            queued = [k for k in keys if k in allowed and self._queue(k)]
            if queued:
                self._persist()
                self._kick("flush")
        except Exception:  # noqa: BLE001  (a settings listener must never break the edit)
            log.exception("Shared settings listener failed")

    def _queue(self, key: str) -> bool:
        entry = self.store.resolve(key)
        if entry.source == "env":
            return False                             # an environment variable is never uploaded
        value = entry.value
        with self._lock:
            pend = self._pending.get(key)
            self._seq += 1
            if pend is not None:
                pend["value"], pend["seq"] = value, self._seq   # several offline edits: the last value, the first base
                return True
            if self._seen_value.get(key) == value:
                return False                         # same as Firebase already: nothing to send
            self._pending[key] = {"value": value, "base": self._seen.get(key, 0), "seq": self._seq}
            return True

    def _kick(self, work: str) -> None:
        """Runs `flush` or `sync` in a background thread so an edit never waits for the network."""
        if not self._background:
            return
        with self._kick_lock:
            if self._thread is not None and self._thread.is_alive():
                if self._again != "sync":
                    self._again = work
                return
            self._thread = threading.Thread(target=self._run, args=(work,), daemon=True, name="shared-settings")
            self._thread.start()

    def _run(self, work: str) -> None:
        while work:
            try:
                self.sync() if work == "sync" else self.flush()
            except Exception:  # noqa: BLE001
                log.exception("Shared settings background run failed")
            with self._kick_lock:
                work, self._again = self._again, ""

    # ---- Firebase -> local --------------------------------------------------------------------------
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

    def refresh(self) -> dict:
        """Reads this layer from Firebase and applies it. Returns the status."""
        if not self.enabled():
            return self.status()
        try:
            my_id = self.device()["device_id"]
            common = self.cloud.get(COMMON_ROOT)
            mine = self.cloud.get(f"{DEVICES_ROOT}/{my_id}")
        except Exception as e:  # noqa: BLE001
            self._record_error(e)
            return self.status()
        with self._lock:
            self._error, self._from_cloud, self._last_sync_ms = "", True, self._clock()
        self.apply_snapshot(common, {my_id: mine} if mine else {})
        return self.status()

    # ---- local -> Firebase ----------------------------------------------------------------------------
    def register(self) -> dict:
        """Writes this device's entry: name, kind and last_seen (server clock)."""
        if not self.enabled():
            return {"error": ""}
        try:
            ident = self.device()
            base = f"{DEVICES_ROOT}/{ident['device_id']}"
            self.cloud.set(f"{base}/name", ident["name"])
            self.cloud.set(f"{base}/kind", "desktop")
            self.cloud.set(f"{base}/last_seen", SERVER_TIME)
        except Exception as e:  # noqa: BLE001
            return {"error": self._record_error(e)}
        return {"error": ""}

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

    def flush(self) -> dict:
        """Sends every edit that waits. A setting that another client changed meanwhile is not sent: their value wins
        and a notice is kept. Stops at the first cloud failure (the rest stays queued). Returns {"sent", "conflicts", "error"}."""
        result = {"sent": 0, "conflicts": 0, "error": ""}
        if not self.enabled():
            return result
        with self._sync_lock:
            with self._lock:
                todo = sorted(self._pending.items())
            for key, entry in todo:
                try:
                    outcome = self._send_one(key, dict(entry))
                except Exception as e:  # noqa: BLE001
                    result["error"] = self._record_error(e)
                    break
                if outcome == "sent":
                    result["sent"] += 1
                elif outcome == "conflict":
                    result["conflicts"] += 1
            if not result["error"]:
                with self._lock:
                    self._error = ""
                    self._last_sync_ms = self._clock()
        self._persist()
        if result["error"]:
            self._schedule_retry()
        else:
            self._cancel_retry()
        return result

    def _schedule_retry(self) -> None:
        """After a failed send, tries again by itself with a growing pause (30 s, 60 s ... 300 s) until it works."""
        if self._retry_s is None or not self._background:
            return
        with self._lock:
            self._retry_delay = min(self._max_retry_s, self._retry_s if self._retry_delay <= 0 else self._retry_delay * 2)
            if self._retry_timer is not None:
                self._retry_timer.cancel()
            self._retry_timer = threading.Timer(self._retry_delay, self._kick, args=("flush",))
            self._retry_timer.daemon = True
            self._retry_timer.start()

    def _cancel_retry(self) -> None:
        with self._lock:
            timer, self._retry_timer = self._retry_timer, None
            self._retry_delay = 0.0
        if timer is not None:
            timer.cancel()

    def _drop_if_same(self, key: str, seq: int) -> None:
        with self._lock:
            cur = self._pending.get(key)
            if cur is not None and cur["seq"] == seq:
                self._pending.pop(key, None)

    def _send_one(self, key: str, entry: dict) -> str:
        path = self._where(key)
        ok, value = self._check_value(key, entry["value"])
        if path is None or not ok:
            self._drop_if_same(key, entry["seq"])    # never send it; the local value stays as it is
            with self._lock:
                self._warnings.append(f"{key}: not shared, {value if not ok else 'it may not be stored online'}")
            return "skipped"
        who, base = self._who(), entry["base"]

        def fn(current):
            if isinstance(current, dict) and _is_number(current.get("updated_at")) and int(current["updated_at"]) != base:
                raise TransactionAbort()             # changed elsewhere since this device last saw it
            return {"value": value, "updated_at": SERVER_TIME, "updated_by": who}
        committed, now = self.cloud.transaction(path, fn)
        if not committed:
            theirs = now if isinstance(now, dict) else self.cloud.get(path)
            return self._lost(key, entry, theirs)
        at = now.get("updated_at") if isinstance(now, dict) else None
        if not _is_number(at):                       # the SDK may hand back the server-clock marker, not the time
            fresh = self.cloud.get(path)
            at = fresh.get("updated_at") if isinstance(fresh, dict) else None
        with self._lock:
            if _is_number(at):
                self._seen[key] = int(at)
            else:
                self._seen[key] = 0
            self._seen_value[key] = value
            later = self._pending.get(key)
            if later is not None and later["seq"] != entry["seq"] and _is_number(at):
                later["base"] = int(at)              # edited again while this send ran: it builds on what was just written
        self._drop_if_same(key, entry["seq"])
        return "sent"

    def _lost(self, key: str, entry: dict, theirs: Any) -> str:
        """Another client's value is in Firebase and this device's edit was based on an older one."""
        if not isinstance(theirs, dict) or not _is_number(theirs.get("updated_at")):
            with self._lock:                         # damaged node: overwrite it on the next send
                cur = self._pending.get(key)
                if cur is not None:
                    cur["base"] = int(theirs.get("updated_at")) if isinstance(theirs, dict) and _is_number(theirs.get("updated_at")) else 0
            return "retry"
        ok, _v = self._check_value(key, theirs.get("value"))
        if not ok:                                   # their value is not usable: keep mine, send it over theirs next time
            with self._lock:
                cur = self._pending.get(key)
                if cur is not None:
                    cur["base"] = int(theirs["updated_at"])
            return "retry"
        out = {"applied": [], "restart": [], "conflicts": [], "warnings": []}
        self._apply_one(key, theirs, out)            # sees the pending edit with an older base: theirs wins, notice added
        return "conflict"

    def sync(self) -> dict:
        """The whole background routine: read Firebase, register this device, send what waits, seed what is missing, read
        again if anything was seeded (to learn the server times). Never raises. Returns the status."""
        if not self.enabled():
            return self.status()
        with self._sync_lock:
            if self.refresh()["last_error"]:
                return self.status()
        self.register()
        self.flush()
        with self._sync_lock:
            seeded = self.seed()
        if seeded["written"]:
            self.refresh()
        return self.status()

    # ---- what the UI will show ---------------------------------------------------------------------
    def status(self) -> dict:
        with self._lock:
            if not self._safe(self._switch_on):
                state = "off"
            elif not self._safe(self._configured):
                state = "no_firebase"
            elif self._pending:
                state = "offline" if self._error else "pending"
            elif self._error:
                state = "offline"
            else:
                state = "synced" if self._from_cloud else "starting"
            return {"state": state, "pending": len(self._pending), "pending_keys": sorted(self._pending),
                    "notices": len(self._notices), "last_sync_ms": self._last_sync_ms, "last_error": self._error,
                    "from_cloud": self._from_cloud, "warnings": list(self._warnings)}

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


def get_shared() -> SharedSettings:
    global _shared
    with _shared_lock:
        if _shared is None:
            _shared = SharedSettings()
        return _shared


def reset_shared_for_tests() -> None:
    global _shared
    with _shared_lock:
        _shared = None
```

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

## tests/test_config_scopes.py lines 1-235
```python
"""Phase 5A: every setting has one scope, the new settings exist, the device id works, and the
Firebase rules for ksm/config agree with the code (they list the same keys, locked blocks and roles)."""
import json
import re
from pathlib import Path

import pytest

from app import prompt_templates as pt
from app import settings_store as ss
from app.settings_store import (
    BY_KEY, SCHEMA, SCOPE_COMMON, SCOPE_LOCAL, SCOPE_PER_DEVICE, SCOPE_SECRET, SCOPES, FileBackend, SettingsStore,
    device_identity, keys_with_scope, validate_value,
)

RULES_PATH = Path(__file__).resolve().parent.parent / "firebase" / "database.rules.json"

# The table from ROADMAP Phase 5 / firebase/DATA_LAYOUT.md, written out. If a setting moves, change this on purpose.
EXPECTED = {
    SCOPE_COMMON: {"ASSISTANT_NAME", "USER_NAME", "USER_PROFILE", "GROQ_MODEL_ID", "GEMINI_MODEL_ID", "SCREEN_MODEL_ID",
                   "SYNC_CHAT", "SYNC_AUDITS_SCANS", "SYNC_PROMPTS", "PROMPT_VERSIONS_KEEP"},
    SCOPE_PER_DEVICE: {"SCREEN_MAX_WIDTH", "SCREEN_JPEG_QUALITY", "SCREEN_HIDE_DELAY", "DATA_FILE_NAME", "LOG_LEVEL",
                       "DEBUG_UI", "THEME"},
    SCOPE_LOCAL: {"ENABLE_FIREBASE", "FIREBASE_DATABASE_URL", "FIREBASE_SERVICE_ACCOUNT_PATH", "SYNC_SETTINGS"},
    SCOPE_SECRET: {"GROQ_API_KEY", "GEMINI_API_KEY"},
}


# 6C-2: this setting name is gone from the code but stays in database.rules.json and DATA_LAYOUT.md on purpose
# (leftover for 6H), so the rules may list it and the code may not.
RETIRED = {"SYNC_TASKS"}


def make(tmp_path):
    return SettingsStore(directory=tmp_path / "cfg", dotenv_path=None, environ={},
                         secret_backend=FileBackend(tmp_path / "cfg" / "secrets.json"))


# ------------------------------------------------------------ scopes
def test_every_setting_has_exactly_one_valid_scope():
    assert [d.key for d in SCHEMA if d.scope not in SCOPES] == []
    assert len({d.key for d in SCHEMA}) == len(SCHEMA)                  # no duplicate keys
    assert sum(len(keys_with_scope(s)) for s in SCOPES) == len(SCHEMA)


def test_scopes_match_the_plan():
    for scope, keys in EXPECTED.items():
        assert set(keys_with_scope(scope)) == keys, scope


def test_the_retired_tasks_switch_is_in_no_scope_and_not_in_the_schema():
    for keys in EXPECTED.values():
        assert not (keys & RETIRED)
    assert not (RETIRED & {d.key for d in SCHEMA})
    for scope in EXPECTED:
        assert not (set(keys_with_scope(scope)) & RETIRED)


def test_a_secret_is_always_scope_secret_and_nothing_else_is():
    assert {d.key for d in SCHEMA if d.kind == "secret"} == set(keys_with_scope(SCOPE_SECRET))


# ------------------------------------------------------------ the four new settings
def test_new_settings_have_the_agreed_defaults(tmp_path):
    st = make(tmp_path)
    assert st.resolve("SYNC_PROMPTS").value == "true"            # owner decision: on by default
    assert st.resolve("SYNC_SETTINGS").value == "true"
    assert st.resolve("PROMPT_VERSIONS_KEEP").value == "30"
    assert st.resolve("THEME").value == "scifi"


def test_new_settings_are_shown_since_5E_except_the_theme(tmp_path):
    """5E shows the two sync switches and the versions-kept number; THEME stays hidden because the theme buttons set it."""
    shown = {e["key"] for e in make(tmp_path).describe()["entries"]}
    hidden = {d.key for d in SCHEMA if d.hidden}
    assert hidden == {"THEME"}
    assert {"SYNC_PROMPTS", "SYNC_SETTINGS", "PROMPT_VERSIONS_KEEP"} <= shown
    assert not (shown & hidden)
    assert shown == {d.key for d in SCHEMA} - hidden               # every older setting is still shown
    entry = next(e for e in make(tmp_path).describe()["entries"] if e["key"] == "USER_NAME")
    assert entry["scope"] == SCOPE_COMMON


def test_versions_kept_is_a_whole_number_between_5_and_200():
    d = BY_KEY["PROMPT_VERSIONS_KEEP"]
    assert validate_value(d, "30").ok and validate_value(d, "5").ok and validate_value(d, "200").ok
    assert not validate_value(d, "4").ok and not validate_value(d, "201").ok and not validate_value(d, "many").ok


def test_theme_accepts_the_four_themes_in_any_case_and_log_level_still_works():
    d = BY_KEY["THEME"]
    for name in ("scifi", "saffron", "slate", "forest"):
        assert validate_value(d, name).value == name
    assert validate_value(d, "FOREST").value == "forest"           # canonical spelling is returned
    assert not validate_value(d, "neon").ok
    assert validate_value(BY_KEY["LOG_LEVEL"], "debug").value == "DEBUG"
    assert not validate_value(BY_KEY["LOG_LEVEL"], "loud").ok


def test_the_new_settings_save_and_read_back(tmp_path):
    st = make(tmp_path)
    st.set("PROMPT_VERSIONS_KEEP", "50")
    st.set("THEME", "slate")
    st.set("SYNC_PROMPTS", "false")
    assert st.resolve("PROMPT_VERSIONS_KEEP").value == "50"
    assert st.resolve("THEME").value == "slate"
    assert st.resolve("SYNC_PROMPTS").value == "false"


# ------------------------------------------------------------ device identity
def test_device_identity_is_made_once_and_stays_the_same(tmp_path):
    folder = tmp_path / "cfg"
    first = device_identity(folder)
    assert re.fullmatch(r"d-[0-9a-f]{8}", first["device_id"])
    assert first["name"] and len(first["name"]) <= 80
    assert (folder / ss.DEVICE_FILE).exists()
    assert device_identity(folder) == first
    assert json.loads((folder / ss.DEVICE_FILE).read_text(encoding="utf-8")) == first


def test_two_installations_get_different_ids(tmp_path):
    assert device_identity(tmp_path / "a")["device_id"] != device_identity(tmp_path / "b")["device_id"]


def test_device_identity_survives_a_damaged_file_and_keeps_a_good_id(tmp_path):
    folder = tmp_path / "cfg"
    folder.mkdir()
    (folder / ss.DEVICE_FILE).write_text("{not json", encoding="utf-8")
    fresh = device_identity(folder)
    assert re.fullmatch(r"d-[0-9a-f]{8}", fresh["device_id"])
    (folder / ss.DEVICE_FILE).write_text(json.dumps({"device_id": fresh["device_id"], "name": "  "}), encoding="utf-8")
    again = device_identity(folder)
    assert again["device_id"] == fresh["device_id"] and again["name"].strip()
    (folder / ss.DEVICE_FILE).write_text(json.dumps({"device_id": "bad id", "name": "My PC"}), encoding="utf-8")
    third = device_identity(folder)
    assert re.fullmatch(r"d-[0-9a-f]{8}", third["device_id"]) and third["name"] == "My PC"


def test_device_identity_trims_a_long_name_and_is_not_created_by_importing_the_app(tmp_path):
    folder = tmp_path / "cfg"
    folder.mkdir()
    (folder / ss.DEVICE_FILE).write_text(json.dumps({"device_id": "d-0a0b0c0d", "name": "x" * 200}), encoding="utf-8")
    assert len(device_identity(folder)["name"]) == 80
    assert not (tmp_path / "other" / ss.DEVICE_FILE).exists()


# ------------------------------------------------------------ the Firebase rules agree with the code
@pytest.fixture(scope="module")
def rules():
    return json.loads(RULES_PATH.read_text(encoding="utf-8"))["rules"]


@pytest.fixture(scope="module")
def rules_text():
    return RULES_PATH.read_text(encoding="utf-8")


def _alternatives(validate: str) -> set:
    """The names inside the first matches(/^(a|b|c)$/) of a rule."""
    m = re.search(r"matches\(/\^\(([^)]*)\)\$/\)", validate)
    assert m, validate
    return set(m.group(1).split("|"))


def test_rules_keep_the_owner_check_and_the_old_rules(rules):
    """6A: the owner id is now in the file (owner decision 2026-11-01); writes are granted per branch, not on all of ksm."""
    uid = "xrjnpc7fcCNxCKzqwdwXze94ds02"
    assert rules[".read"] is False and rules[".write"] is False
    ksm = rules["ksm"]
    assert uid in ksm[".read"] and ".write" not in ksm      # no blanket write on ksm: every branch grants its own
    for branch in ("tasks", "audits", "scans", "chats", "meta", "config", "config_versions"):
        assert branch in ksm
    assert uid in ksm["tasks"]["$id"][".write"]
    assert "updated_at" in ksm["tasks"]["$id"][".validate"]
    for old in ("incoming_tasks", "ai_responses"):
        assert uid in rules[old][".write"]


def test_rules_allow_exactly_the_common_and_per_device_setting_names(rules):
    cfg = rules["ksm"]["config"]
    assert _alternatives(cfg["settings"]["$key"][".validate"]) == EXPECTED[SCOPE_COMMON] | RETIRED
    device_rules = cfg["devices"]["$deviceId"]["settings"]["$key"]
    assert _alternatives(device_rules[".validate"]) == EXPECTED[SCOPE_PER_DEVICE]


def test_no_secret_or_local_only_setting_appears_anywhere_in_the_rules(rules_text):
    for key in EXPECTED[SCOPE_SECRET] | EXPECTED[SCOPE_LOCAL]:
        assert key not in rules_text, key


def test_rules_refuse_unknown_children_in_config(rules):
    cfg = rules["ksm"]["config"]
    assert cfg["$other"][".validate"] is False
    assert cfg["settings"]["$key"]["$other"][".validate"] is False
    assert cfg["devices"]["$deviceId"]["$other"][".validate"] is False
    assert cfg["prompts"]["$promptId"]["$other"][".validate"] is False
    assert cfg["prompts"]["$promptId"]["blocks"]["$blockId"]["$other"][".validate"] is False


def test_rules_refuse_locked_block_ids_and_list_the_same_roles_as_the_code(rules):
    cfg = rules["ksm"]["config"]
    live = cfg["prompts"]["$promptId"]["blocks"]["$blockId"][".validate"]
    stored = rules["ksm"]["config_versions"]["prompts"]["$promptId"]["$n"]["blocks"]["$blockId"][".validate"]
    for text in (live, stored):
        m = re.search(r"!\$blockId\.matches\(/\^\(([^)]*)\)\$/\)", text)
        assert m and set(m.group(1).split("|")) == set(pt.LOCKED_BLOCK_IDS)
    assert _alternatives(cfg["prompt_active"]["$role"][".validate"]) == set(pt.ROLES)
    assert _alternatives(cfg["prompts"]["$promptId"]["role"][".validate"]) == set(pt.ROLES)


def _pattern(validate: str, variable: str) -> "re.Pattern":
    m = re.search(r"\$" + variable + r"\.matches\(/(\^.*?\$)/\)", validate)
    assert m, (variable, validate)
    return re.compile(m.group(1))


def test_the_id_patterns_in_the_rules_accept_and_refuse_the_right_names(rules):
    cfg = rules["ksm"]["config"]
    device = _pattern(cfg["devices"]["$deviceId"][".validate"], "deviceId")
    assert device.match("d-1a2b3c4d") and not device.match("d-1A2B3C4D") and not device.match("d-xyz") and not device.match("../x")
    block = cfg["prompts"]["$promptId"]["blocks"]["$blockId"][".validate"]
    assert _pattern(block, "blockId").match("x-AbC_1") and not _pattern(block, "blockId").match("a b")
    locked = re.compile(r"^(" + "|".join(pt.LOCKED_BLOCK_IDS) + r")$")
    assert all(locked.match(b) for b in ("trigger_rule", "output_format")) and not locked.match("extra")
    version = _pattern(rules["ksm"]["config_versions"]["prompts"]["$promptId"]["$n"][".validate"], "n")
    assert version.match("12") and not version.match("v1") and not version.match("1234567")
    setting = re.compile(r"^(" + "|".join(EXPECTED[SCOPE_COMMON]) + r")$")
    assert setting.match("USER_NAME") and not setting.match("GROQ_API_KEY") and not setting.match("THEME")


def test_rules_size_limits_exist_on_every_text_field(rules):
    cfg = rules["ksm"]["config"]
    assert "4000" in cfg["prompts"]["$promptId"]["blocks"]["$blockId"]["text"][".validate"]
    assert "2000" in cfg["settings"]["$key"]["value"][".validate"]
    assert "4000" in rules["ksm"]["config_versions"]["prompts"]["$promptId"]["$n"]["blocks"]["$blockId"]["text"][".validate"]
```
