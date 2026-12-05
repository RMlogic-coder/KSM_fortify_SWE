# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A15.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/settings_store.py lines 576-612
```python
    def history(self, limit: int = 60) -> list[str]:
        try:
            lines = self.history_path.read_text(encoding="utf-8").splitlines()
        except OSError:
            return []
        return list(reversed(lines[-limit:]))

    # -- reading ------------------------------------------------------------------
    def _secret(self, key: str) -> str:
        try:
            return self.backend.get(key) or ""
        except Exception as e:  # noqa: BLE001
            log.warning("Could not read %s from the secret backend: %s", key, e)
            return ""

    def resolve(self, key: str) -> Entry:
        defn = BY_KEY.get(key)
        if defn is None:
            raise SettingsError(f"Unknown setting: {key}")
        with self._lock:
            env_val = self._environ.get(key)
            if env_val is not None and env_val.strip() != "":
                value, source = env_val.strip(), "env"
            elif defn.kind == "secret" and key in self._secret_names and (sv := self._secret(key)):
                value, source = sv, "store"
            elif defn.kind != "secret" and key in self._values:
                value, source = self._values[key], "store"
            elif self._dotenv.get(key, "").strip() != "":
                value, source = self._dotenv[key].strip(), "dotenv"
            else:
                value, source = defn.default, "default"
        shown = mask_secret(value) if defn.kind == "secret" else value
        return Entry(key, value, source, defn, shown)

    def get(self, key: str) -> str:
        return self.resolve(key).value

```

## app/settings_store.py lines 704-922
```python
    def import_pairs(self, pairs: dict[str, str], overwrite: bool = False, origin: str = "import") -> dict:
        """Used for .env text and for restoring a backup. Returns counts and per-key messages."""
        imported, skipped, problems = [], [], []
        changed = []
        for key, raw in pairs.items():
            if key not in BY_KEY:
                continue
            defn = BY_KEY[key]
            if raw is None or str(raw).strip() == "":
                continue
            if self.has_stored(key) and not overwrite:
                skipped.append(key)
                continue
            if defn.kind == "path" and key == "FIREBASE_SERVICE_ACCOUNT_PATH":
                # a path inside the old project is replaced by the copy in the config folder
                p = Path(str(raw)).expanduser()
                if not p.is_absolute() and self.dotenv_path:
                    p = self.dotenv_path.parent / p
                if p.exists():
                    try:
                        self.import_firebase_file(p)
                        imported.append(key)
                        continue
                    except SettingsError as e:
                        problems.append(f"{key}: {e}")
                        continue
                problems.append(f"{key}: file not found at {p}")
                continue
            result = self.set(key, raw)
            if result.ok:
                imported.append(key)
                changed.append(key)
            else:
                problems.append(f"{key}: {result.error}")
        self._audit(origin, "*", f"{len(imported)} imported, {len(skipped)} skipped, {len(problems)} problems")
        return {"imported": imported, "skipped": skipped, "problems": problems}

    @staticmethod
    def parse_env_text(text: str) -> dict[str, str]:
        from dotenv import dotenv_values
        from io import StringIO
        return {k: ("" if v is None else v) for k, v in dotenv_values(stream=StringIO(text)).items()}

    def import_env_text(self, text: str, overwrite: bool = False) -> dict:
        pairs = self.parse_env_text(text or "")
        if not any(k in BY_KEY for k in pairs):
            raise SettingsError("No KSM settings were found in that text. Expected lines like GROQ_API_KEY=...")
        return self.import_pairs(pairs, overwrite=overwrite, origin="import")

    def legacy_summary(self) -> dict:
        """What an old-style install still holds in the project folder (for the first-run offer)."""
        env_keys = [k for k, v in self._dotenv.items() if str(v).strip()
                    and not str(v).strip().lower().startswith(("your_", "your-"))]
        usable = [k for k in env_keys if not self.has_stored(k) and k != "FIREBASE_SERVICE_ACCOUNT_PATH"]
        fb_file = None
        if self.dotenv_path:
            cand = self.dotenv_path.parent / "serviceAccountKey.json"
            cur = self.firebase_current()
            if cand.exists() and not (cur and cur.get("in_store")):
                fb_file = str(cand)
        return {
            "dotenv_found": bool(self._dotenv),
            "dotenv_keys": usable,
            "firebase_file": fb_file,
            "dismissed": bool(self._meta.get("legacy_offer_dismissed")),
        }

    def dismiss_legacy_offer(self) -> None:
        with self._lock:
            self._meta["legacy_offer_dismissed"] = True
            self._save()

    def import_legacy(self) -> dict:
        """One click: bring in the project's .env and serviceAccountKey.json."""
        info = self.legacy_summary()
        pairs = {k: self._dotenv[k] for k in info["dotenv_keys"]}
        result = self.import_pairs(pairs, overwrite=False, origin="import")
        if info["firebase_file"]:
            try:
                self.import_firebase_file(Path(info["firebase_file"]))
                result["imported"].append("FIREBASE_SERVICE_ACCOUNT_PATH")
            except SettingsError as e:
                result["problems"].append(str(e))
        self.dismiss_legacy_offer()
        return result

    def export_json(self) -> str:
        """Backup: normal settings only. Secrets are never exported."""
        with self._lock:
            return json.dumps(
                {
                    "ksm_settings_backup": SETTINGS_VERSION,
                    "exported": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
                    "values": {k: v for k, v in sorted(self._values.items())},
                    "secrets_set": sorted(self._secret_names),
                    "note": "API keys are not included. Add them again after restoring.",
                },
                indent=2,
            )

    def import_json(self, text: str, overwrite: bool = True) -> dict:
        try:
            data = json.loads(text)
        except ValueError as e:
            raise SettingsError(f"That is not valid JSON ({e}).") from e
        if not isinstance(data, dict) or "ksm_settings_backup" not in data:
            raise SettingsError("That is not a KSM settings backup.")
        vals = {k: v for k, v in (data.get("values") or {}).items() if k in BY_KEY and BY_KEY[k].kind != "secret"
                and k != "FIREBASE_SERVICE_ACCOUNT_PATH"}
        return self.import_pairs(vals, overwrite=overwrite, origin="restore")

    # -- firebase service account ----------------------------------------------------------
    REQUIRED_FIREBASE_FIELDS = ("type", "project_id", "private_key", "client_email")

    @classmethod
    def check_firebase_json(cls, text: str) -> dict:
        try:
            data = json.loads(text)
        except ValueError as e:
            raise SettingsError(f"That file is not valid JSON ({e}).") from e
        if not isinstance(data, dict):
            raise SettingsError("That file is not a service account key.")
        missing = [f for f in cls.REQUIRED_FIREBASE_FIELDS if not data.get(f)]
        if missing:
            raise SettingsError("Not a service account key: missing " + ", ".join(missing) + ".")
        if data.get("type") != "service_account":
            raise SettingsError("Not a service account key (type is not 'service_account').")
        if "BEGIN PRIVATE KEY" not in str(data.get("private_key")):
            raise SettingsError("The private_key field does not look like a private key.")
        return data

    def import_firebase_text(self, text: str) -> dict:
        data = self.check_firebase_json(text)
        self.firebase_dir.mkdir(parents=True, exist_ok=True)
        dest = self.firebase_dir / "serviceAccountKey.json"
        _atomic_write(dest, json.dumps(data, indent=2), private=True, backup=True)
        self.set("FIREBASE_SERVICE_ACCOUNT_PATH", str(dest))
        self._audit("import", "FIREBASE_SERVICE_ACCOUNT_PATH", f"project {data.get('project_id')}")
        return {"project_id": data.get("project_id"), "client_email": data.get("client_email"), "path": str(dest)}

    def import_firebase_file(self, path: Path) -> dict:
        try:
            text = Path(path).read_text(encoding="utf-8")
        except OSError as e:
            raise SettingsError(f"Could not read that file ({e}).") from e
        return self.import_firebase_text(text)

    def firebase_current(self) -> Optional[dict]:
        """Non-secret facts about the imported service account, or None."""
        path = self.get("FIREBASE_SERVICE_ACCOUNT_PATH")
        p = Path(path).expanduser()
        if not p.is_absolute() and self.dotenv_path:
            p = self.dotenv_path.parent / p
        if not p.is_absolute() or not p.exists():
            return None
        try:
            data = json.loads(p.read_text(encoding="utf-8"))
            return {"project_id": data.get("project_id", ""), "client_email": data.get("client_email", ""),
                    "path": str(p), "in_store": str(p).startswith(str(self.firebase_dir))}
        except (OSError, ValueError):
            return {"project_id": "", "client_email": "", "path": str(p), "in_store": False, "unreadable": True}

    def remove_firebase_file(self) -> None:
        dest = self.firebase_dir / "serviceAccountKey.json"
        try:
            if dest.exists():
                dest.unlink()
        except OSError as e:
            raise SettingsError(f"Could not delete the file ({e}).") from e
        self.delete("FIREBASE_SERVICE_ACCOUNT_PATH")
        self._audit("delete", "FIREBASE_SERVICE_ACCOUNT_PATH", "file removed")

    # -- change notification ----------------------------------------------------------------
    def add_listener(self, fn: Callable[[list[str]], None]) -> None:
        self._listeners.append(fn)

    def _notify(self, keys: list[str]) -> None:
        for fn in list(self._listeners):
            try:
                fn(keys)
            except Exception:  # noqa: BLE001
                log.exception("Settings listener failed")

    def notify_all(self, keys: Optional[list[str]] = None) -> None:
        self._notify(keys or [d.key for d in SCHEMA])

    # -- for the UI ----------------------------------------------------------------------------
    def describe(self) -> dict:
        entries = []
        for d in SCHEMA:
            if d.hidden:
                continue
            e = self.resolve(d.key)
            entries.append({
                "key": d.key, "label": d.label, "group": d.group, "kind": d.kind,
                "value": "" if d.kind == "secret" else e.value,
                "shown": e.shown, "is_set": bool(e.value),
                "source": e.source, "stored": self.has_stored(d.key),
                "default": "" if d.kind == "secret" else d.default,
                "help": d.help, "restart": d.restart, "choices": list(d.choices),
                "link": d.link, "service": d.service, "placeholder": d.placeholder,
                "minimum": d.minimum, "maximum": d.maximum, "scope": d.scope,
                "conflict": self.stored_source_conflict(d.key) if self.has_stored(d.key) else "",
            })
        return {
            "groups": [{"id": g, "title": t, "blurb": b} for g, t, b in GROUPS],
            "entries": entries,
            "folder": str(self.dir),
            "backend": self.backend.name,
            "backend_secure": self.backend.secure,
            "load_problem": self.load_problem,
            "legacy": self.legacy_summary(),
            "firebase_file": self.firebase_current(),
        }


# ----------------------------------------------------------------------------
# Log / message redaction
# ----------------------------------------------------------------------------
```

## app/settings_store.py lines 924-946
```python
def redact_text(text, store: Optional["SettingsStore"] = None) -> str:
    """Replaces any secret that appears inside `text` with ***. Used for logs and error messages."""
    text = "" if text is None else str(text)
    st = store or _store
    if st is None:
        return text
    try:
        for secret in st.secret_values():
            if secret in text:
                text = text.replace(secret, "***")
    except Exception:  # noqa: BLE001  (redaction must never break logging)
        pass
    return text


# ----------------------------------------------------------------------------
# Shared instance used by config.py
# ----------------------------------------------------------------------------

_store: Optional[SettingsStore] = None
_store_lock = threading.Lock()


```

## app/gui/web_api.py lines 713-760
```python
    def settings_import_env_text(self, text, overwrite=False) -> dict:
        try:
            r = self._settings.import_env_text(str(text or ""), bool(overwrite))
        except settings_store.SettingsError as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, **r}

    def settings_import_legacy(self) -> dict:
        r = self._settings.import_legacy()
        self._settings.notify_all()
        return {"ok": True, **r}

    def settings_dismiss_legacy(self) -> dict:
        self._settings.dismiss_legacy_offer()
        self._refresh_legacy_offer()
        return {"ok": True}

    def settings_import_firebase_text(self, text) -> dict:
        try:
            info = self._settings.import_firebase_text(str(text or ""))
        except settings_store.SettingsError as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, "project_id": info["project_id"], "client_email": info["client_email"]}

    def settings_remove_firebase_file(self) -> dict:
        try:
            self._settings.remove_firebase_file()
        except settings_store.SettingsError as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True}

    def settings_restore_text(self, text) -> dict:
        try:
            r = self._settings.import_json(str(text or ""))
        except settings_store.SettingsError as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, **r}

    def settings_backup_text(self) -> str:
        return self._settings.export_json()

    # file dialogs (need the real window, so they return an error in tests / headless runs)
    def _dialog(self, save=False, name="", types=()):
        if self._window is None:
            return None
        import webview
        fd = getattr(webview, "FileDialog", None)
        kind = (fd.SAVE if fd else webview.SAVE_DIALOG) if save else (fd.OPEN if fd else webview.OPEN_DIALOG)
```
