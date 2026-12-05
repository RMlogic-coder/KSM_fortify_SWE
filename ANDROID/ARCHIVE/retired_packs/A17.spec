# A17: PROMPTS editor (edit, validate, save, save as new, own blocks, reset block/prompt, delete). Size check: about 560 Python lines (under 1,300); expect a Java write near 800: split A17.1 core (save/reset/delete/validate in PromptStore + tests) and A17.2 (editor UI) if needed.
# History and restore, and conflict resolution (resolve_conflict, restore) are NOT in this pack unless the phase file asks; PromptAssembler.applyChanges (A8) already holds _apply_changes. tests/test_prompt_store.py is NOT in the pack: read a slice with grep -n "def test_" and sed -n a,bp.
app/prompt_store.py:627-702
app/prompt_store.py:820-1065
app/prompt_store.py:1202-1234
app/gui/web_api.py:869-877
app/gui/web_api.py:909-912
app/gui/web_api.py:917-926
app/gui/web_api.py:933-940
app/gui/web_api.py:949-951
app/gui/webui/app.js:1146-1213
app/gui/webui/app.js:1357-1467
