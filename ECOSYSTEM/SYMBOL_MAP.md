# Symbol map: the same concern on each platform

Last updated: 2026-11-08 20:30
Made by hand on 2026-11-08 from the Android CODE_MAP, class Javadocs and the Python PROJECT_MAP. Names may be off: when a session finds a mistake it fixes the row.
Use it to write the platform hints of a CHG ("Android: `ChatEngine`") and to find where to port. WEB is empty until it exists.

| Concern | PY (`PY/CODE/app/`) | ANDROID (`ANDROID/CODE/android/app/src/main/java/com/ksm/central/v2/`) | WEB |
|---|---|---|---|
| Task store, view, escalation | `data_store.py` (`TaskStore`, `escalation_for`, `apply_op`, `view_task`) | `core/TaskStoreCore`, `TaskModel`, `MatrixCard`, `Escalation`, `EscalationRunner`, `Warp`; `data/TaskRepository`, `TaskCacheFile` | |
| Task writes, ops, offline queue | `cloud_tasks.py` (`TaskOps`, `OpResult`, `push_id`) | `core/TaskOps`, `OpResult`, `OpOverlay`, `TaskKeys`, `TaskService`, `QueueStore`, `FileQueueStore` | |
| Online copy engine, keys, time | `cloud_sync.py` (`SyncEngine`, `record_key`, `utc_*`, `FirebaseCloudStore`) | `core/CloudStore`, `RecordKeys`, `ServerTime`, `TimeUtil`, `SyncWorker`, `SyncSummary`, `SyncChip`; `cloud/FirebaseCloudStore`, `CloudClient` | |
| Chat and record saving | `chat_sync.py`, `record_sync.py` | `core/ChatSync`, `RecordSync`, `CloudExport` | |
| AI chat, trigger phrase, task parser | `ai_assistant.py` (`reply_contains_trigger`), parser in `prompt_store`/`ai_assistant` | `core/ChatEngine`, `ChatSession`, `TaskParser`, `ParsedTask`, `GroqClient`; `cloud/GroqHttpClient` | |
| Strategy audit | `strategy_officer.py` | `core/AuditEngine`, `AuditSession`, `GeminiClient`; `cloud/GeminiHttpClient`; `ui/StrategyFragment` | |
| Screen scan | `screen_analyzer.py` | `core/ScanEngine`, `ScanSession`, `ScanImage`; `ui/ScanFragment`, `ImagePrep` | |
| Settings, secrets, validation, backup | `settings_store.py` (`SettingsStore`, `SettingDef`, `mask_secret`, `redact_text`), `settings_tests.py` | `core/SettingsRepository`, `SettingDef(s)`, `SettingValidator`, `SettingsPorter`, `Redactor`, `LogScrubber`, `SecretCodec`, `ServiceTests`; `data/KeystoreSecretCodec`, `PrefsKeyValueStore`; `ui/SettingsFragment` | |
| Shared and per-device settings, listener | `shared_settings.py` (`SharedSettings`), `config_sync.py` (`ConfigSync`, `get_hub`) | `core/SharedSettings`, `ConfigSync`; `cloud/ConfigListener` | |
| Prompt blocks and library | `prompt_templates.py` (`TASK_TRIGGER_PHRASE`, `assemble`, `fill`), `prompt_store.py` (`PromptStore`), `prompt_use.py` | `core/PromptTemplates`, `PromptAssembler`, `PromptBuilt`, `PromptContext`, `PromptStore`; `ui/PromptsFragment`; `KsmApp.assembledPrompt` | |
| Firebase access, sign-in | `firebase_app.py`, `firebase_bridge.py` (service account) | `cloud/AuthManager`, `CloudClient`, `ConnectionTest` (email and password) | |
| UI shell | `gui/main_window.py`, `gui/web_api.py`, `gui/webui/*` | `MainActivity`, `ui/MatrixFragment`, `ChatFragment`, `SyncFragment`, `DebugFragment`, `util/Themes` | |
| Logging | `logger.py` | `util/KLog`, `core/LogLevel` | |
| Desktop-only machinery | `single_instance.py`, `migration_v2.py` | none (nothing to build) | |
| Android-only machinery | none | `core/RegexFlags` (Android regex limits), `data/*` storage, `core/GoogleServicesImport` | |
