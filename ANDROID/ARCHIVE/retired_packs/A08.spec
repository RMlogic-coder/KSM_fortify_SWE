# A8: config listener, shared settings (read), seeding. Exact slices (function maps found with grep -n "def \|class ").
# The Firebase-admin event mirror (TreeMirror, MemoryTreeCloud.listen) is NOT included: the phone's SDK delivers whole snapshots.
app/config_sync.py
app/shared_settings.py:1-82
app/shared_settings.py:137-186
app/shared_settings.py:237-251
app/shared_settings.py:313-380
app/shared_settings.py:412-442
app/shared_settings.py:584-612
app/prompt_store.py:44-50
app/prompt_store.py:335-376
app/prompt_store.py:402-502
app/prompt_store.py:521-541
app/prompt_store.py:1279-1314
tests/test_config_sync.py:1-65
tests/test_config_sync.py:173-354
tests/test_config_sync.py:582-654
