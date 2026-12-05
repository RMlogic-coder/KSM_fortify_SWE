package com.ksm.central.v2.core;

import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Hands the whole {@code ksm/config} tree to the prompt store and the shared settings (the Java twin of the desktop's {@code ConfigSync}
 * apply step, phase A8). The Android side opens the ONE live listener ({@code cloud/ConfigListener}) and calls {@link #onTree} with
 * each full snapshot; only the newest snapshot waiting is applied, on the executor's thread, so the connection is never held up.
 * A snapshot whose prompts part (or settings part) did not change is not applied again. Each layer applies only while its own switch
 * is on. Pure Java; {@link #seedAll} blocks, so call it from a background thread.
 */
public final class ConfigSync {
    /** The switches: a layer reads and seeds only while this says so (switch on and Firebase configured). */
    public interface Gate {
        boolean promptsOn();

        boolean settingsOn();
    }

    /** Called after settings were applied, with the keys (the app re-reads what depends on them). */
    public interface AppliedListener {
        void onApplied(java.util.List<String> settingKeys);
    }

    private final PromptStore prompts;
    private final SharedSettings shared;
    private final Gate gate;
    private final String deviceId;
    private final Executor executor;
    private final Object lock = new Object();
    private Object waiting;
    private boolean hasWaiting;
    private boolean running;
    private String lastPrompts;
    private String lastSettings;
    private long events;
    private long lastEventMs;
    private String error = "";
    private AppliedListener listener;

    public ConfigSync(PromptStore prompts, SharedSettings shared, Gate gate, String deviceId, Executor executor) {
        this.prompts = prompts;
        this.shared = shared;
        this.gate = gate;
        this.deviceId = deviceId;
        this.executor = executor;
    }

    public void setAppliedListener(AppliedListener l) {
        this.listener = l;
    }

    /** A new full snapshot of {@code ksm/config} (null = the node is empty). Cheap: the work runs on the executor. */
    public void onTree(Object tree) {
        synchronized (lock) {
            events++;
            lastEventMs = System.currentTimeMillis();
            waiting = tree;
            hasWaiting = true;
            if (running) {
                return;                                  // the running loop picks up the newest one
            }
            running = true;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        });
    }

    private void loop() {
        while (true) {
            Object tree;
            synchronized (lock) {
                if (!hasWaiting) {
                    running = false;
                    return;
                }
                tree = waiting;
                waiting = null;
                hasWaiting = false;
            }
            apply(tree);
        }
    }

    @SuppressWarnings("unchecked")
    void apply(Object treeObj) {
        try {
            Map<String, Object> tree = treeObj instanceof Map ? (Map<String, Object>) treeObj : java.util.Collections.<String, Object>emptyMap();
            if (gate.promptsOn()) {
                String part = Json.stringify(pair(tree.get("prompts"), tree.get("prompt_active")));
                if (!part.equals(lastPrompts)) {
                    prompts.applySnapshot(tree.get("prompts"), tree.get("prompt_active"));
                    lastPrompts = part;
                }
            }
            if (gate.settingsOn()) {
                Object devices = tree.get("devices");
                Object mine = devices instanceof Map ? ((Map<String, Object>) devices).get(deviceId) : null;
                Object mineSettings = mine instanceof Map ? ((Map<String, Object>) mine).get("settings") : null;
                String part = Json.stringify(pair(tree.get("settings"), mineSettings));
                if (!part.equals(lastSettings)) {
                    SharedSettings.Result r = shared.applySnapshot(tree.get("settings"), devices);
                    lastSettings = part;
                    if (!r.applied.isEmpty() && listener != null) {
                        listener.onApplied(r.applied);
                    }
                }
            }
        } catch (RuntimeException e) {
            synchronized (lock) {
                error = "Could not apply the configuration from Firebase: " + e.getMessage();
            }
        }
    }

    private static Object pair(Object a, Object b) {
        java.util.List<Object> l = new java.util.ArrayList<>();
        l.add(a);
        l.add(b);
        return l;
    }

    /** Forget what was applied last (after a reconnect the next snapshot is applied in full). */
    public void forgetLast() {
        synchronized (lock) {
            lastPrompts = null;
            lastSettings = null;
        }
    }

    /**
     * Seeds what is missing in Firebase (prompts, then settings), each only while its switch is on. Blocking. Returns "" when all went
     * well, otherwise the problem in a sentence. Never throws.
     */
    public String seedAll(CloudStore cloud, String who) {
        String problem = "";
        try {
            if (gate.promptsOn()) {
                prompts.seed(cloud, who);
            }
            if (gate.settingsOn()) {
                shared.register(cloud);
                shared.flush(cloud, who);                // edits made offline go first, then the missing keys are seeded
                shared.seed(cloud, who);
            }
        } catch (RuntimeException e) {
            problem = e.getMessage() == null || e.getMessage().isEmpty() ? e.getClass().getSimpleName() : e.getMessage();
        }
        synchronized (lock) {
            error = problem;
        }
        return problem;
    }

    /** Sends the settings edits that wait (A14.1), only while the settings switch is on. Blocking; never throws. */
    public void flushSettings(CloudStore cloud, String who) {
        try {
            if (gate.promptsOn()) {
                prompts.flush(cloud);                         // A16/A18: saves and "in use" choices that wait
            }
            if (gate.settingsOn()) {
                shared.flush(cloud, who);
            }
        } catch (RuntimeException e) {
            synchronized (lock) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        }
    }

    public long events() {
        synchronized (lock) {
            return events;
        }
    }

    public long lastEventMs() {
        synchronized (lock) {
            return lastEventMs;
        }
    }

    public String error() {
        synchronized (lock) {
            return error;
        }
    }
}
