# A18: PROMPTS versions, conflicts, offline queue. Size check: about 430 Python lines (under 1,300). Java write about 600 (A17 already has _write_node/commit online path in PromptStore.commitNode; A18 adds the pending map, flush, conflicts, history, restore, prune).
# A17 limits to know: saves are refused offline (message says so); history entry is written once without retry or pruning; cache has no pending/conflict state yet. tests/test_prompt_store.py and tests/test_config_sync.py are NOT in the pack: read slices with grep -n "def test_" and sed -n a,bp.
app/prompt_store.py:402-410
app/prompt_store.py:503-520
app/prompt_store.py:911-935
app/prompt_store.py:985-1156
app/prompt_store.py:1157-1201
app/prompt_store.py:1256-1278
app/gui/web_api.py:927-932
app/gui/web_api.py:945-948
app/gui/webui/app.js:1338-1356
app/gui/webui/app.js:1468-1560
