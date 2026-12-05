# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A19.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/gui/web_api.py lines 140-246
```python
    def get_sync_status(self) -> dict:
        """One answer for the page: state is 'synced', 'pending', 'offline' or 'off'. Never raises, never contains a key."""
        try:
            kinds: dict = {}
            engine = self._sync_engine()
            for kind, part, prefix in self._sync_parts():
                if part is None:
                    kinds[kind] = {"state": "off", "switch": False, "pending": 0, "last_error": ""}
                    continue
                try:
                    st = dict(part.status())
                except Exception:  # noqa: BLE001
                    log.exception("Could not read the %s sync status", kind)
                    st = {"state": "offline", "switch": True, "last_error": "Status unavailable."}
                if kind == "tasks":
                    pending = int(st.get("pending") or 0)
                elif kind == "records":
                    pending = (part.engine.pending_count(cloud_sync.AUDIT_ROOT + "/")
                               + part.engine.pending_count(cloud_sync.SCAN_ROOT + "/"))
                else:
                    pending = part.engine.pending_count(prefix)   # only this kind's own waiting changes
                kinds[kind] = {"state": st.get("state", "off"), "switch": bool(st.get("switch")),
                               "pending": pending,
                               "last_error": settings_store.redact_text(str(st.get("last_error") or ""))}
            active = [k for k in kinds.values() if k["switch"]]
            pending = sum(k["pending"] for k in active)
            if not active:
                state = "off"
            elif any(k["state"] in ("offline", "migration") for k in active):
                state = "offline"
            elif pending or any(k["state"] == "pending" for k in active):
                state = "pending"
            else:
                state = "synced"
            last_ms = 0
            if engine is not None:
                last_ms = int(engine.status().get("last_sync_ms") or 0)
            last = datetime.fromtimestamp(last_ms / 1000).strftime("%Y-%m-%d %H:%M:%S") if last_ms else ""
            label = {"off": "Off", "synced": "Synced", "offline": "Offline",
                     "pending": f"Pending {pending}" if pending else "Pending"}[state]
            error = next((k["last_error"] for k in active if k["last_error"]), "") if state == "offline" else ""
            return {"ok": True, "state": state, "label": label, "pending": pending,
                    "last_sync": last, "last_error": error, "kinds": kinds}
        except Exception as e:  # noqa: BLE001
            log.exception("Sync status failed")
            return {"ok": False, "state": "offline", "label": "Offline", "pending": 0, "last_sync": "",
                    "last_error": settings_store.redact_text(str(e)), "kinds": {}}

    def sync_now(self) -> dict:
        """Asks every online copy that is switched on to send what waits. Returns at once with the current status (the
        sending runs in the background; the page's timer shows the result). Never raises."""
        started = []
        try:
            for kind, part, _ in self._sync_parts():
                if part is None:
                    continue
                try:
                    if part.status().get("switch"):
                        part.sync_now()
                        started.append(kind)
                except Exception:  # noqa: BLE001
                    log.exception("Could not start the %s sync", kind)
        except Exception:  # noqa: BLE001
            log.exception("Sync now failed")
        status = self.get_sync_status()
        status["started"] = started
        if not started:
            status["message"] = "Nothing to send: every online copy switch is off."
        return status

    def export_cloud_data(self) -> dict:
        """Saves everything kept online (tasks, chats, audits, scans) as one JSON file in the config folder `exports/`.
        Keys are removed from the text. Download only; sends nothing. Never raises."""
        try:
            engine = self._sync_engine()
            if engine is None:
                return {"ok": False, "error": "The online copy is not set up. Open SETTINGS and check the Firebase settings."}
            data, error = engine.export_all()
            if error:
                return {"ok": False, "error": error}
            payload = {"schema": cloud_sync.SCHEMA_VERSION, "exported_at": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
                       **data}
            folder = settings_store.config_dir() / "exports"
            folder.mkdir(parents=True, exist_ok=True)
            path = folder / f"ksm-cloud-export-{datetime.now().strftime('%Y%m%d-%H%M%S')}.json"
            n = 1
            while path.exists():                       # two exports in one second must not overwrite each other
                path = folder / f"ksm-cloud-export-{datetime.now().strftime('%Y%m%d-%H%M%S')}-{n}.json"
                n += 1
            tmp = path.with_suffix(".tmp")
            text = settings_store.redact_text(json.dumps(payload, ensure_ascii=False, indent=2))
            tmp.write_text(text, encoding="utf-8")
            try:
                os.chmod(tmp, 0o600)                   # private data: owner only (best effort on Windows)
            except OSError:
                pass
            os.replace(tmp, path)
            counts = {k: len(v) for k, v in data.items()}
            log.info("Cloud data exported (%s)", ", ".join(f"{k}: {v}" for k, v in counts.items()))
            return {"ok": True, "path": str(path), "counts": counts}
        except OSError as e:
            log.error("Export failed: %s", type(e).__name__)
            return {"ok": False, "error": f"Could not write the export file ({type(e).__name__})."}
        except Exception as e:  # noqa: BLE001
            log.exception("Export failed")
            return {"ok": False, "error": settings_store.redact_text(str(e)) or "Export failed."}

```

## app/gui/web_api.py lines 591-606
```python
    def get_debug_log(self, since=0) -> str:
        try:
            since = max(0, int(since))
        except (TypeError, ValueError):
            since = 0
        entries, total = get_buffer().since(since)
        return json.dumps({"entries": entries, "count": total, "file": str(config.LOG_FILE)})

    def clear_debug_log(self) -> dict:
        get_buffer().clear()
        log.info("Debug log view cleared (file on disk is untouched)")
        return {"ok": True}

    def log_client(self, level, message) -> None:
        """JS errors / notes from the page land in the same log."""
        lvl = {"error": log.error, "warn": log.warning}.get(str(level), log.info)
```

## app/gui/webui/app.js lines 250-310
```python
  function showSyncChip(state, label, tip) {
    var chip = document.getElementById("ksm-syncchip");
    if (!chip) return;
    if (!SYNC_STATES.hasOwnProperty(state)) { state = "off"; }
    chip.className = "ksm-syncchip " + state;
    chip.setAttribute("data-state", state);
    chip.textContent = label || SYNC_STATES[state];
    chip.title = tip || "";
  }
  function refreshSyncChip() {
    if (!api || syncBusy || typeof api.get_sync_status !== "function") return;
    syncBusy = true;
    api.get_sync_status().then(function (st) {
      syncBusy = false;
      if (!st || typeof st !== "object") { showSyncChip("offline", "Unknown", "The sync status could not be read."); return; }
      var tip = st.state === "off" ? "Nothing is sent online: every online-copy switch is off."
        : (st.last_sync ? "Last sync: " + st.last_sync : "Not synced yet in this run.");
      if (st.last_error) tip += "\n" + st.last_error;
      showSyncChip(String(st.state || "off"), String(st.label || ""), tip);
      showSyncLast(st);
    }, function () {
      syncBusy = false;
      showSyncChip("offline", "Unknown", "The sync status could not be read.");
      showSyncLast(null);
    });
  }

  // ---- mobile sync tab: last sync time, Sync now, Export cloud data (Phase 4F-4) -------------------
  var syncLastEl = document.getElementById("ksm-sync-last");
  var syncNowBtn = document.getElementById("ksm-sync-now");
  var syncExportBtn = document.getElementById("ksm-sync-export");
  var syncMsgEl = document.getElementById("ksm-sync-msg");
  function showSyncLast(st) {
    if (!syncLastEl) return;
    var t;
    if (!st || typeof st !== "object") t = "Last sync: unknown (the status could not be read)";
    else if (st.state === "off") t = "Last sync: nothing is sent online (every online-copy switch is off)";
    else t = st.last_sync ? "Last sync: " + st.last_sync : "Last sync: not yet in this run";
    syncLastEl.textContent = t;
  }
  function setSyncMsg(text, cls) {
    if (!syncMsgEl) return;
    syncMsgEl.textContent = text || "";
    syncMsgEl.className = cls || "";
  }
  function callSafely(name) {
    // a missing method, a rejected call or an odd answer all become one error object; never throws
    try {
      if (!api || typeof api[name] !== "function") return Promise.resolve({ ok: false, error: "The app did not answer." });
      return Promise.resolve(api[name]()).then(function (r) {
        return (r && typeof r === "object") ? r : { ok: false, error: "The app gave an unexpected answer." };
      }, function () { return { ok: false, error: "The app did not answer." }; });
    } catch (e) {
      return Promise.resolve({ ok: false, error: "The app did not answer." });
    }
  }
  if (syncNowBtn) syncNowBtn.addEventListener("click", function () {
    if (syncNowBtn.disabled) return;
    syncNowBtn.disabled = true;
    setSyncMsg("Starting sync...", "busy");
    callSafely("sync_now").then(function (res) {
```

## app/gui/webui/app.js lines 529-575
```python
  function debugVisible(line) {
    var min = LEVEL_RANK[document.getElementById("ksm-debug-level").value] || 0;
    return (LEVEL_RANK[line.level] || 0) >= min;
  }
  function debugAppend(line) {
    var row = el("div", "lv-" + line.level, line.text);
    debugEl.appendChild(row);
  }
  function debugRerender() {
    debugEl.innerHTML = "";
    debugLines.filter(debugVisible).forEach(debugAppend);
    debugEl.scrollTop = debugEl.scrollHeight;
  }
  document.getElementById("ksm-debug-level").addEventListener("change", debugRerender);
  document.getElementById("ksm-debug-clear").addEventListener("click", function () {
    debugLines = [];
    debugEl.innerHTML = "";
    api && api.clear_debug_log();
  });
  function pollDebug() {
    if (!api) return;
    api.get_debug_log(debugCount).then(function (raw) {
      var d = JSON.parse(raw);
      document.getElementById("ksm-debug-file").textContent = "Log file: " + d.file;
      if (d.entries.length) {
        d.entries.forEach(function (line) {
          debugLines.push(line);
          if (debugVisible(line)) debugAppend(line);
        });
        if (debugLines.length > 3000) { debugLines = debugLines.slice(-2000); debugRerender(); }
        if (document.getElementById("ksm-debug-follow").checked) debugEl.scrollTop = debugEl.scrollHeight;
      }
      debugCount = d.count;
    });
  }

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
```

## app/logger.py lines 33-141
```python
class RedactSecretsFilter(logging.Filter):
    """Removes API keys from every log line before any handler sees it."""

    def filter(self, record: logging.LogRecord) -> bool:
        try:
            msg = record.getMessage()
            clean = settings_store.redact_text(msg)
            if record.exc_info and record.exc_info[1] is not None:
                # exception text is formatted later; fold it into the message so it is cleaned too
                import traceback
                tb = "".join(traceback.format_exception(*record.exc_info))
                clean = clean + "\n" + settings_store.redact_text(tb).rstrip()
                record.exc_info = None
                record.exc_text = None
            if clean != msg or record.args:
                record.msg, record.args = clean, ()
        except Exception:  # noqa: BLE001 - logging must never fail because of redaction
            pass
        return True


class RingBufferHandler(logging.Handler):
    """Keeps recent log lines in memory, each with an increasing index."""

    def __init__(self, capacity: int = 2000):
        super().__init__()
        self._lock_buf = threading.Lock()
        self._entries: deque = deque(maxlen=capacity)
        self._total = 0

    def emit(self, record: logging.LogRecord) -> None:
        try:
            line = self.format(record)
        except Exception:  # noqa: BLE001
            return
        with self._lock_buf:
            self._entries.append((self._total, record.levelname, line))
            self._total += 1

    def since(self, since: int = 0) -> tuple[list[dict], int]:
        with self._lock_buf:
            out = [
                {"level": lvl, "text": txt}
                for idx, lvl, txt in self._entries
                if idx >= since
            ]
            return out, self._total

    def clear(self) -> None:
        with self._lock_buf:
            self._entries.clear()
            # keep _total so pollers' cursors stay valid


_ring = RingBufferHandler()
_configured = False


def setup_logging() -> None:
    """Idempotent. Call once at startup."""
    global _configured
    if _configured:
        return
    _configured = True

    level = getattr(logging, config.LOG_LEVEL.upper(), logging.DEBUG)
    root = logging.getLogger(ROOT_NAME)
    root.setLevel(level)
    root.propagate = False
    fmt = logging.Formatter(_FORMAT, _DATEFMT)

    redact = RedactSecretsFilter()

    _ring.setFormatter(fmt)
    _ring.addFilter(redact)
    root.addHandler(_ring)

    console = logging.StreamHandler()
    console.setFormatter(fmt)
    console.addFilter(redact)
    root.addHandler(console)

    try:
        config.LOG_DIR.mkdir(parents=True, exist_ok=True)
        fh = RotatingFileHandler(
            config.LOG_FILE, maxBytes=1_000_000, backupCount=3, encoding="utf-8"
        )
        fh.setFormatter(logging.Formatter(_FORMAT))
        fh.addFilter(redact)
        root.addHandler(fh)
    except OSError as e:  # read-only folder etc. — keep going without a file
        root.warning("Could not open log file %s: %s", config.LOG_FILE, e)

    root.info("Logging started (level=%s, file=%s)", config.LOG_LEVEL, config.LOG_FILE)


def apply_log_level() -> None:
    """Applies config.LOG_LEVEL to the running app (used when the setting changes)."""
    level = getattr(logging, str(config.LOG_LEVEL).upper(), logging.DEBUG)
    logging.getLogger(ROOT_NAME).setLevel(level)


def get_logger(name: str = "") -> logging.Logger:
    short = name.replace("app.", "").replace("gui.", "") if name else ""
    return logging.getLogger(f"{ROOT_NAME}.{short}" if short else ROOT_NAME)


def get_buffer() -> RingBufferHandler:
    return _ring
```
