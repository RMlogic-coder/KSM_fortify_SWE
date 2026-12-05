# A15: import, backup, restore. Python lines are about 1,300 (target); size check done at the end of A14.2.
# settings_store.py is NOT taken whole: only the import, history and redact parts. tests/test_settings_store.py is NOT in the pack: read a slice with grep -n "def test_" and sed -n a,bp for a rule you must match (import/backup/restore tests).
app/settings_store.py:576-612
app/settings_store.py:704-922
app/settings_store.py:924-946
app/gui/web_api.py:713-760
