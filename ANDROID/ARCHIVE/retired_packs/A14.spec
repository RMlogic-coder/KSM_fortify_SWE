# A14: shared and per-device settings (write). All four upload files are 2,197 Python lines (OVER the ~1,300 target): this pack is A14.1 (shared_settings.py, config_sync.py, test_config_scopes.py = 1,257 lines). tests/test_shared_settings.py (940) is NOT in it: read a slice with grep -n "def test_" and sed -n a,bp only for a rule you must match. SharedSettings.java and ConfigSync.java already exist (read side, A6/A9 to A10): check what is missing before writing.
app/shared_settings.py
app/config_sync.py
tests/test_config_scopes.py
