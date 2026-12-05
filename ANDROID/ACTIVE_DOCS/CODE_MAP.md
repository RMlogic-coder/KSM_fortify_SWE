# Code map (Android)

**Last updated:** (set by the session)

Read THIS instead of opening Java files. One line per class: size in bytes, then its own first Javadoc sentence (auto-extracted by `tools/make_code_map.py`; rerun it at the end of a coding session). Open a file only if the phase needs it (see the phase file and STATE.md).

Package rule: `core/` = pure Java 8 APIs, no Android imports, JVM tested (`sh CODE/android/tools/run_jvm_tests.sh`). `cloud/`, `data/`, `ui/`, `util/` = Android classes, only the owner's Gradle build checks them. Python twin = the desktop module the class copies (Python wins).

## core/
- `AuditEngine.java` (1545): The desktop's StrategyOfficer: the assembled audit prompt, then the matrix JSON, one Gemini call at temperature 0.7.
- `AuditSession.java` (3089): The audit workflow of the desktop's WebAPI: one audit at a time, the result (or "[ERROR]: ...") kept as text, a finished audit queued for the online copy.
- `ChatEngine.java` (2888): The two AI passes of the desktop's AIAssistant (chat, then the strict task extraction), prompts from the PromptStore.
- `ChatSession.java` (9263): The chat workflow of the desktop's WebAPI on the phone: one message at a time (the busy guard), chat reply, and when the reply holds the trigger phrase the strict second 
- `ChatSync.java` (13928): The online copy of the chat history (phase A10): the Java twin of the desktop's ChatSync plus the chat part of its SyncEngine (outbox, flush, fetch_recent_chat).
- `CloudErrors.java` (3164): Sorts a Firebase Realtime Database error into the two kinds CloudException knows (guide section 3, item 9): a REFUSED write is final (the rules said no), everything else 
- `CloudException.java` (1071): The cloud could not be used.
- `CloudExport.java` (4866): EXPORT CLOUD DATA (phase A19): everything the online copy keeps (tasks, audits, scans, chats) as one JSON text.
- `CloudStore.java` (2173): What TaskOps needs from Firebase (the Java twin of Python's CloudStore).
- `ConfigSync.java` (6933): Hands the whole ksm/config tree to the prompt store and the shared settings (the Java twin of the desktop's ConfigSync apply step, phase A8).
- `DeviceIdentity.java` (2408): The id and friendly name of THIS phone, like the desktop's device_identity(): id d- plus 8 lower-case hex characters, made once and kept; the name defaults to the phone m
- `Escalation.java` (3730): Automatic escalation (data layout rule 7), the Java twin of escalation_for in data_store.py.
- `EscalationRunner.java` (4373): WHEN automatic escalation is saved: the Java twin of TaskStore.run_auto_escalation and _send_escalations (data_store.py).
- `FileQueueStore.java` (5921): The waiting task operations in ONE JSON file, the twin of the queue file of the desktop's TaskOps ({"version": 1, "ops": [...], "rejected": N}).
- `FirebaseConfig.java` (2500): The Firebase values the phone needs, read from the settings.
- `FirebaseValues.java` (3059): Prepares values for the Firebase SDK and reads them back.
- `GeminiClient.java` (882): What the strategy audit needs from Gemini (the Android class cloud/GeminiHttpClient and the test fakes implement it).
- `GoogleServicesImport.java` (3916): Reads the four values the phone needs out of the google-services.json file downloaded from the Firebase console.
- `GroqClient.java` (1254): What the chat needs from Groq (the Android class cloud/GroqHttpClient and the test fakes implement it).
- `Json.java` (8481): A small JSON reader and writer for values that Firebase and the cache files hold: maps (LinkedHashMap), lists, text, whole numbers (Long), other numbers (Double), boolean
- `KeyValueStore.java` (332): Tiny string store the settings sit on.
- `LogLevel.java` (995): Log levels with the same names as the desktop's LOG_LEVEL setting.
- `LogScrubber.java` (1345): Removes secrets from any text before it is logged or shown.
- `MatrixCard.java` (2785): One task as the Matrix screen draws it: a chip in its cell, a line in the URGENT NOW or TO-DO panel, and the TASK DETAILS.
- `MatrixJson.java` (3275): The matrix as the AI gets it: the Java twin of json.dumps(all_tasks(), indent=2) (ASCII-escaped, local times).
- `OpOverlay.java` (5372): Shows the waiting (not yet sent) operations on top of the last snapshot of ksm/tasks, so a change made offline is visible at once.
- `OpResult.java` (1426): What every TaskOps operation returns; no exception ever leaves the operation layer.
- `OwnerRules.java` (526): The one Firebase user the database rules trust (the same id as in database.rules.json).
- `ParsedTask.java` (727): One task the model described: the Java twin of ParsedTask in ai_assistant.py.
- `PromptAssembler.java` (25413): Builds the finished prompt of a role and guards the owner's edits: the Java twin of the prompt helpers of prompt_store.py (check_text, block_kind, _insert_blocks, _apply_
- `PromptBuilt.java` (1648): A finished prompt for one role: the Java twin of Built in prompt_store.py.
- `PromptContext.java` (619): The three settings that fill the placeholders of a prompt (USER_NAME, ASSISTANT_NAME, USER_PROFILE); the Java side of config.USER_NAME etc.
- `PromptStore.java` (71434): The phone's working copy of the shared prompts (the read side of the desktop's PromptStore, phase A8): #applySnapshot takes what Firebase holds at ksm/config/prompts and 
- `PromptTemplateException.java` (376): A prompt template that cannot be used (the Java twin of Python's PromptTemplateError); the message can be shown to the owner.
- `PromptTemplates.java` (17215): What a prompt is made of: the Java twin of prompt_templates.py (Phase 5A of the desktop).
- `PyValue.java` (3729): Small helpers that give JSON-like values the same answers Python's int(), str().strip() and json.loads(json.dumps(x)) give in the desktop code.
- `PythonSettingDefs.java` (8597): GENERATED by tools/gen_settings_defs.py from the desktop's settings_store.py.
- `QueueStore.java` (758): Where TaskOps keeps its waiting operations between runs.
- `RecordKeys.java` (5290): Keys of chat sessions, chat messages, audits and scans (twins of the Phase 6 helpers in cloud_sync.py).
- `RecordSync.java` (9411): The online copy of strategy audits and screen scans (phase A11, A12 uses #recordScan): the Java twin of the desktop's RecordSync.
- `Redactor.java` (452): Removes secrets from text that is about to leave the phone (task titles, history lines, chat text).
- `ScanEngine.java` (5190): The desktop's ScreenAnalyzer.analyze (screen_analyzer.py): screen-scan prompt (+ optional question), one image call at temperature 0.2, one retry on a transient error.
- `ScanImage.java` (809): One prepared phone image (A12): the JPEG sent to Gemini and a small local preview.
- `ScanSession.java` (5415): The scan workflow of the desktop's WebAPI (start_screen_scan, _run_screen_scan) for a phone image: one scan at a time, text result or error, a text-only online copy.
- `SecretCodec.java` (270): Turns a secret into text that is safe to keep on disk, and back.
- `ServerTime.java` (702): Builds the unmodifiable {".sv":"timestamp"} marker used by CloudStore#SERVER_TIME.
- `ServiceProbe.java` (1128): The read-only network checks behind the Settings Test buttons (A13.1).
- `ServiceTests.java` (11369): The "Test" buttons of the Settings screen: the Java twin of the desktop's settings_tests.py (same statuses and sentences) plus the single-flight runner of WebAPI.settings
- `SettingDef.java` (5196): One setting: the Java twin of the desktop's SettingDef in settings_store.py.
- `SettingDefs.java` (4501): Every setting of the app.
- `SettingGroup.java` (423): One heading of the Settings screen (same ids and titles as the desktop's GROUPS).
- `SettingValidator.java` (8577): Checks and tidies one raw value, with the same rules and the same messages as the desktop's validate_value and mask_secret.
- `SettingsListModel.java` (2264): The rows of the Settings screen (A13.2): settings grouped under their group headers in group order, narrowed by the filter box (label, key, help, group title).
- `SettingsPorter.java` (9107): Phase A15: import of .env text, backup and restore of the settings, the Java twin of the desktop's import_pairs, parse_env_text, import_env_text, export_json and import_j
- `SettingsRepository.java` (9536): Saves and reads the settings: the Java twin of the desktop's SettingsStore.
- `SharedSettings.java` (25437): The read side of the desktop's SharedSettings (phase A8): COMMON settings at ksm/config/settings/<KEY> and this device's PER-DEVICE settings at ksm/config/devices/<device
- `SyncChip.java` (3454): What the online-copy chip says: Synced, Pending N, Offline or Off.
- `SyncSummary.java` (3675): The one answer of the top-bar chip and the MOBILE SYNC panel (phase A19): the Java twin of WebAPI.get_sync_status.
- `SyncWorker.java` (1442): The periodic housekeeping of the phone's online copy: send what waits, then save automatic escalation.
- `TaskKeys.java` (3983): Task ids and history keys (twins of push_id and history_key in cloud_tasks.py); the shapes are the ones database.rules.json accepts.
- `TaskModel.java` (6537): One stored task (schema 2) as the screens will see it.
- `TaskOps.java` (34694): The operation layer for tasks in Firebase (layout v2): the Java twin of TaskOps in cloud_tasks.py.
- `TaskParser.java` (4946): Turns the model's structured "task :- ..." text into tasks: the Java twin of AIAssistant.parse_tasks.
- `TaskService.java` (8009): What the screen's buttons do: add a task, drag it to a higher cell, delete it.
- `TaskStoreCore.java` (10602): The reading side of the desktop's TaskStore (data_store.py) without any network or file code, so it can be tested on a plain JVM.
- `TimeUtil.java` (5887): Time rules of the data layout (guide section 3, item 2), the Java twin of utc_text in cloud_tasks.py and the time helpers of cloud_sync.py / data_store.py.
- `TransactionAbort.java` (363): Thrown by the function given to CloudStore#transaction: "do not write, the data is not what I expected".
- `Validation.java` (829): Result of checking one value: the desktop's Validation.
- `Warp.java` (3425): The testing time warp (Warp Days / Hours) of the desktop, the twin of TaskStore.set_time_warp and WebAPI.apply_warp.

## cloud/
- `AuthManager.java` (3917): Email and password sign-in as the owner.
- `CloudClient.java` (7547): The phone's one connection to Firebase.
- `ConfigListener.java` (4395): Phase A8: the ONE live listener on ksm/config.
- `ConnectionTest.java` (2041): The "Test connection" button: config, sign-in, owner id, then a read of ksm/meta/schema.
- `FirebaseCloudStore.java` (8411): The real CloudStore: Firebase Realtime Database, one blocking call at a time.
- `GeminiHttpClient.java` (5947): The real GeminiClient: one HTTPS call to the Gemini generateContent endpoint (key in a header, never in the URL).
- `GroqHttpClient.java` (4715): The real GroqClient: one HTTPS call to Groq's OpenAI-compatible endpoint.
- `ServiceProbeHttp.java` (4659): The real ServiceProbe (A13.1): GET requests that list or read only (no prompt, no tokens; 15 s timeout).

## data/
- `KeystoreSecretCodec.java` (2664): Encrypts secrets (API keys, the sign-in password) with an AES-256 key that lives in the Android Keystore and never leaves it.
- `PrefsKeyValueStore.java` (908): The settings' storage on the phone: one private SharedPreferences file.
- `TaskCacheFile.java` (2735): The saved copy of the tasks on the phone (one JSON file).
- `TaskRepository.java` (10297): Keeps the phone's picture of the tasks up to date, READ-ONLY (phase A4): reads the layout version, opens a live listener on ksm/tasks, keeps a saved copy for airplane mod

## ui/
- `ChatFragment.java` (5504): Phase A9: the chat screen.
- `DebugFragment.java` (5822): Phases A1 and A19: live log with the level filter, Clear view, Auto-scroll, the log file name and Share log (keys scrubbed).
- `ImagePrep.java` (4193): Phase A12: prepare_image for a phone picture: decode (sub-sampled), fix the EXIF rotation, shrink to SCREEN_MAX_WIDTH, JPEG at SCREEN_JPEG_QUALITY, plus a 640x400 preview
- `MatrixFragment.java` (28765): Phases A4 to A6: the Matrix.
- `PlaceholderFragment.java` (1508): An empty screen that names the phase which builds it.
- `PromptsFragment.java` (24490): Phase A16: the PROMPTS tab (read only; editing is A17).
- `ScanFragment.java` (9869): Phase A12: the SCREEN SCAN tab.
- `SettingsFragment.java` (24119): Phases A1 and A13.2: every setting shown on the phone under group headers, a filter box, an edit dialog (secrets: replace, reveal, delete), Test buttons for Groq, Gemini 
- `StrategyFragment.java` (3226): Phase A11: the STRATEGY tab.
- `SyncFragment.java` (8273): Phases A2 and A19: MOBILE SYNC panel (state, last sync, SYNC NOW, EXPORT CLOUD DATA, event log), Firebase status, sign-in, connection test.

## util/
- `KLog.java` (6804): The app's log: a ring buffer for the Debug screen plus a rotating file ksm.log.
- `Themes.java` (962): The four themes of the desktop (THEME setting values: scifi, saffron, slate, forest).

## (root)/
- `KsmApp.java` (26299): Application object: builds the long-lived services once and shares them with every screen.
- `MainActivity.java` (12261): One activity, one fragment per screen (shown or hidden), bottom navigation for the five main tabs.

## Tests
Test classes (`src/test/java/.../core/`) are named after the class they test. Golden files from Python are in `src/test/resources/*.json`, made by `tools/make_*_fixtures.py`. Do NOT read them; run them.

## Resources
Layouts, drawables, themes in `app/src/main/res/`. Read only the one a phase touches (`fragment_matrix.xml` for Matrix work).
