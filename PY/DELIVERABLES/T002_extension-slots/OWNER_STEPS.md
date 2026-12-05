# T002 owner steps: publish the new Firebase rules (once)

Last updated: 2026-11-09 16:45

What changed: the rules file now accepts versioned `ext` modules (per task and per owner). It is a strict superset of the rules you confirmed live on 2026-11-09, so the old Android app keeps working after you publish it. Nothing in the apps uses `ext` yet (that starts with T003), so there is no hurry; publish before you use the new desktop of Phase 7.

Steps (Claude never publishes rules):
1. Firebase console, your project, Realtime Database, Rules tab.
2. Paste the whole content of `database.rules.NEW.json` (this folder, same as `CODE/firebase/database.rules.json`) over the existing rules.
3. Click Publish.
4. Optional but best: before step 2, on the PC run the real emulator test once: `cd CODE/firebase/rules_tests && npm install && npm test` (needs Java; it downloads the emulator once). It was NOT run in the session that built this (no download possible there). The local simulator run was 134 of 134.
5. After publishing, check the old phone app still signs in, shows tasks and drags one. Tell the next session what you saw (that is the owner check, L3).

If you skip publishing: the desktop still works (it uses the service account, which bypasses the rules) but nothing is guarded and Android cannot use `ext`.
