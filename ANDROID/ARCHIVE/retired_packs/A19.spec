# A19: top bar, banner, online copy panel (MOBILE SYNC), debug log. Size check: about 450 Python lines (under 1,300). Android already has SyncFragment (A2), DebugFragment (A1), SyncChip, KLog and a notices banner in Settings: check what each lacks against this list first (EXPORT CLOUD DATA, SYNC NOW, event log, log file name, Share log, banner, clock and theme row are the likely gaps).
# tests/test_*.py are NOT in the pack; read a slice with grep -n "def test_" and sed -n a,bp.
app/gui/web_api.py:140-246
app/gui/web_api.py:591-606
app/gui/webui/app.js:250-310
app/gui/webui/app.js:529-575
app/logger.py:33-141
