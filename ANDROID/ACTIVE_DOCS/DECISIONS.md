# Decisions log

Why choices were made. One entry each, newest last. Never delete; add `Superseded by D###` instead.
Format: `D### | date | decision | reason | alternatives rejected`. D001-D008 are the locked decisions of 2026-11-02 (old "D1 to D8"), text shortened from `reference/SPEC_SCHEMA2_AND_DECISIONS.md`.

- D001 | 2026-11-02 | Java (language level 17), AndroidX, Material Components, classic Views | owner decision | other stacks not recorded
- D002 | 2026-11-02 | Sign-in with email and password as the owner (account made in the Firebase console, typed once into Settings, stored encrypted) | no SHA-1 step, no OAuth client, works on any phone; the account's uid must equal the one in `database.rules.json` | Google sign-in, anonymous sign-in (gone)
- D003 | 2026-11-02 | Package id `com.ksm.central.v2` | old and new app can be installed together while testing | reusing the old id
- D004 | 2026-11-02 | Personal signed APK on the owner's phone; no Google Play | single owner | store listing
- D005 | 2026-11-02 | Prompts editor full and exact (blocks, locked blocks, guard rules, preview, versions, history, restore, conflicts, save as new, own blocks, reset, delete, set in use, offline queue); built in A16-A18 | parity with the desktop | a reduced editor
- D006 | 2026-11-02 | Keys and settings work like the desktop (Settings, Test buttons, reveal, import `.env`, backup and restore, history); keys never go to Firebase | parity and safety | keys in Firebase
- D007 | 2026-11-02 | Firebase values (database URL, API key, app id, project id) imported at run time from `google-services.json` via the file picker; no Google Services Gradle plugin | no secret or Firebase file ever inside code or a zip | plugin with the file in the project
- D008 | 2026-11-02 | The desktop ROADMAP item 6G (Capacitor) is replaced by this native plan | owner decision | wrapping the web app
- D009 | 2026-11-08 | Project moved to the pipeline template as `ANDROID/` inside the KSM_ECOSYSTEM master; Android-specific rules (verification levels, gotchas, ecosystem duty) are in PROJECT_RULES.md, no separate Android template | the pipeline is language-neutral; the platform layer is a rules file | an Android-specific template (ED010)
- D010 | 2026-11-08 | `SPEC_PYTHON/` copy dropped; this scope reads `PY/CODE` read-only | the copies were identical (only PY/CODE/data differs) and copies drift (ED007) | keeping a frozen copy
