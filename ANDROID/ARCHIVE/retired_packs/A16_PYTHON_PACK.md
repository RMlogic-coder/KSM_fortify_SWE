# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A16.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/prompt_store.py lines 542-600
```python
    def list_prompts(self) -> list:
        with self._lock:
            ids = list(BUILTIN_IDS.values()) + sorted(p for p, n in self._nodes.items() if p not in _BUILTIN_ROLE)
            out = []
            for pid in ids:
                node = self._effective_node(pid)
                if node is None:
                    continue
                role = node["role"]
                out.append({
                    "id": pid, "name": node["name"], "description": node["description"], "role": role,
                    "builtin": node["builtin"], "version": node["version"], "updated_at": node["updated_at"],
                    "updated_by": node["updated_by"], "active": self.active_id(role) == pid,
                    "modified": self._is_modified(node), "pending": pid in self._pending,
                    "conflict": pid in self._conflicts,
                })
            return out

    def _is_modified(self, node: dict) -> bool:
        try:
            shipped = {b.id: b for b in prompt_templates.load_shipped(node["role"])}
        except PromptTemplateError:
            return bool(node["blocks"])
        for bid, blk in node["blocks"].items():
            kind = block_kind(node["role"], bid)
            if kind == "custom":
                return True
            if kind == "extra":
                if blk["text"].strip() or not blk["enabled"]:
                    return True
            elif kind == "layout" and (not blk["enabled"] or blk["text"].strip("\n") != shipped[bid].text.strip("\n")):
                return True
        return False

    def get_prompt(self, prompt_id: str) -> dict:
        """One prompt for the screen: its blocks in order. Locked blocks carry the shipped text and `locked: True`."""
        with self._lock:
            node = self._effective_node(prompt_id)
            if node is None:
                return {"ok": False, "message": "No such prompt."}
            role = node["role"]
            try:
                shipped = {b.id: b for b in prompt_templates.load_shipped(role)}
            except PromptTemplateError as e:
                return {"ok": False, "message": str(e)}
            blocks = []
            for entry in LAYOUTS[role]:
                if entry[0] == INSERT:
                    blocks.extend(self._insert_blocks(node))
                    continue
                bid = entry[0]
                ship = shipped[bid]
                if ship.locked:
                    blocks.append({"id": bid, "title": _title_for(bid), "kind": "locked", "locked": True,
                                   "text": ship.text, "enabled": True, "default_text": ship.text, "modified": False})
                    continue
                mine = node["blocks"].get(bid)
                text = mine["text"] if mine else ship.text
                enabled = mine["enabled"] if mine else True
```

## app/prompt_store.py lines 770-830
```python
    def preview(self, prompt_id: str, changes: Optional[dict] = None) -> dict:
        """The final text with unsaved changes applied and the placeholders filled, for the editor. Saves nothing
        and uses no AI tokens."""
        with self._lock:
            node = self._effective_node(prompt_id)
            if node is None:
                return {"ok": False, "message": "No such prompt."}
            blocks, errors, warnings = self._apply_changes(node, changes or {})
            if errors:
                return {"ok": False, "errors": errors, "warnings": warnings, "message": errors[0]}
            trial = dict(node, blocks=blocks)
            try:
                built = self._build_now(node["role"], trial, prompt_id)
            except PromptTemplateError as e:
                return {"ok": False, "message": str(e), "errors": [str(e)], "warnings": warnings}
            out = built.as_dict()
            out.update({"ok": True, "errors": [], "warnings": warnings + [w for w in built.warnings if w not in warnings]})
            return out

    # ---- status -------------------------------------------------------------------------------------------
    def status(self) -> dict:
        with self._lock:
            if not bool(self._safe(self._switch)):
                state = "off"
            elif not bool(self._safe(self._configured)):
                state = "no_firebase"
            elif self._conflicts:
                state = "conflict"
            elif self._pending or self._pending_active:
                state = "offline" if self._error else "pending"
            elif self._error:
                state = "offline"
            else:
                state = "synced" if self._from_cloud else "starting"
            return {"state": state, "pending": len(self._pending) + len(self._pending_active),
                    "conflicts": sorted(self._conflicts), "last_sync_ms": self._last_sync_ms,
                    "last_error": self._error, "from_cloud": self._from_cloud, "warnings": list(self._warnings)}

    @staticmethod
    def _safe(fn) -> bool:
        try:
            return bool(fn())
        except Exception:  # noqa: BLE001
            return False

    def warnings(self) -> list:
        with self._lock:
            return list(self._warnings)

    # ---- saving ---------------------------------------------------------------------------------------------
    def _node_for_write(self, node: dict, blocks: dict, version: int, name: Optional[str] = None,
                        description: Optional[str] = None) -> dict:
        out = {
            "name": (name if name is not None else node["name"])[:MAX_NAME_CHARS],
            "description": (description if description is not None else node["description"])[:MAX_DESCRIPTION_CHARS],
            "role": node["role"], "builtin": node["builtin"],
            "template_version": prompt_templates.TEMPLATE_VERSION, "version": version,
            "updated_at": self._clock(), "updated_by": self._who(), "blocks": blocks,
        }
        return out

```

## app/prompt_store.py lines 1235-1275
```python
    def set_active(self, role: str, prompt_id: str) -> Result:
        """Chooses which prompt a role uses. Applies at once; the choice is sent when the online copy is reachable."""
        try:
            with self._lock:
                node = self._effective_node(prompt_id)
                if role not in ROLES or node is None or node["role"] != role:
                    return _fail("That prompt does not belong to this role.", prompt_id)
                self._active[role] = prompt_id
                self._pending_active[role] = prompt_id
                self._changed()
            self._persist()
            if self.enabled():
                self.flush()
            with self._lock:
                queued = role in self._pending_active
            return Result(ok=True, queued=queued, prompt_id=prompt_id,
                          message="Now in use." + (" The choice will be sent when the online copy is reachable." if queued else ""))
        except Exception as e:  # noqa: BLE001
            log.exception("set_active failed")
            return _fail(settings_store.redact_text(f"Could not change the prompt in use ({type(e).__name__})."), prompt_id)

    def history(self, prompt_id: str) -> dict:
        """The saved versions of a prompt, newest first: {ok, versions: [{n, saved_at, saved_by, note, chars}], message}."""
        if not self.enabled():
            return {"ok": False, "versions": [], "message": "History is kept online; it is not available now."}
        try:
            raw = self.cloud.get(f"{VERSIONS_ROOT}/{prompt_id}") or {}
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "versions": [], "message": self._record_error(e)}
        if isinstance(raw, list):
            # Firebase hands back keys 1..N with no gaps as a list (index 0 empty), not as an object.
            raw = {str(i): rec for i, rec in enumerate(raw) if rec is not None}
        versions = []
        for k, rec in (raw.items() if isinstance(raw, dict) else []):
            if not str(k).isdigit() or not isinstance(rec, dict):
                continue
            blocks = rec.get("blocks") if isinstance(rec.get("blocks"), dict) else {}
            versions.append({"n": int(k), "saved_at": _int(rec.get("saved_at")), "saved_by": str(rec.get("saved_by") or ""),
                             "note": str(rec.get("note") or ""),
                             "chars": sum(len(str(b.get("text", ""))) for b in blocks.values() if isinstance(b, dict))})
        versions.sort(key=lambda v: -v["n"])
```

## app/gui/web_api.py lines 894-908
```python
    def prompts_get(self) -> dict:
        """The list for the PROMPTS tab: every prompt, the active one per role, the sync status and the warnings."""
        def go():
            ps = self._ps()
            roles = [{"role": r, "label": self._ROLE_LABELS.get(r, r), "active_id": ps.active_id(r),
                      "notes": [self._redact(n) for n in prompt_use.notes(r)]} for r in prompt_store.ROLES]
            return {"ok": True, "roles": roles, "prompts": ps.list_prompts(), "status": ps.status(),
                    "online": ps.enabled(), "limits": {"block": prompt_store.MAX_BLOCK_CHARS,
                                                       "total": prompt_store.MAX_TOTAL_CHARS,
                                                       "soft": prompt_store.SOFT_WARN_CHARS}}
        return self._prompt_call("Loading the prompts", go)

    def prompt_get(self, prompt_id) -> dict:
        return self._prompt_call("Opening the prompt", lambda: self._ps().get_prompt(str(prompt_id)))

```

## app/gui/web_api.py lines 913-916
```python
    def prompt_preview(self, prompt_id, changes=None) -> dict:
        """The final text with the placeholders filled and the estimated tokens. Saves nothing, uses no AI tokens."""
        return self._prompt_call("Building the preview", lambda: self._ps().preview(str(prompt_id), self._changes(changes)))

```

## app/gui/web_api.py lines 942-944
```python
    def prompt_set_active(self, role, prompt_id) -> dict:
        return self._prompt_call("Choosing the prompt", lambda: self._ps().set_active(str(role), str(prompt_id)))

```

## app/gui/web_api.py lines 952-975
```python
    def config_status(self) -> dict:
        """Status of the shared configuration (both layers, the listener, this device, edits that lost). Never raises."""
        def go():
            sh = self._sh()
            hub = self._hb()
            try:
                dev = sh.device()
            except Exception:  # noqa: BLE001
                dev = {}
            return {"ok": True, "hub": hub.status(), "settings": sh.status(), "prompts": self._ps().status(),
                    "notices": sh.notices(), "overridden": sh.overridden(), "device": {
                        "device_id": str(dev.get("device_id", "")), "name": str(dev.get("name", ""))}}
        return self._prompt_call("Reading the status", go)

    def config_dismiss_notices(self) -> dict:
        return self._prompt_call("Dismissing the notices", lambda: {"ok": True, "dismissed": self._sh().dismiss_notices()})

    def get_theme(self) -> dict:
        """The theme of THIS device (the per-device setting THEME)."""
        try:
            return {"ok": True, "theme": self._settings.resolve("THEME").value}
        except Exception:  # noqa: BLE001
            return {"ok": False, "theme": "scifi"}
```

## app/gui/webui/app.js lines 1214-1305
```python
  function prStatusText(d) {
    var st = (d && d.status) || {};
    var s = PR_STATE[st.state] || ["", ""];
    var t = s[0];
    if (st.pending) t += " (" + st.pending + " waiting)";
    prEls.status.textContent = t;
    prEls.status.className = s[1];
  }

  function prRenderTop() {
    var d = P.data;
    if (!d) return;
    prEls.roles.innerHTML = "";
    (d.roles || []).forEach(function (r) {
      var b = el("button", "ksm-pr-role" + (r.role === P.role ? " active" : ""), r.label);
      b.type = "button";
      b.dataset.role = r.role;
      b.addEventListener("click", function () {
        if (r.role === P.role) return;
        P.role = r.role; P.id = ""; prRenderTop(); prOpenPrompt(activeIdOf(r.role));
      });
      prEls.roles.appendChild(b);
    });
    prStatusText(d);
    var notes = [];
    (d.roles || []).forEach(function (r) { (r.notes || []).forEach(function (n) { notes.push(r.label + ": " + n); }); });
    ((d.status && d.status.warnings) || []).forEach(function (n) { notes.push(n); });
    prEls.notes.hidden = !notes.length;
    prEls.notes.innerHTML = "";
    notes.forEach(function (n) { prEls.notes.appendChild(el("div", "grow", n)); });
    prRenderList();
  }

  function activeIdOf(role) {
    var r = ((P.data && P.data.roles) || []).filter(function (x) { return x.role === role; })[0];
    return r ? r.active_id : "";
  }

  function prRenderList() {
    prEls.list.innerHTML = "";
    ((P.data && P.data.prompts) || []).filter(function (p) { return p.role === P.role; }).forEach(function (p) {
      var b = el("button", "ksm-pr-item" + (p.id === P.id ? " selected" : ""));
      b.type = "button";
      b.dataset.id = p.id;
      b.appendChild(el("span", null, p.name));
      if (p.active) b.appendChild(el("span", "ksm-badge inuse", "IN USE"));
      if (p.builtin) b.appendChild(el("span", "ksm-badge locked", "BUILT-IN"));
      if (p.modified) b.appendChild(el("span", "ksm-badge edited", "EDITED"));
      if (p.pending) b.appendChild(el("span", "ksm-badge wait", "WAITING"));
      if (p.conflict) b.appendChild(el("span", "ksm-badge wait", "CHANGED ELSEWHERE"));
      b.addEventListener("click", function () { if (p.id !== P.id) prOpenPrompt(p.id); });
      prEls.list.appendChild(b);
    });
  }

  function loadPrompts() {
    if (!api) return Promise.resolve();
    return callApi("prompts_get").then(function (r) {
      if (!r.ok) { prMsg(r.message || "Could not load the prompts.", "err"); return; }
      P.data = r;
      var mine = (r.prompts || []).filter(function (p) { return p.id === P.id && p.role === P.role; })[0];
      if (!mine) { P.id = ""; }
      prRenderTop();
      if (!P.id) prOpenPrompt(activeIdOf(P.role));
      else if (!P.detail) prOpenPrompt(P.id);
    });
  }

  function refreshPromptStatus() {
    if (!api || P.busy) return;
    callApi("prompts_get").then(function (r) {
      if (!r.ok || !P.data) return;
      P.data = r; prRenderTop();
    });
  }

  function prOpenPrompt(id) {
    if (!id) { prEls.editor.hidden = true; return Promise.resolve(); }
    var dropped = prDirty();
    P.id = id; P.edits = {}; P.added = []; P.errors = []; P.warnings = []; P.detail = null; P.confirm = "";
    prEls.preview.hidden = true; prEls.history.hidden = true;
    prRenderList();
    return callApi("prompt_get", [id]).then(function (r) {
      if (P.id !== id) return;
      if (!r.ok) { P.detail = null; prEls.editor.hidden = true; prMsg(r.message || "Could not open the prompt.", "err"); prUpdateButtons(); return; }
      P.detail = r;
      prEls.editor.hidden = false;
      if (dropped) prMsg("Unsaved changes in the previous prompt were dropped.", "warn");
      prRenderEditor();
    });
  }

```

## app/gui/webui/app.js lines 1306-1337
```python
  function prBlockList() {
    var d = P.detail, out = [];
    (d.blocks || []).forEach(function (b) {
      if (P.edits[b.id] === null) return;               // a custom block marked for removal
      out.push(b);
    });
    P.added.forEach(function (b) { out.push(b); });
    return out;
  }

  function prShown(b) {
    var e = P.edits[b.id] || {};
    return { text: e.text !== undefined ? e.text : b.text, enabled: e.enabled !== undefined ? e.enabled : b.enabled,
             title: e.title !== undefined ? e.title : b.title };
  }

  function prRenderEditor() {
    var d = P.detail;
    if (!d) return;
    prEls.head.innerHTML = "";
    prEls.head.appendChild(el("span", "n", d.name));
    prEls.head.appendChild(el("span", "m", "version " + d.version));
    if (d.active) prEls.head.appendChild(el("span", "ksm-badge inuse", "IN USE"));
    if (d.builtin) prEls.head.appendChild(el("span", "ksm-badge locked", "BUILT-IN"));
    if (d.pending) prEls.head.appendChild(el("span", "ksm-badge wait", "WAITING TO BE SENT"));
    prRenderConflict();
    prEls.blocks.innerHTML = "";
    prBlockList().forEach(function (b) { prEls.blocks.appendChild(prBuildBlock(b)); });
    prRenderProblems();
    prUpdateButtons();
  }

```
