package com.ksm.central.v2;

import android.app.Application;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.ksm.central.v2.cloud.AuthManager;
import com.ksm.central.v2.cloud.CloudClient;
import com.ksm.central.v2.cloud.ConfigListener;
import com.ksm.central.v2.core.ConfigSync;
import com.ksm.central.v2.core.DeviceIdentity;
import com.ksm.central.v2.core.PromptAssembler;
import com.ksm.central.v2.core.PromptContext;
import com.ksm.central.v2.core.PromptStore;
import com.ksm.central.v2.core.PromptTemplates;
import com.ksm.central.v2.core.SharedSettings;
import com.ksm.central.v2.core.EscalationRunner;
import com.ksm.central.v2.core.FileQueueStore;
import com.ksm.central.v2.core.SettingDefs;
import com.ksm.central.v2.core.SettingsRepository;
import com.ksm.central.v2.core.SyncWorker;
import com.ksm.central.v2.data.KeystoreSecretCodec;
import com.ksm.central.v2.cloud.FirebaseCloudStore;
import com.ksm.central.v2.core.LogScrubber;
import com.ksm.central.v2.core.Redactor;
import com.ksm.central.v2.core.TaskOps;
import com.ksm.central.v2.core.TaskService;
import com.ksm.central.v2.core.Warp;
import com.ksm.central.v2.data.PrefsKeyValueStore;
import com.ksm.central.v2.data.TaskCacheFile;
import com.ksm.central.v2.data.TaskRepository;
import com.ksm.central.v2.util.KLog;

import java.io.File;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Collection;
import java.util.List;

/** Application object: builds the long-lived services once and shares them with every screen. */
public class KsmApp extends Application {
    private static KsmApp instance;

    public SettingsRepository settings;
    public DeviceIdentity device;
    public CloudClient cloud;
    public AuthManager auth;
    public TaskRepository tasks;
    public TaskOps taskOps;
    public TaskService taskService;
    /** The testing time warp (Warp Days / Hours): the Matrix works with real time plus this; while it is not zero nothing is escalated online. */
    public Warp warp;
    public EscalationRunner escalation;
    public SyncWorker syncWorker;
    /** Phase A8: the shared prompts and settings of the desktop, read live from ksm/config (null if the shipped template asset could not be loaded). */
    public PromptAssembler promptAssembler;
    public PromptStore promptStore;
    public SharedSettings sharedSettings;
    public ConfigSync configSync;
    public ConfigListener configListener;
    /** Phase A9: the AI chat (null if the prompt templates could not be loaded). */
    public com.ksm.central.v2.core.ChatSession chat;
    private final ExecutorService chatIo = Executors.newSingleThreadExecutor();
    private final ExecutorService chatSyncIo = Executors.newSingleThreadExecutor();   // A10: sends chat records, never blocks the chat
    public com.ksm.central.v2.core.ChatSync chatSync;
    private final ExecutorService auditIo = Executors.newSingleThreadExecutor();
    private final ExecutorService recordSyncIo = Executors.newSingleThreadExecutor();
    public com.ksm.central.v2.core.RecordSync recordSync;
    public com.ksm.central.v2.core.AuditSession audit;   // A11
    public com.ksm.central.v2.core.ScanSession scan;     // A12
    public com.ksm.central.v2.core.ServiceTests serviceTests;   // A13.1: the Settings Test buttons (A13.2 draws them)
    public final ExecutorService scanIo = Executors.newSingleThreadExecutor();
    /** An image shared to the app, waiting for the SCREEN SCAN tab to take it (A12). */
    public volatile android.net.Uri pendingScanUri;
    public volatile String pendingChatText;   // A20: text shared to the app, waits for the CHAT tab
    /** The count of refused changes saved in the queue file at start (the screen shows only the ones refused since). */
    public int refusedAtStart;
    /** One background thread for everything that talks to Firebase and blocks (task writes). Never block the main thread. */
    public final ExecutorService io = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.ScheduledExecutorService retryTimer = Executors.newSingleThreadScheduledExecutor();

    public static KsmApp get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        KLog.init(new File(getFilesDir(), "logs"));
        installCrashLogger();

        PrefsKeyValueStore prefs = new PrefsKeyValueStore(this, "ksm_settings");
        settings = new SettingsRepository(prefs, new KeystoreSecretCodec(), Clock.systemDefaultZone());
        device = new DeviceIdentity(new PrefsKeyValueStore(this, "ksm_device"), new SecureRandom(), Build.MODEL);

        cloud = new CloudClient(this, settings);
        auth = new AuthManager(cloud, settings);
        serviceTests = new com.ksm.central.v2.core.ServiceTests(settings, new com.ksm.central.v2.cloud.ServiceProbeHttp(cloud, auth, settings),
                Executors.newCachedThreadPool());
        tasks = new TaskRepository(cloud, new TaskCacheFile(new File(getFilesDir(), "tasks_cache.json")), ZoneId.systemDefault());
        FileQueueStore queueStore = new FileQueueStore(new File(getFilesDir(), "task_ops_queue.json"));
        taskOps = new TaskOps(new FirebaseCloudStore(cloud), queueStore, new Redactor() {
            @Override
            public String redact(String text) {
                return LogScrubber.redact(text, settings.secretValues());      // a pasted key never leaves the phone in a title
            }
        }, null, null);
        if (!queueStore.problem().isEmpty()) {
            KLog.w("Queue", queueStore.problem());
        }
        refusedAtStart = taskOps.status().rejected;
        if (taskOps.pendingCount() > 0) {
            KLog.i("Queue", taskOps.pendingCount() + " waiting change(s) loaded from the file; they are sent when Firebase can be reached");
        }
        taskOps.setUnreachableReason(new java.util.function.Supplier<String>() {
            @Override
            public String get() {
                return tasks.unreachableReason();
            }
        });
        taskOps.setListener(new TaskOps.Listener() {
            @Override
            public void onEvent(String text) {
                KLog.i("Queue", text);
            }
        });
        taskService = new TaskService(tasks.core(), taskOps, ZoneId.systemDefault());
        warp = new Warp();
        escalation = new EscalationRunner(tasks.core(), taskOps, warp, null);
        syncWorker = new SyncWorker(taskOps, escalation);
        cloud.addListener(new CloudClient.Listener() {
            @Override
            public void onCloudChanged() {
                if (configListener != null) {
                    configListener.kick();
                }
                if (cloud.isConnected()) {
                    runHousekeeping();                                     // changes that waited for the connection go out now
                }
            }
        });
        tasks.addListener(new TaskRepository.Listener() {
            @Override
            public void onTasksChanged() {
                runHousekeeping();                                         // a new snapshot may hold tasks that must be escalated
            }
        });

        startConfig();

        KLog.setSecretSource(new KLog.SecretSource() {
            @Override
            public Collection<String> secrets() {
                return settings.secretValues();
            }
        });
        KLog.setMinLevel(settings.get(SettingDefs.LOG_LEVEL));
        settings.addListener(new SettingsRepository.Listener() {
            @Override
            public void onSettingsChanged(List<String> keys) {
                if (keys.contains(SettingDefs.LOG_LEVEL)) {
                    KLog.setMinLevel(settings.get(SettingDefs.LOG_LEVEL));
                }
                if (configListener != null && (keys.contains("SYNC_PROMPTS") || keys.contains("SYNC_SETTINGS")
                        || keys.contains(SettingDefs.ENABLE_FIREBASE) || keys.contains(SettingDefs.FIREBASE_DATABASE_URL))) {
                    io.execute(new Runnable() {
                        @Override
                        public void run() {
                            configListener.kick();
                        }
                    });
                }
            }
        });

        KLog.i("App", "KSM Central " + BuildConfig.VERSION_NAME + " starting on Android " + Build.VERSION.RELEASE
                + " (" + Build.MANUFACTURER + " " + Build.MODEL + "), device " + device.deviceId());
        if (settings.getBool(SettingDefs.ENABLE_FIREBASE)) {
            String problem = cloud.ensure();
            if (!problem.isEmpty()) {
                KLog.w("App", problem);
            }
        }
        if (!settings.problem().isEmpty()) {
            KLog.w("App", settings.problem());
        }
        tasks.start();
        if (configListener != null) {
            io.execute(new Runnable() {
                @Override
                public void run() {
                    configListener.kick();
                }
            });
        }
        main.postDelayed(housekeepingTimer, HOUSEKEEPING_MS);
    }

    /** Loads the shipped prompt template asset once and starts the live configuration (phase A8). Never throws. */
    private void startConfig() {
        try {
            java.io.InputStream in = getAssets().open("prompt_templates.json");
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
            in.close();
            PromptTemplates templates = PromptTemplates.fromJson(new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));
            promptAssembler = new PromptAssembler(templates, new java.util.function.Supplier<Collection<String>>() {
                @Override
                public Collection<String> get() {
                    return settings.secretValues();
                }
            });
            promptStore = new PromptStore(promptAssembler, new PrefsKeyValueStore(this, "ksm_prompts"), Clock.systemUTC());
            promptStore.setSwitches(new java.util.function.BooleanSupplier() {
                @Override
                public boolean getAsBoolean() {
                    return switchOn("SYNC_PROMPTS");
                }
            }, new java.util.function.BooleanSupplier() {
                @Override
                public boolean getAsBoolean() {
                    return !settings.get(SettingDefs.FIREBASE_DATABASE_URL).trim().isEmpty();
                }
            });
            promptStore.setKeepVersions(new java.util.function.IntSupplier() {
                @Override
                public int getAsInt() {
                    try {
                        return Math.min(200, Math.max(5, (int) Double.parseDouble(settings.get("PROMPT_VERSIONS_KEEP"))));
                    } catch (RuntimeException e) {
                        return 30;
                    }
                }
            });
            promptStore.attachCloud(new FirebaseCloudStore(cloud), new java.util.function.Supplier<String>() {
                @Override
                public String get() {
                    return "android:" + device.deviceId();
                }
            });
            sharedSettings = new SharedSettings(settings, promptAssembler, device.deviceId());
            sharedSettings.setSwitch(new java.util.function.BooleanSupplier() {
                @Override
                public boolean getAsBoolean() {
                    return switchOn("SYNC_SETTINGS");
                }
            });
            sharedSettings.setStateStore(new PrefsKeyValueStore(this, "ksm_shared_settings"));
            final ConfigSync.Gate gate = new ConfigSync.Gate() {
                @Override
                public boolean promptsOn() {
                    return switchOn("SYNC_PROMPTS");
                }

                @Override
                public boolean settingsOn() {
                    return switchOn("SYNC_SETTINGS");
                }
            };
            configSync = new ConfigSync(promptStore, sharedSettings, gate, device.deviceId(), io);
            final FirebaseCloudStore settingsCloud = new FirebaseCloudStore(cloud);
            final String settingsWho = "android:" + device.deviceId();
            configListener = new ConfigListener(cloud, configSync, gate, new FirebaseCloudStore(cloud), io, settingsWho);
            sharedSettings.setSendHook(new Runnable() {
                @Override
                public void run() {
                    io.execute(new Runnable() {
                        @Override
                        public void run() {
                            configSync.flushSettings(settingsCloud, settingsWho);
                        }
                    });
                }
            });
            sharedSettings.setDeviceName(new java.util.function.Supplier<String>() {
                @Override
                public String get() {
                    return device.name();
                }
            });
            sharedSettings.setRetryHook(new java.util.function.LongConsumer() {
                @Override
                public void accept(long delayMs) {
                    retryTimer.schedule(new Runnable() {
                        @Override
                        public void run() {
                            io.execute(new Runnable() {
                                @Override
                                public void run() {
                                    configSync.flushSettings(settingsCloud, settingsWho);
                                }
                            });
                        }
                    }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            });
            sharedSettings.attach();
            com.ksm.central.v2.core.ChatEngine engine = new com.ksm.central.v2.core.ChatEngine(
                    new com.ksm.central.v2.cloud.GroqHttpClient(settings), promptStore, settings);
            chat = new com.ksm.central.v2.core.ChatSession(engine, taskService, new java.util.function.Supplier<String>() {
                @Override
                public String get() {
                    return com.ksm.central.v2.core.MatrixJson.of(tasks.cards(java.time.Instant.now(), taskOps), ZoneId.systemDefault());
                }
            }, settings, chatIo, Clock.systemDefaultZone(), ZoneId.systemDefault(), new com.ksm.central.v2.core.Redactor() {
                @Override
                public String redact(String text) {
                    return LogScrubber.redact(text, settings.secretValues());
                }
            });
            chatSync = new com.ksm.central.v2.core.ChatSync(new FirebaseCloudStore(cloud), new PrefsKeyValueStore(this, "ksm_chat_outbox"),
                    new java.util.function.BooleanSupplier() {
                        @Override
                        public boolean getAsBoolean() {
                            return switchOn("SYNC_CHAT");
                        }
                    }, device.deviceId(), Clock.systemUTC(), new com.ksm.central.v2.core.Redactor() {
                        @Override
                        public String redact(String text) {
                            return LogScrubber.redact(text, settings.secretValues());
                        }
                    }, chatSyncIo, com.ksm.central.v2.core.ChatSync.LOAD_LAST);
            chat.attachSync(chatSync);
            chatSync.start();
            chat.restoreHistory();
            final java.util.function.Supplier<String> matrixSupplier = new java.util.function.Supplier<String>() {
                @Override
                public String get() {
                    return com.ksm.central.v2.core.MatrixJson.of(tasks.cards(java.time.Instant.now(), taskOps), ZoneId.systemDefault());
                }
            };
            final com.ksm.central.v2.core.Redactor recRedactor = new com.ksm.central.v2.core.Redactor() {
                @Override
                public String redact(String text) {
                    return LogScrubber.redact(text, settings.secretValues());
                }
            };
            recordSync = new com.ksm.central.v2.core.RecordSync(new FirebaseCloudStore(cloud), new PrefsKeyValueStore(this, "ksm_record_outbox"),
                    new java.util.function.BooleanSupplier() {
                        @Override
                        public boolean getAsBoolean() {
                            return switchOn("SYNC_AUDITS_SCANS");
                        }
                    }, device.deviceId(), Clock.systemUTC(), recRedactor, recordSyncIo);
            recordSync.start();
            audit = new com.ksm.central.v2.core.AuditSession(new com.ksm.central.v2.core.AuditEngine(
                    new com.ksm.central.v2.cloud.GeminiHttpClient(settings), promptStore, settings), matrixSupplier, auditIo, recRedactor, recordSync);
            scan = new com.ksm.central.v2.core.ScanSession(new com.ksm.central.v2.core.ScanEngine(
                    new com.ksm.central.v2.cloud.GeminiHttpClient(settings), promptStore, settings, new com.ksm.central.v2.core.ScanEngine.Sleeper() {
                        @Override
                        public void sleep(long millis) {
                            try {
                                Thread.sleep(millis);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    }), settings, scanIo, recRedactor, recordSync);
            KLog.i("Config", "Prompt templates loaded (version " + templates.templateVersion() + ")");
        } catch (Exception e) {
            KLog.e("Config", "Could not load the shipped prompt templates; shared prompts are off", e);
        }
    }

    private boolean switchOn(String key) {
        return settings.getBool(key) && settings.getBool(SettingDefs.ENABLE_FIREBASE)
                && !settings.get(SettingDefs.FIREBASE_DATABASE_URL).trim().isEmpty();
    }

    /** Sends the waiting "in use" prompt choices (A16) on the background thread. */
    public void flushPromptChoices() {
        if (configSync == null) {
            return;
        }
        final ConfigSync cs = configSync;
        io.execute(new Runnable() {
            @Override
            public void run() {
                cs.flushSettings(new FirebaseCloudStore(cloud), "android:" + device.deviceId());
            }
        });
    }

    /** The prompt of a role as the phone would send it now (A8 debug print; the AI features of later phases call the same). */
    public String assembledPrompt(String role) {
        if (promptStore == null) {
            return "(prompt templates not loaded)";
        }
        com.ksm.central.v2.core.PromptBuilt b = promptStore.build(role, new PromptContext(settings.get("USER_NAME"),
                settings.get("ASSISTANT_NAME"), settings.get("USER_PROFILE")));
        StringBuilder sb = new StringBuilder();
        sb.append("role ").append(role).append(" | prompt ").append(b.promptId).append(" | source ").append(b.source)
                .append(b.fellBack ? " | FELL BACK" : "").append(" | ").append(b.asMap().get("chars")).append(" chars\n");
        for (String w : b.warnings) {
            sb.append("warning: ").append(w).append('\n');
        }
        return sb.append("-----\n").append(b.text).toString();
    }

    private static final long HOUSEKEEPING_MS = 30_000L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean housekeepingQueued = new AtomicBoolean(false);
    private final Runnable housekeepingTimer = new Runnable() {
        @Override
        public void run() {
            runHousekeeping();
            if (configListener != null) {
                configListener.kick();
            }
            main.postDelayed(this, HOUSEKEEPING_MS);
        }
    };

    /**
     * Sends the waiting changes and saves automatic escalation, on the background thread. Called every 30 seconds while the app
     * process lives, when the connection comes back, when a new task snapshot arrives and when Warp is applied. Calls that arrive
     * while one is already queued are merged into it.
     */
    public void runHousekeeping() {
        if (syncWorker == null || !housekeepingQueued.compareAndSet(false, true)) {
            return;
        }
        io.execute(new Runnable() {
            @Override
            public void run() {
                housekeepingQueued.set(false);
                syncWorker.tick();
                if (configSync != null && promptStore != null && ((Long) promptStore.status().get("pending")) > 0) {
                    configSync.flushSettings(new FirebaseCloudStore(cloud), "android:" + device.deviceId());   // A18: waiting prompt saves
                }
            }
        });
    }

    /** A19: the one answer of the top-bar chip and the MOBILE SYNC panel (twin of WebAPI.get_sync_status). Never throws. */
    public com.ksm.central.v2.core.SyncSummary syncSummary() {
        java.util.List<com.ksm.central.v2.core.SyncSummary.Part> parts = new java.util.ArrayList<>();
        long lastMs = 0;
        try {
            com.ksm.central.v2.core.SyncChip chip = tasks.syncChip(taskOps);
            parts.add(new com.ksm.central.v2.core.SyncSummary.Part("tasks", chip.state, !chip.state.equals("off"),
                    taskOps.pendingCount(), chip.state.equals("offline") ? scrub(tasks.unreachableReason()) : ""));
            lastMs = taskOps.status().lastSyncMs;
            if (chatSync != null) {
                parts.add(new com.ksm.central.v2.core.SyncSummary.Part("chat", chatSync.state(), switchOn("SYNC_CHAT"),
                        chatSync.pendingCount(), scrub(chatSync.lastError())));
            }
            if (recordSync != null) {
                parts.add(new com.ksm.central.v2.core.SyncSummary.Part("records", recordSync.state(), switchOn("SYNC_AUDITS_SCANS"),
                        recordSync.pendingCount(), scrub(recordSync.lastError())));
            }
            if (promptStore != null) {
                java.util.Map<String, Object> st = promptStore.status();
                String s = String.valueOf(st.get("state"));
                String mapped = s.equals("offline") ? "offline" : s.equals("pending") || s.equals("starting") ? "pending"
                        : s.equals("off") || s.equals("no_firebase") ? "off" : "synced";
                int pend = ((Long) st.get("pending")).intValue() + (sharedSettings == null ? 0 : sharedSettings.pendingCount());
                parts.add(new com.ksm.central.v2.core.SyncSummary.Part("config", mapped, !mapped.equals("off"), pend,
                        scrub(String.valueOf(st.get("last_error")))));
            }
        } catch (RuntimeException e) {
            KLog.w("Sync", "Could not read the sync status: " + e.getClass().getSimpleName());
        }
        return com.ksm.central.v2.core.SyncSummary.compute(parts, lastMs, ZoneId.systemDefault());
    }

    /** A20: the status never shows a saved key (twin of redact_text on last_error; test_sync_api status_never_shows_a_saved_key). */
    private String scrub(String text) {
        return LogScrubber.redact(text == null ? "" : text, settings.secretValues());
    }

    /** A19: SYNC NOW. Sends everything that waits (tasks, settings, prompts here; chat and records on their own threads). */
    public void syncNow() {
        KLog.i("Sync", "SYNC NOW pressed");
        runHousekeeping();
        if (configListener != null) {
            configListener.kick();
        }
        final com.ksm.central.v2.core.ChatSync cs = chatSync;
        final com.ksm.central.v2.core.RecordSync rs = recordSync;
        io.execute(new Runnable() {
            @Override
            public void run() {
                if (cs != null) {
                    cs.flush();
                }
                if (rs != null) {
                    rs.flush();
                }
            }
        });
    }

    /** A19: EXPORT CLOUD DATA. Reads on the background thread, answers on the main thread. Keys are removed from the text. */
    public void exportCloudData(final java.util.function.Consumer<com.ksm.central.v2.core.CloudExport.Result> done) {
        io.execute(new Runnable() {
            @Override
            public void run() {
                final com.ksm.central.v2.core.CloudExport.Result r = com.ksm.central.v2.core.CloudExport.run(
                        new FirebaseCloudStore(cloud), new Redactor() {
                            @Override
                            public String redact(String text) {
                                return LogScrubber.redact(text, settings.secretValues());
                            }
                        }, Clock.systemDefaultZone());
                KLog.i("Sync", r.ok ? "Cloud data exported (" + r.counts + ")" : "Export failed: " + r.error);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        done.accept(r);
                    }
                });
            }
        });
    }

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    KLog.e("Crash", "Uncaught exception in " + t.getName(), e);
                } catch (Throwable ignored) {
                    // nothing more to do
                }
                if (previous != null) {
                    previous.uncaughtException(t, e);
                }
            }
        });
    }
}
