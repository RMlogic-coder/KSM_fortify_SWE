# A13: settings screen. Full upload list is ~2,500 Python lines (OVER the ~1,300 target): split A13.1 (core: test buttons, secret reveal/replace/delete rules, validation parity) / A13.2 (the screen).
# This pack is A13.1 plus the render part of app.js. app/settings_store.py (967) and tests/test_settings_store.py (546) are NOT in it: SettingsRepository already exists (A3 to A5); read a slice with grep -n "def " + sed -n a,bp only if a rule is missing.
app/settings_tests.py
app/gui/web_api.py:682-712
app/gui/web_api.py:823-870
app/gui/webui/app.js:565-780
tests/test_settings_api.py
