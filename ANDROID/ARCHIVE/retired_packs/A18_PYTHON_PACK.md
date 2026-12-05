# Python pack (verbatim slices of the desktop project)

Built from `PACKS/A18.spec`. Python code is the specification; slices are exact, line numbers are of the real file.

## app/prompt_store.py lines 402-410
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
```

## app/prompt_store.py lines 503-520
```python
    def refresh(self) -> dict:
        """Reads the prompts from Firebase (one background call). Never raises; returns the status."""
        if not self.enabled():
            return self.status()
        try:
            prompts = self.cloud.get(PROMPTS_ROOT)
            active = self.cloud.get(ACTIVE_ROOT)
        except Exception as e:  # noqa: BLE001
            self._record_error(e)
            return self.status()
        try:
            self.apply_snapshot(prompts, active)
        except Exception as e:  # noqa: BLE001
            log.exception("Could not read the prompts from the online copy")
            self._record_error(e)
        return self.status()

    # ---- listing and reading ----------------------------------------------------------------------------
```

## app/prompt_store.py lines 911-935
```python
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

```

## app/prompt_store.py lines 985-1156
```python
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
        """After the node is committed: write the history entry and prune. A failure here keeps the work pending at stage 'version'."""
        record = {"saved_at": SERVER_TIME, "saved_by": self._who(), "blocks": json.loads(json.dumps(node["blocks"]))}
        if note:
            record["note"] = note
        try:
            self.cloud.set(f"{VERSIONS_ROOT}/{prompt_id}/{node['version']}", record)
        except Exception as e:  # noqa: BLE001
            self._record_error(e)
            with self._lock:
                self._pending[prompt_id] = {"base_version": node["version"], "node": node, "note": note,
                                            "stage": "version", "create": False}
            self._persist()
            return
        with self._lock:
            self._pending.pop(prompt_id, None)
        self._persist()
        self._prune(prompt_id)

    def _prune(self, prompt_id: str) -> int:
        """Deletes the oldest history entries beyond PROMPT_VERSIONS_KEEP. Returns how many were deleted. Never raises."""
        try:
            keep = int(self._keep())
            numbers = sorted(int(k) for k in (self.cloud.keys(f"{VERSIONS_ROOT}/{prompt_id}") or []) if str(k).isdigit())
            old = numbers[:-keep] if keep > 0 else numbers
            for n in old:
                self.cloud.delete(f"{VERSIONS_ROOT}/{prompt_id}/{n}")
            return len(old)
        except Exception as e:  # noqa: BLE001
            self._record_error(e)
            return 0

    # ---- sending what waits -------------------------------------------------------------------------------------
    def flush(self) -> dict:
        """Sends saves and active choices that wait (never a prompt with an unresolved conflict). Never raises; returns the status."""
        if not self.enabled():
            return self.status()
        if not self._sync_lock.acquire(blocking=False):
            return self.status()
        try:
            broke = False
            for pid in list(self._pending):
                with self._lock:
                    item = self._pending.get(pid)
                    if item is None or pid in self._conflicts:
                        continue
                node = item["node"]
                if item["stage"] == "node":
                    errors = self._guard_node(node)
                    if errors:                    # for example a key saved after this was queued: never upload it
                        self._record_error(RuntimeError("A waiting prompt was not sent: " + errors[0]))
                        continue
                    try:
                        committed, current = self._write_node(pid, node, item["base_version"], item["create"])
                    except Exception as e:  # noqa: BLE001
                        self._record_error(e)
                        broke = True
                        break
                    if not committed:
                        try:                      # what is there now (an aborted Firebase transaction returns nothing)
                            current = self.cloud.get(f"{PROMPTS_ROOT}/{pid}")
                        except Exception as e:  # noqa: BLE001
                            self._record_error(e)
                            broke = True
                            break
                        theirs = self._clean_node(pid, current, [], None) if current else None
                        with self._lock:
                            self._conflicts[pid] = {"theirs": theirs}
                        self._persist()
                        continue
                    with self._lock:
                        self._last_sync_ms = self._clock()
                        self._error = ""
                self._finish_versions(pid, node, item.get("note", ""))
            if not broke:
                for role, pid in list(self._pending_active.items()):
                    try:
                        self.cloud.set(f"{ACTIVE_ROOT}/{role}", pid)
                    except Exception as e:  # noqa: BLE001
                        self._record_error(e)
                        break
                    with self._lock:
                        self._pending_active.pop(role, None)
                        self._error = ""
                self._persist()
        except Exception as e:  # noqa: BLE001
            log.exception("Could not send the waiting prompts")
            self._record_error(e)
        finally:
            self._sync_lock.release()
        return self.status()

```

## app/prompt_store.py lines 1157-1201
```python
    def resolve_conflict(self, prompt_id: str, keep: str) -> Result:
        """'mine': upload my copy on top of what is there now. 'theirs': drop my copy and take what is online."""
        try:
            with self._lock:
                conflict = self._conflicts.get(prompt_id)
                item = self._pending.get(prompt_id)
                if conflict is None or item is None:
                    return _fail("There is no conflict to settle for this prompt.", prompt_id)
                theirs = conflict["theirs"]
                if keep == "theirs":
                    self._pending.pop(prompt_id, None)
                    self._conflicts.pop(prompt_id, None)
                    if theirs is not None:
                        self._nodes[prompt_id] = theirs
                    elif prompt_id not in _BUILTIN_ROLE:
                        self._nodes.pop(prompt_id, None)
                    else:
                        self._nodes.pop(prompt_id, None)
                    self._changed()
                    self._persist()
                    return Result(ok=True, message="Took the online version.", prompt_id=prompt_id,
                                  version=(theirs or {}).get("version", 0))
                if keep != "mine":
                    return _fail("Choose 'mine' or 'theirs'.", prompt_id)
                base = theirs["version"] if theirs else 0
                item["base_version"] = base
                item["create"] = False if theirs else item.get("create", False)
                item["node"] = dict(item["node"], version=base + 1)
                item["stage"] = "node"
                self._nodes[prompt_id] = item["node"]
                self._conflicts.pop(prompt_id, None)
                self._changed()
            self._persist()
            self.flush()
            with self._lock:
                still = prompt_id in self._pending
                version = self._nodes.get(prompt_id, {}).get("version", 0)
            return Result(ok=True, queued=still, prompt_id=prompt_id, version=version,
                          conflict=prompt_id in self._conflicts,
                          message="Kept my copy." + (" It will be sent when the online copy is reachable." if still else ""))
        except Exception as e:  # noqa: BLE001
            log.exception("Could not settle the prompt conflict")
            return _fail(settings_store.redact_text(f"Could not settle the conflict ({type(e).__name__})."), prompt_id)

    # ---- deleting, choosing, history ---------------------------------------------------------------------------------
```

## app/prompt_store.py lines 1256-1278
```python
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
        return {"ok": True, "versions": versions, "message": ""}

    # ---- seeding and the whole sync ------------------------------------------------------------------------------------
```

## app/gui/web_api.py lines 927-932
```python
    def prompt_restore(self, prompt_id, version) -> dict:
        return self._prompt_call("Restoring the version", lambda: self._ps().restore(str(prompt_id), int(version)))

    def prompt_history(self, prompt_id) -> dict:
        return self._prompt_call("Loading the history", lambda: self._ps().history(str(prompt_id)))

```

## app/gui/web_api.py lines 945-948
```python
    def prompt_resolve_conflict(self, prompt_id, keep) -> dict:
        """After a save made elsewhere: keep is "mine" or "theirs"."""
        return self._prompt_call("Resolving the conflict", lambda: self._ps().resolve_conflict(str(prompt_id), str(keep)))

```

## app/gui/webui/app.js lines 1338-1356
```python
  function prRenderConflict() {
    var d = P.detail;
    prEls.conflict.hidden = !(d && d.conflict);
    prEls.conflict.innerHTML = "";
    if (!(d && d.conflict)) return;
    prEls.conflict.appendChild(el("span", "grow", "This prompt was changed on another computer while your save was waiting. Your text was not sent. Which one do you want?"));
    [["mine", "Keep mine"], ["theirs", "Take theirs"]].forEach(function (c) {
      var b = el("button", "ksm-btn" + (c[0] === "theirs" ? " ghost" : ""), c[1]);
      b.type = "button";
      b.addEventListener("click", function () {
        callApi("prompt_resolve_conflict", [P.id, c[0]]).then(function (r) {
          prMsg(r.ok ? (c[0] === "mine" ? "Kept your text." : "Took the other computer's text.") : (r.message || "Could not resolve."), r.ok ? "ok" : "err");
          reloadAll();
        });
      });
      prEls.conflict.appendChild(b);
    });
  }

```

## app/gui/webui/app.js lines 1468-1560
```python
  function prDoPreview() {
    prBusy(true);
    callApi("prompt_preview", [P.id, JSON.stringify(prChanges())]).then(function (r) {
      prBusy(false);
      prEls.preview.innerHTML = "";
      prEls.preview.hidden = false;
      if (!r.ok) {
        prEls.preview.appendChild(el("div", "ksm-panel-title", "PREVIEW"));
        prEls.preview.appendChild(el("div", "ksm-set-err", r.message || "Could not build the preview."));
        return;
      }
      var lim = prLimits();
      prEls.preview.appendChild(el("div", "ksm-panel-title", "PREVIEW: THE TEXT THE AI WOULD GET"));
      prEls.preview.appendChild(el("div", "ksm-pr-histrow", r.chars + " characters, about " + r.tokens + " tokens. Uses no AI tokens."));
      if (r.chars > lim.soft) prEls.preview.appendChild(el("div", "ksm-set-err", "This prompt is long (over " + lim.soft + " characters). The chat prompt is sent with every message."));
      (r.warnings || []).forEach(function (w) { prEls.preview.appendChild(el("div", "ksm-set-err", w)); });
      var pre = el("pre");
      pre.textContent = r.text;
      prEls.preview.appendChild(pre);
    });
  }

  var lastHistory = null;
  function prRenderHistoryKeep() { if (lastHistory && !prEls.history.hidden) prRenderHistory(lastHistory); }
  function prRenderHistory(r) {
    lastHistory = r;
    prEls.history.innerHTML = "";
    prEls.history.hidden = false;
    prEls.history.appendChild(el("div", "ksm-panel-title", "VERSION HISTORY"));
    if (!r.ok) { prEls.history.appendChild(el("div", "ksm-set-err", r.message || "History is not available now.")); return; }
    if (!(r.versions || []).length) { prEls.history.appendChild(el("div", "ksm-pr-histrow", "No saved versions yet.")); return; }
    r.versions.forEach(function (v) {
      var row = el("div", "ksm-pr-histrow");
      row.appendChild(el("span", null, "Version " + v.n));
      row.appendChild(el("span", "grow", (v.saved_at ? new Date(v.saved_at).toLocaleString() : "") + (v.saved_by ? " | " + v.saved_by : "") + (v.note ? " | " + v.note : "") + " | " + v.chars + " characters"));
      var key = "restore:" + v.n;
      var b = el("button", "ksm-btn ghost" + (P.confirm === key ? " danger" : ""), P.confirm === key ? "Confirm restore?" : "Restore");
      b.type = "button";
      b.addEventListener("click", function () {
        prConfirmStep(key, b, "Restore", function () {
          callApi("prompt_restore", [P.id, v.n]).then(function (res) {
            prMsg(res.ok ? "Restored version " + v.n + " as new version " + res.version + "." : (res.message || "Could not restore."), res.ok ? "ok" : "err");
            reloadAll();
          });
        });
      });
      row.appendChild(b);
      prEls.history.appendChild(row);
    });
  }

  prEls.save.addEventListener("click", prDoSave);
  prEls.saveAs.addEventListener("click", prDoSaveAs);
  prEls.previewBtn.addEventListener("click", prDoPreview);
  prEls.historyBtn.addEventListener("click", function () {
    if (!prEls.history.hidden) { prEls.history.hidden = true; return; }
    callApi("prompt_history", [P.id]).then(prRenderHistory);
  });
  prEls.active.addEventListener("click", function () {
    callApi("prompt_set_active", [P.role, P.id]).then(function (r) {
      prMsg(r.ok ? "This prompt is now used for " + P.role.replace("_", " ") + "." : (r.message || "Could not change the prompt in use."), r.ok ? "ok" : "err");
      reloadAll();
    });
  });
  prEls.reset.addEventListener("click", function () {
    prConfirmStep("reset", prEls.reset, "Reset prompt", function () {
      callApi("prompt_reset", [P.id]).then(function (r) {
        prMsg(r.ok ? "Prompt reset to the shipped text." : (r.message || "Could not reset the prompt."), r.ok ? "ok" : "err");
        reloadAll();
      });
    });
  });
  prEls.del.addEventListener("click", function () {
    prConfirmStep("delete", prEls.del, "Delete", function () {
      var gone = P.id;
      callApi("prompt_delete", [gone]).then(function (r) {
        prMsg(r.ok ? "Prompt deleted." : (r.message || "Could not delete the prompt."), r.ok ? "ok" : "err");
        P.id = ""; P.detail = null; prEls.editor.hidden = true;
        loadPrompts();
      });
    });
  });
  prEls.addBlock.addEventListener("click", function () {
    callApi("prompt_new_block_id").then(function (r) {
      if (!r.ok || !r.id) { prMsg(r.message || "Could not add a block.", "err"); return; }
      var order = 1;
      prBlockList().forEach(function (b) { if (typeof b.order === "number" && b.order >= order) order = b.order + 1; });
      var nb = { id: r.id, title: "My block", kind: "custom", locked: false, text: "", enabled: true, modified: true, order: order };
      P.added.push(nb);
      P.edits[r.id] = { title: nb.title, text: "", enabled: true, order: order };
      prRenderEditor();
      prScheduleCheck();
    });
```
