# A16: PROMPTS screen (read, preview, set in use). Size check: about 800 Python lines (under the target). PromptStore.java (A8) already has the read side; check what is missing first.
# Editing, saving, history, restore, delete are A17 and are NOT in this pack. tests/test_prompts_api.py (302) is NOT in the pack: read a slice with grep -n "def test_" and sed -n a,bp for a rule you must match.
app/prompt_store.py:542-600
app/prompt_store.py:770-830
app/prompt_store.py:1235-1275
app/gui/web_api.py:894-908
app/gui/web_api.py:913-916
app/gui/web_api.py:942-944
app/gui/web_api.py:952-975
app/gui/webui/app.js:1214-1305
app/gui/webui/app.js:1306-1337
