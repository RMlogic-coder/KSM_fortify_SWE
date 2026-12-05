# Spec: schema 2 facts and locked decisions (reference)

Read only when STATE.md names it. Verbatim from the Android guide of 3 Nov 2026, sections 3 and 4.

## 3. What changed since the old app (these will bite if you copy it)

1. **Schema 2.** Task ids are text (Firebase push keys, plus `101` to `114` for the old tasks). History is a map `history/<key>` of `{at_ms, line}`, not an array. No `id` field inside the task.
2. **UTC everywhere.** Stored times are UTC ISO text ending in `Z` (for example `2026-11-03T18:29:59Z`). The app converts to local time only to display. A stored time without `Z` is read as India time (UTC+05:30).
3. **`updated_at` is the server clock** (`ServerValue.TIMESTAMP`) in every write that touches a task. The rules reject anything else.
4. **Write only what changed.** Use a multi-path `update`. Never `setValue` a whole existing task.
5. **`imp` and `urg` only go up.** A move is a transaction that stores `max(current, wanted)`. The rules reject a lower value.
6. **Delete is a marker** (`deleted: true` plus `updated_at`). Done is separate (`done: true` plus `done_at`; reopen writes `done: false`). Clients hide deleted tasks and grey done tasks.
7. **Auto-escalation**: 24 hours or less left means urgency 3; 7 days or less means urgency at least 2; done or deleted tasks are skipped; saved with the fixed history keys `auto-24h` and `auto-1w` so two devices leave one line.
8. **Records carry `device`.** Chat session key = `<UTC yyyymmddThhmmssZ>-<deviceId>`, messages `m000000`, `m000001`, ...; audit and scan keys = `<UTC stamp>-<deviceId>`; `device` is `d-` plus 8 hex characters and must equal the id at the end of the key. No extra fields (so no image can ever be stored).
9. **Firebase client SDK is under the rules, the desktop is not.** The desktop uses a service account and bypasses the rules; Android does not. Any malformed write from Android is rejected, which is good, but the app must handle the rejection and not retry it forever.
10. **Offline.** The Realtime Database SDK can cache and re-send plain writes, but to my knowledge transactions do not run offline and are not kept across a restart. So Android keeps its own small operation queue, in the same operation format as Python `TaskOps` (add, move, escalate, delete, done, history, fields, chat, audit). Phase A6 must verify this behaviour on a real phone before relying on it.
11. **Sign-in.** Anonymous sign-in is gone. Use email and password sign-in as the owner (easiest to set up: no SHA-1 step, no OAuth client). The app builds its Firebase options at run time, so it needs the values in `google-services.json`, imported once into Settings (or typed), plus the Email/Password provider enabled in the console. The user id of that account must equal the one in `database.rules.json`.
12. **Publishing the new rules** is required before the Android app can work (the rules file already holds your user id), and it will block the old phone app. You accepted that on 2026-11-01. Do it only at the end of A2, after the emulator tests pass on your PC.

## 4. Decisions (locked 2 Nov 2026)

- **D1 Language:** Java (language level 17), AndroidX, Material Components, classic Views.
- **D2 Sign-in: email and password.** No SHA-1 step, no OAuth client, works on any phone. You create the account in the Firebase console (Authentication, Email/Password) and type the email and password into the app's Settings once; the password is stored encrypted on the device like the API keys. **One catch to check in A0:** the rules allow only the user id `xrjnpc7fcCNxCKzqwdwXze94ds02`. If that user is an Email/Password user, use it. If it is a Google user, the new email account has a different id, so the one uid line in `database.rules.json` must change to the new id. That file is under your "do not edit" rule, so it is done only in a separate, explicit Type 1 session that you order, with the emulator tests re-run on your PC (the desktop is not affected, it uses the service account).
- **D3 Package id:** `com.ksm.central.v2`, so the old and the new app can both be installed while you test.
- **D4 Distribution:** personal signed APK on your own phone. No Google Play, no store listing.
- **D5 Prompts editor:** full and exact (blocks, locked blocks, guard rules, preview, versions, history, restore, conflicts, save as new, own blocks, reset, delete, set in use, offline queue). Built in A16 to A18.
- **D6 Keys and settings work like the desktop:** Groq and Gemini keys, models, names, switches, per-device screen settings, theme and log level are all set in Settings; Test buttons; "reveal" of a saved key; import from pasted `.env` text or a chosen file; settings backup and restore; settings history. Keys never go to Firebase.
- **D7 Firebase values at run time:** database URL, API key, app id, project id are imported from `google-services.json` with the file picker (or typed). No Google Services Gradle plugin, so no secret or Firebase file is ever inside the code or a zip.
- **D8 ROADMAP:** 6G (Capacitor) is replaced by this plan. The next Type 2 session adds a note to ROADMAP and keeps the old text visible.

