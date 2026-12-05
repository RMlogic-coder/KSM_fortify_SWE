# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A17.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/prompt_store.py lines 627-702
```python
    def _apply_changes(self, node: dict, changes: dict) -> tuple:
        """Applies {block id: {"text"?, "enabled"?, "title"?, "order"?} | None} to a copy of node's blocks.
        None removes a custom block. Returns (blocks, errors, warnings)."""
        role = node["role"]
        blocks = json.loads(json.dumps(node["blocks"]))
        errors: list = []
        warnings: list = []
        for bid, spec in (changes or {}).items():
            bid = str(bid)
            kind = block_kind(role, bid)
            if kind == "locked":
                errors.append(f"'{bid}' is a locked block. Its text changes only with a program upgrade.")
                continue
            if not kind:
                errors.append(f"'{bid}' is not a block of this prompt.")
                continue
            if spec is None:
                if kind == "custom":
                    blocks.pop(bid, None)
                else:
                    errors.append(f"The block '{bid}' cannot be removed; reset it instead.")
                continue
            if not isinstance(spec, dict):
                errors.append(f"The change for '{bid}' is not valid.")
                continue
            cur = blocks.get(bid) or {"text": "", "enabled": True}
            entry = dict(cur)
            if "text" in spec:
                if not isinstance(spec["text"], str):
                    errors.append(f"The text of '{bid}' must be text.")
                    continue
                errs, warns = check_text(role, spec["text"])
                if errs:
                    errors.extend(f"{_title_for(bid)}: {e}" for e in errs)
                    continue
                warnings.extend(f"{_title_for(bid)}: {w}" for w in warns)
                entry["text"] = spec["text"]
            elif bid not in blocks:
                if kind == "layout":                      # switching a shipped block on or off: start from its shipped text
                    try:
                        entry["text"] = next(b.text for b in prompt_templates.load_shipped(role) if b.id == bid)
                    except (PromptTemplateError, StopIteration):
                        errors.append(f"The shipped text of '{bid}' is not available.")
                        continue
            if "enabled" in spec:
                if not isinstance(spec["enabled"], bool):
                    errors.append(f"'enabled' of '{bid}' must be true or false.")
                    continue
                entry["enabled"] = spec["enabled"]
            if kind == "custom":
                if "title" in spec:
                    if not isinstance(spec["title"], str) or len(spec["title"]) > MAX_TITLE_CHARS:
                        errors.append(f"The title of '{bid}' is too long (at most {MAX_TITLE_CHARS} characters).")
                        continue
                    entry["title"] = spec["title"]
                entry.setdefault("title", "")
            if kind in ("custom", "extra") and "order" in spec:
                if not isinstance(spec["order"], (int, float)) or isinstance(spec["order"], bool):
                    errors.append(f"The order of '{bid}' must be a number.")
                    continue
                entry["order"] = spec["order"]
            blocks[bid] = entry
        total = sum(len(b["text"]) for b in blocks.values())
        if total > MAX_TOTAL_CHARS:
            errors.append(f"The editable text adds up to {total} characters; the limit is {MAX_TOTAL_CHARS}.")
        return blocks, errors, warnings

    def validate(self, prompt_id: str, changes: dict) -> dict:
        """The live guard check for the editor: what would be refused or warned about if `changes` were saved."""
        with self._lock:
            node = self._effective_node(prompt_id)
            if node is None:
                return {"ok": False, "errors": ["No such prompt."], "warnings": []}
            _, errors, warnings = self._apply_changes(node, changes)
            return {"ok": not errors, "errors": errors, "warnings": warnings}

```

## app/prompt_store.py lines 820-1065
```python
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

    @staticmethod
    def _wire_node(node: dict) -> dict:
        """The node as it is written to Firebase: server clock for `updated_at`."""
        out = json.loads(json.dumps(node))
        out["updated_at"] = SERVER_TIME
        return out

    def _guard_node(self, node: dict) -> list:
        """Guard rules over a whole node (used again just before upload). Returns errors."""
        errors: list = []
        total = 0
        for bid, blk in node["blocks"].items():
            kind = block_kind(node["role"], bid)
            if kind in ("locked", ""):
                errors.append(f"'{bid}' is not an editable block.")
                continue
            errs, _ = check_text(node["role"], blk["text"])
            errors.extend(f"{_title_for(bid)}: {e}" for e in errs)
            total += len(blk["text"])
        if total > MAX_TOTAL_CHARS:
            errors.append(f"The editable text adds up to {total} characters; the limit is {MAX_TOTAL_CHARS}.")
        return errors

    def save(self, prompt_id: str, changes: dict, base_version: Optional[int] = None, note: str = "") -> Result:
        """Saves changes to a prompt as a new version. `changes` is {block id: {"text"?, "enabled"?, "title"?, "order"?}}; a
        value of None removes a custom block. `base_version` is the version the editor started from (default: the
        working one); if the prompt has moved on the save is refused. Never raises."""
        try:
            with self._lock:
                node = self._effective_node(prompt_id)
                if node is None:
                    return _fail("No such prompt.", prompt_id)
                blocks, errors, warnings = self._apply_changes(node, changes)
                if errors:
                    return _fail("The prompt was not saved: " + errors[0], prompt_id, errors=errors)
            return self._commit(prompt_id, blocks, base_version, note, warnings, create=False)
        except Exception as e:  # noqa: BLE001
            log.exception("Prompt save failed")
            return _fail(settings_store.redact_text(f"The prompt was not saved ({type(e).__name__})."), prompt_id)

    def save_as_new(self, role: str, name: str, changes: Optional[dict] = None, description: str = "",
                    from_prompt: Optional[str] = None, note: str = "") -> Result:
        """Makes a new custom prompt for a role, starting from `from_prompt` (default: the role's built-in prompt) with
        `changes` applied. The new prompt is not made active. Never raises."""
        try:
            if role not in ROLES:
                return _fail("Unknown prompt role.")
            name = (name or "").strip()
            if not name or len(name) > MAX_NAME_CHARS:
                return _fail(f"Give the prompt a name of 1 to {MAX_NAME_CHARS} characters.")
            if len(description or "") > MAX_DESCRIPTION_CHARS:
                return _fail(f"The description is too long (at most {MAX_DESCRIPTION_CHARS} characters).")
            with self._lock:
                src = self._effective_node(from_prompt or BUILTIN_IDS[role])
                if src is None or src["role"] != role:
                    return _fail("The prompt to copy from does not exist for this role.")
                new_id = push_id()
                node = {"name": name, "description": description or "", "role": role, "builtin": False,
                        "template_version": prompt_templates.TEMPLATE_VERSION, "version": 0, "updated_at": 0,
                        "updated_by": "", "blocks": json.loads(json.dumps(src["blocks"]))}
                self._nodes[new_id] = node          # lives only here until the commit below succeeds
                try:
                    blocks, errors, warnings = self._apply_changes(node, changes or {})
                    if errors:
                        self._nodes.pop(new_id, None)
                        return _fail("The prompt was not saved: " + errors[0], errors=errors)
                except Exception:
                    self._nodes.pop(new_id, None)
                    raise
            result = self._commit(new_id, blocks, 0, note or "Created", warnings, create=True,
                                  name=name, description=description or "")
            if not result.ok:
                with self._lock:
                    self._nodes.pop(new_id, None)
                    self._changed()
            return result
        except Exception as e:  # noqa: BLE001
            log.exception("Prompt save-as-new failed")
            return _fail(settings_store.redact_text(f"The prompt was not saved ({type(e).__name__})."))

    def restore(self, prompt_id: str, version: int, note: str = "") -> Result:
        """Makes an old version the new working text (a NEW version; history is kept). Needs the online copy."""
        try:
            if not self.enabled():
                return _fail("History is kept online. Turn on 'Keep prompts online' (and Firebase) to restore a version.", prompt_id)
            with self._lock:
                node = self._effective_node(prompt_id)
                if node is None:
                    return _fail("No such prompt.", prompt_id)
            try:
                rec = self.cloud.get(f"{VERSIONS_ROOT}/{prompt_id}/{int(version)}")
            except Exception as e:  # noqa: BLE001
                return _fail(self._record_error(e), prompt_id)
            if not isinstance(rec, dict) or not isinstance(rec.get("blocks"), dict):
                return _fail("That version was not found.", prompt_id)
            warns: list = []
            old = self._clean_node(prompt_id, {"role": node["role"], "blocks": rec["blocks"]}, warns, None)
            if old is None:
                return _fail("That version could not be read.", prompt_id)
            blocks = self._complete_blocks(node["role"], old["blocks"])
            return self._commit(prompt_id, blocks, None, note or f"Restored version {int(version)}", warns, create=False)
        except Exception as e:  # noqa: BLE001
            log.exception("Prompt restore failed")
            return _fail(settings_store.redact_text(f"The version was not restored ({type(e).__name__})."), prompt_id)

    def _complete_blocks(self, role: str, blocks: dict) -> dict:
        """A restored set of blocks with every shipped editable block present (a missing one means 'shipped text')."""
        out = json.loads(json.dumps(blocks))
        shipped = {b.id: b for b in prompt_templates.load_shipped(role)}
        for bid in editable_layout_ids(role):
            out.setdefault(bid, {"text": shipped[bid].text, "enabled": True})
        out.setdefault(EXTRA_ID, {"text": "", "enabled": True})
        return out

    def reset_block(self, prompt_id: str, block_id: str) -> Result:
        """Returns one block to its shipped text (the extra block is emptied, a custom block is removed). Saved as a version."""
        with self._lock:
            node = self._effective_node(prompt_id)
        if node is None:
            return _fail("No such prompt.", prompt_id)
        kind = block_kind(node["role"], block_id)
        if kind == "custom":
            return self.save(prompt_id, {block_id: None}, note=f"Removed block {block_id}")
        if kind == "extra":
            return self.save(prompt_id, {block_id: {"text": "", "enabled": True}}, note="Reset extra instructions")
        if kind == "layout":
            try:
                ship = next(b.text for b in prompt_templates.load_shipped(node["role"]) if b.id == block_id)
            except (PromptTemplateError, StopIteration):
                return _fail("The shipped text is not available.", prompt_id)
            return self.save(prompt_id, {block_id: {"text": ship, "enabled": True}}, note=f"Reset block {block_id}")
        return _fail(f"'{block_id}' is not an editable block.", prompt_id)

    def reset_prompt(self, prompt_id: str) -> Result:
        """Returns a whole prompt to the shipped text: every block shipped and on, the extra block empty, custom blocks removed."""
        with self._lock:
            node = self._effective_node(prompt_id)
            custom = [b for b in (node or {}).get("blocks", {}) if block_kind(node["role"], b) == "custom"]
        if node is None:
            return _fail("No such prompt.", prompt_id)
        try:
            shipped = {b.id: b for b in prompt_templates.load_shipped(node["role"])}
        except PromptTemplateError as e:
            return _fail(str(e), prompt_id)
        changes: dict = {bid: {"text": shipped[bid].text, "enabled": True} for bid in editable_layout_ids(node["role"])}
        changes[EXTRA_ID] = {"text": "", "enabled": True}
        for bid in custom:
            changes[bid] = None
        return self.save(prompt_id, changes, note="Reset to the shipped text")

    def new_block_id(self) -> str:
        return new_block_id()

    # ---- committing a save ------------------------------------------------------------------------------------
    def _commit(self, prompt_id: str, blocks: dict, base_version: Optional[int], note: str, warnings: list,
                create: bool, name: Optional[str] = None, description: Optional[str] = None) -> Result:
        note = (note or "")[:MAX_NOTE_CHARS]
        with self._lock:
            node = self._effective_node(prompt_id)
            working = node["version"]
            if base_version is not None and int(base_version) != working:
                return _fail("This prompt was changed since you opened it. Reload it and try again.",
                             prompt_id, conflict=True)
            if prompt_id in self._conflicts:
                return _fail("This prompt has an unresolved conflict. Choose 'keep mine' or 'take theirs' first.",
                             prompt_id, conflict=True)
            pend = self._pending.get(prompt_id)
            base = pend["base_version"] if pend else working
            if not pend and not create and blocks == node["blocks"] and name is None:
                return Result(ok=True, message="Nothing changed.", prompt_id=prompt_id, version=working, warnings=warnings)
            new_node = self._node_for_write(node, blocks, base + 1, name, description)
            guard = self._guard_node(new_node)
            if guard:
                return _fail("The prompt was not saved: " + guard[0], prompt_id, errors=guard)
            online = self.enabled()
        tried = False
        if online and not pend:
            tried = True
            try:
                committed, _current = self._write_node(prompt_id, new_node, base, create)
            except Exception as e:  # noqa: BLE001 - offline or refused: keep the work locally
                self._record_error(e)
                committed = None
            if committed is False:
                self.refresh()                    # somebody else saved first: bring in what is there now
                return _fail("This prompt was changed elsewhere in the meantime, so your save was refused. "
                             "Reload it and apply your change again.", prompt_id, conflict=True)
            if committed:
                with self._lock:
                    self._nodes[prompt_id] = new_node
                    self._error = ""
                    self._last_sync_ms = self._clock()
                    self._changed()
                self._persist()
                self._finish_versions(prompt_id, new_node, note)
                return Result(ok=True, message=f"Saved as version {new_node['version']}.", prompt_id=prompt_id,
                              version=new_node["version"], warnings=warnings)
        # Not sent: work locally and wait in the pending list.
        with self._lock:
            self._nodes[prompt_id] = new_node
            self._pending[prompt_id] = {"base_version": base, "node": new_node, "note": note, "stage": "node",
                                        "create": create or bool(pend and pend.get("create"))}
            self._changed()
        self._persist()
        if online and not tried:
            self.flush()                          # older work was already waiting: send it together, at once
            if prompt_id not in self._pending:
                return Result(ok=True, message=f"Saved as version {new_node['version']}.", prompt_id=prompt_id,
                              version=new_node["version"], warnings=warnings)
            if prompt_id in self._conflicts:
                return Result(ok=True, queued=True, conflict=True, prompt_id=prompt_id, version=new_node["version"],
                              warnings=warnings, message="Saved here, but the prompt was changed elsewhere. "
                              "Choose 'keep mine' or 'take theirs'.")
        why = "Saved on this computer; it will be sent when the online copy is reachable."
        if not self._safe(self._switch):
            why = "Saved on this computer only ('Keep prompts online' is off)."
        elif not self._safe(self._configured):
            why = "Saved on this computer only (no Firebase is set up)."
        return Result(ok=True, queued=True, message=why, prompt_id=prompt_id, version=new_node["version"], warnings=warnings)

    def _write_node(self, prompt_id: str, new_node: dict, base: int, create: bool) -> tuple:
        """The conditional write: only if the prompt still has the version we started from."""
        wire = self._wire_node(new_node)

        def fn(current):
            if current is None:
                if create or base == 0:
                    return wire
                raise TransactionAbort()          # it was deleted elsewhere
            if create or _int(current.get("version")) != base:
                raise TransactionAbort()
            return wire
        return self.cloud.transaction(f"{PROMPTS_ROOT}/{prompt_id}", fn)

    def _finish_versions(self, prompt_id: str, node: dict, note: str) -> None:
```

## app/prompt_store.py lines 1202-1234
```python
    def delete(self, prompt_id: str) -> Result:
        """Deletes a custom prompt (and its history). Built-in prompts and the one a role uses cannot be deleted.
        Needs the online copy."""
        try:
            with self._lock:
                node = self._effective_node(prompt_id)
                if node is None:
                    return _fail("No such prompt.", prompt_id)
                if node["builtin"] or prompt_id in _BUILTIN_ROLE:
                    return _fail("A built-in prompt cannot be deleted. Use 'Reset' to return it to the shipped text.", prompt_id)
                if self.active_id(node["role"]) == prompt_id or self._active.get(node["role"]) == prompt_id:
                    return _fail("This prompt is in use. Choose another prompt for this role first.", prompt_id)
                if not self.enabled():
                    return _fail("Deleting needs the online copy: turn on 'Keep prompts online' and check the connection.", prompt_id)
            try:
                self.cloud.delete(f"{PROMPTS_ROOT}/{prompt_id}")
            except Exception as e:  # noqa: BLE001
                return _fail(self._record_error(e), prompt_id)
            try:
                self.cloud.delete(f"{VERSIONS_ROOT}/{prompt_id}")
            except Exception as e:  # noqa: BLE001 - leftover history is harmless
                self._record_error(e)
            with self._lock:
                self._nodes.pop(prompt_id, None)
                self._pending.pop(prompt_id, None)
                self._conflicts.pop(prompt_id, None)
                self._changed()
            self._persist()
            return Result(ok=True, message="Deleted.", prompt_id=prompt_id)
        except Exception as e:  # noqa: BLE001
            log.exception("Prompt delete failed")
            return _fail(settings_store.redact_text(f"Could not delete ({type(e).__name__})."), prompt_id)

```

## app/gui/web_api.py lines 869-877
```python
    def _changes(self, raw):
        """The editor sends {block id: {text?, enabled?, title?, order?} | null} as a JSON string (or a dict)."""
        if raw is None or raw == "":
            return {}
        data = json.loads(raw) if isinstance(raw, str) else raw
        if not isinstance(data, dict):
            raise ValueError("The changes are not valid.")
        return data

```

## app/gui/web_api.py lines 909-912
```python
    def prompt_validate(self, prompt_id, changes=None) -> dict:
        """Live guard check while typing: what a save of `changes` would refuse or warn about. Saves nothing."""
        return self._prompt_call("Checking the prompt", lambda: self._ps().validate(str(prompt_id), self._changes(changes)))

```

## app/gui/web_api.py lines 917-926
```python
    def prompt_save(self, prompt_id, changes=None, base_version=None, note="") -> dict:
        def go():
            base = None if base_version in (None, "") else int(base_version)
            return self._ps().save(str(prompt_id), self._changes(changes), base, str(note or ""))
        return self._prompt_call("Saving the prompt", go)

    def prompt_save_as_new(self, role, name, changes=None, description="", from_prompt=None) -> dict:
        return self._prompt_call("Saving the new prompt", lambda: self._ps().save_as_new(
            str(role), str(name or ""), self._changes(changes), str(description or ""), str(from_prompt) if from_prompt else None))

```

## app/gui/web_api.py lines 933-940
```python
    def prompt_reset_block(self, prompt_id, block_id) -> dict:
        return self._prompt_call("Resetting the block", lambda: self._ps().reset_block(str(prompt_id), str(block_id)))

    def prompt_reset(self, prompt_id) -> dict:
        return self._prompt_call("Resetting the prompt", lambda: self._ps().reset_prompt(str(prompt_id)))

    def prompt_delete(self, prompt_id) -> dict:
        return self._prompt_call("Deleting the prompt", lambda: self._ps().delete(str(prompt_id)))
```

## app/gui/web_api.py lines 949-951
```python
    def prompt_new_block_id(self) -> dict:
        return self._prompt_call("Adding a block", lambda: {"ok": True, "id": self._ps().new_block_id()})

```

## app/gui/webui/app.js lines 1146-1213
```python
  function prMsg(text, cls) { prEls.msg.textContent = text || ""; prEls.msg.className = cls || ""; }
  function prLimits() { return (P.data && P.data.limits) || { block: 4000, total: 20000, soft: 6000 }; }
  function prDirty() { return Object.keys(P.edits).length > 0; }

  function prChanges() {
    var out = {};
    Object.keys(P.edits).forEach(function (id) {
      out[id] = P.edits[id] === null ? null : Object.assign({}, P.edits[id]);
    });
    return out;
  }

  function prSetEdit(id, patch) {
    P.edits[id] = Object.assign({}, P.edits[id] || {}, patch);
    prUpdateButtons();
    prScheduleCheck();
  }

  function prScheduleCheck() {
    if (P.vTimer) clearTimeout(P.vTimer);
    var seq = ++P.vSeq;
    P.vTimer = setTimeout(function () {
      if (!P.id || !prDirty()) { P.errors = []; P.warnings = []; prRenderProblems(); prUpdateButtons(); return; }
      callApi("prompt_validate", [P.id, JSON.stringify(prChanges())]).then(function (r) {
        if (seq !== P.vSeq) return;
        if (Array.isArray(r.errors)) { P.errors = r.errors; P.warnings = r.warnings || []; }
        else { P.errors = []; P.warnings = [r.message || "Could not check the text just now."]; }
        prRenderProblems(); prUpdateButtons();
      });
    }, 300);
  }

  function prRenderProblems() {
    prEls.problems.innerHTML = "";
    P.errors.forEach(function (t) { prEls.problems.appendChild(el("div", "e", "Not allowed: " + t)); });
    P.warnings.forEach(function (t) { prEls.problems.appendChild(el("div", "w", "Note: " + t)); });
  }

  function prConfirmStep(key, btn, label, run) {
    if (P.confirm === key) { P.confirm = ""; clearTimeout(P.confirmTimer); prUpdateButtons(); run(); return; }
    P.confirm = key;
    clearTimeout(P.confirmTimer);
    P.confirmTimer = setTimeout(function () { P.confirm = ""; prUpdateButtons(); prRenderHistoryKeep(); }, 3500);
    prUpdateButtons();
    prRenderHistoryKeep();
  }

  function prUpdateButtons() {
    var d = P.detail, has = !!(d && d.ok);
    var dirty = prDirty();
    prEls.save.disabled = !has || !dirty || P.errors.length > 0 || P.busy;
    prEls.saveAs.disabled = !has || P.busy;
    prEls.addBlock.disabled = !has || P.busy;
    prEls.previewBtn.disabled = !has || P.busy;
    prEls.historyBtn.disabled = !has;
    prEls.active.disabled = !has || d.active || P.busy;
    prEls.active.textContent = has && d.active ? "In use" : "Set in use";
    prEls.reset.disabled = !has || P.busy;
    prEls.reset.textContent = P.confirm === "reset" ? "Confirm reset?" : "Reset prompt";
    prEls.reset.className = "ksm-btn ghost" + (P.confirm === "reset" ? " danger" : "");
    var canDelete = has && !d.builtin && !d.active;
    prEls.del.disabled = !canDelete || P.busy;
    prEls.del.title = has && d.builtin ? "The four built-in prompts cannot be deleted." : (has && d.active ? "Choose another prompt for this role first." : "");
    prEls.del.textContent = P.confirm === "delete" ? "Confirm delete?" : "Delete";
    prEls.del.className = "ksm-btn ghost" + (P.confirm === "delete" ? " danger" : "");
    prEls.save.textContent = dirty ? "Save changes" : "Save";
  }

```

## app/gui/webui/app.js lines 1357-1467
```python
  function prBuildBlock(b) {
    var box = el("div", "ksm-pb" + (b.locked ? " locked" : ""));
    box.dataset.block = b.id;
    var head = el("div", "ksm-pb-head");
    if (b.locked) {
      head.appendChild(el("span", "t", "🔒 " + b.title));
      head.appendChild(el("span", "ksm-badge locked", "LOCKED"));
      head.appendChild(el("span", "grow"));
      head.appendChild(el("span", "count", "Read-only. Changes only with a program upgrade."));
      box.appendChild(head);
      var pre = el("pre");
      pre.textContent = b.text;                 // text, never HTML
      box.appendChild(pre);
      return box;
    }
    var shown = prShown(b);
    var custom = b.kind === "custom";
    if (custom) {
      var ti = document.createElement("input");
      ti.type = "text"; ti.className = "title"; ti.value = shown.title; ti.maxLength = 100; ti.placeholder = "Block title";
      ti.setAttribute("aria-label", "Block title");
      ti.addEventListener("input", function () { prSetEdit(b.id, { title: ti.value }); });
      head.appendChild(ti);
    } else {
      head.appendChild(el("span", "t", b.title));
    }
    if (b.modified || P.edits[b.id]) head.appendChild(el("span", "ksm-badge edited", P.edits[b.id] ? "UNSAVED" : "EDITED"));
    head.appendChild(el("span", "grow"));
    var sw = el("label", "ksm-switch");
    var cb = document.createElement("input");
    cb.type = "checkbox"; cb.checked = !!shown.enabled; cb.setAttribute("aria-label", "Use " + b.title);
    sw.appendChild(cb); sw.appendChild(el("span", "track")); sw.appendChild(el("span", null, cb.checked ? "On" : "Off"));
    cb.addEventListener("change", function () { sw.lastChild.textContent = cb.checked ? "On" : "Off"; prSetEdit(b.id, { enabled: cb.checked }); });
    head.appendChild(sw);
    var count = el("span", "count");
    var rb = el("button", "ksm-btn ghost", custom ? "Remove block" : "Reset block");
    rb.type = "button";
    rb.title = custom ? "Delete this block" : "Go back to the shipped text of this block";
    rb.addEventListener("click", function () {
      var added = P.added.filter(function (x) { return x.id === b.id; })[0];
      if (added) { P.added = P.added.filter(function (x) { return x.id !== b.id; }); delete P.edits[b.id]; prScheduleCheck(); prRenderEditor(); return; }
      if (custom) { P.edits[b.id] = null; prScheduleCheck(); prRenderEditor(); return; }
      callApi("prompt_reset_block", [P.id, b.id]).then(function (r) {
        prMsg(r.ok ? "Block reset to the shipped text." : (r.message || "Could not reset the block."), r.ok ? "ok" : "err");
        delete P.edits[b.id];
        reloadAll();
      });
    });
    head.appendChild(count);
    head.appendChild(rb);
    box.appendChild(head);
    var ta = document.createElement("textarea");
    ta.value = shown.text; ta.spellcheck = false; ta.setAttribute("aria-label", b.title);
    function paintCount() {
      var n = ta.value.length, lim = prLimits().block;
      count.textContent = n + " / " + lim;
      count.className = "count" + (n > lim ? " over" : "");
      ta.classList.toggle("bad", n > lim);
    }
    ta.addEventListener("input", function () { paintCount(); prSetEdit(b.id, { text: ta.value }); });
    paintCount();
    box.appendChild(ta);
    return box;
  }

  function reloadAll() {
    var keep = P.id;
    P.detail = null; P.edits = {}; P.added = []; P.errors = []; P.warnings = [];
    return callApi("prompts_get").then(function (r) {
      if (r.ok) { P.data = r; prRenderTop(); }
      return prOpenPrompt(keep);
    });
  }

  function prBusy(on) { P.busy = on; prUpdateButtons(); }

  function prDoSave() {
    if (!P.detail || !prDirty()) return;
    prBusy(true);
    callApi("prompt_save", [P.id, JSON.stringify(prChanges()), P.detail.version, ""]).then(function (r) {
      prBusy(false);
      if (r.ok) {
        var t = "Saved as version " + r.version + ".";
        if (r.queued) t += " It is saved here and will be sent when Firebase can be reached.";
        if ((r.warnings || []).length) t += "\n" + r.warnings.join("\n");
        prMsg(t, (r.warnings || []).length || r.queued ? "warn" : "ok");
        reloadAll();
      } else {
        prMsg(r.message || "The prompt was not saved.", "err");
        if (r.conflict) reloadAll();
      }
    });
  }

  function prDoSaveAs() {
    var name = prEls.newName.value.trim();
    if (!name) { prMsg("Type a name for the new prompt first.", "warn"); try { prEls.newName.focus(); } catch (e) {} return; }
    prBusy(true);
    callApi("prompt_save_as_new", [P.role, name, JSON.stringify(prChanges()), "", P.id]).then(function (r) {
      prBusy(false);
      if (!r.ok) { prMsg(r.message || "The prompt was not saved.", "err"); return; }
      prMsg("Saved \"" + name + "\" as a new prompt. Press \"Set in use\" to use it.", "ok");
      prEls.newName.value = "";
      P.edits = {}; P.added = [];
      callApi("prompts_get").then(function (g) {
        if (g.ok) { P.data = g; prRenderTop(); }
        prOpenPrompt(r.prompt_id);
      });
    });
  }

```
