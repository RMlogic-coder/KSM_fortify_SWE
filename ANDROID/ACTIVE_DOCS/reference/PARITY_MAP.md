## 6. Full parity map: every desktop control and its Android twin

Source: `index.html`, `app.js` and `web_api.py` of the desktop. Rule: if the desktop has it, Android has it, in the phone's way. Phase numbers are in brackets.

**Top bar and banner (A19):**

- Title, live clock, theme row with the four themes, the online-copy chip (Synced, Pending N, Offline, Off) and the banner for notices.

**MATRIX (A4, A5, A6):**

- 3x3 grid with the headers VERY IMPORTANT, MODERATE, LESS IMPORTANT; task chips show the title and the remaining time; overdue and auto-escalated chips look different; the selected chip is highlighted.
- Long-press and drag a chip to a higher cell (the same "one importance step at a time" rule); a lower cell is refused.
- Side panels URGENT NOW and TO-DO, with the same selection rules as the desktop.
- ADD TASK form: title, importance 1 to 3, urgency 1 to 3, deadline date, deadline time (default 23:59:59).
- TASK DETAILS: fields, history sorted by time, delete (marker), plus done and reopen buttons (the desktop has the data but no button yet, an open item in STATE.md; Android shows done tasks greyed).
- Warp Days and Hours with "Apply Warp (testing)"; while Warp is not zero nothing is written to Firebase from escalation.
- Automatic escalation on start and while the app is open (24 hours or less: urgency 3; 7 days or less: urgency 2), saved with `auto-24h` and `auto-1w`.

**AI CHAT (A9, A10):**

- Chat display and input with SEND; the "Start New Chat (clear context)" button; the busy guard (no second send while one runs).
- Groq chat with the assembled `chat` prompt, the matrix JSON and the session history; the trigger phrase starts the strict `task_extraction` pass; the parser adds tasks through the add operation; duplicates are detected.
- Chat history uploaded when "Keep chat history online" is on; Clear context writes the marker and starts a new session; after a restart the chat loads back to the marker.

**STRATEGY (A11):**

- RUN FULL MATRIX AUDIT, the audit display, Gemini with the assembled `audit` prompt and the matrix JSON, saved to `ksm/audits` when "Keep audits and screen scans online" is on.

**SCREEN SCAN (A12):**

- Same prompt, same Gemini scan model, resize and JPEG quality from the settings, optional question box, status line, last image preview with its details, result text, text-only record in `ksm/scans`.
- Phone way: the image comes from the gallery, the camera, or the share sheet, because a phone cannot capture another app's screen. The desktop's "hide this window" and "Display" choices do not apply to a phone.

**MOBILE SYNC (A19):**

- Connection dot and text, ONLINE COPY panel with last sync, SYNC NOW, EXPORT CLOUD DATA (saved as a file you can share), the message line, the note, and the event log.
- The old phone bridge (`incoming_tasks`, `ai_responses`) is not needed: the phone is itself a full client. It is retired in your ROADMAP step 6H.

**PROMPTS (A7, A8, A16, A17, A18):**

- Role picker (chat, task extraction, audit, screen scan), status line, warnings panel, list of prompts for the role with a modified marker.
- Editor: block list; LOCKED blocks are read-only; editable blocks can be switched on or off; your own blocks (`x-` ids) with title and order; problems panel (guard rules, no key text, size limits, unknown placeholders, token estimate).
- Buttons: Save (a new version through a transaction on `version`), Save as new (with a name), Add your own block, Preview (the assembled text), History, Set in use, Reset block, Reset prompt, Delete (only if not in use; built-in prompts are never removed).
- Version history with restore, conflict banner with "keep mine" or "take theirs", offline queue with replay, pruning to `PROMPT_VERSIONS_KEEP`, seeding of shipped blocks.

**SETTINGS (A13, A14, A15):**

- Storage line, filter box, groups Identity, Groq, Gemini, Firebase, Online copy, Screen, App with every setting of the desktop that applies to a phone.
- API keys (Groq, Gemini) and the Firebase sign-in password are secret: stored encrypted on the device, never in Firebase, with reveal, replace and delete, and Test buttons for Groq, Gemini and Firebase.
- Shared settings (names, models, switches) are written to `ksm/config/settings` with the check-then-write rule and the conflict message; per-device settings go under `config/devices/<deviceId>`; the restart notice; the device name and id.
- Import .env (pasted text or a chosen file, with "replace values I already saved"), Firebase import from `google-services.json`, Backup and Restore of the settings text, settings History, and "Open folder" becomes "Share backup file".

**DEBUG LOG (A19):**

- Live log, Clear view, Auto-scroll, level filter (All, Info+, Warnings+, Errors), the log file name, key scrubbing, and a Share button.

**Not built, and why (these are not features, they are desktop machinery):** the Windows window and mouse drag mechanics, the OS keychain (replaced by the Android Keystore), the service-account file import (replaced by email sign-in), screen capture of the PC, the single-instance guard, the local `matrix_data_pro.json` file and its daily backup (Firebase is the truth; the Export button replaces the backup), and three desktop-only settings that configure those things: `DATA_FILE_NAME`, `DEBUG_UI` and `SCREEN_HIDE_DELAY`.

