package com.ksm.central.v2.core;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * The online copy of strategy audits and screen scans (phase A11, A12 uses {@link #recordScan}): the Java twin of the desktop's RecordSync.
 * An audit goes to {@code ksm/audits/<UTC stamp>-<deviceId>}, a scan to {@code ksm/scans/<same shape>}, text only, with {@code time} (UTC, Z) and
 * {@code device}. Same outbox pattern as {@link ChatSync} (file kept in a {@link KeyValueStore}); only audit and scan paths are sent here. Never throws.
 */
public final class RecordSync {
    public static final String AUDIT_ROOT = "ksm/audits";
    public static final String SCAN_ROOT = "ksm/scans";
    public static final int MAX_TEXT = 40000;
    public static final int MAX_QUESTION = 2000;
    public static final int MAX_OUTBOX = 5000;
    public static final String AUDIT_QUESTION = "Strategy audit of the task matrix";
    static final String OUTBOX_KEY = "record_outbox";

    private final CloudStore cloud;
    private final KeyValueStore store;
    private final BooleanSupplier switchOn;
    private final String device;
    private final Clock clock;
    private final Redactor redactor;
    private final Executor executor;
    private final Object lock = new Object();
    private final Object flushLock = new Object();
    private final LinkedHashMap<String, Map<String, Object>> outbox = new LinkedHashMap<>();
    private Instant lastWhen;
    private String error = "";
    private boolean running;
    private boolean again;

    public RecordSync(CloudStore cloud, KeyValueStore store, BooleanSupplier switchOn, String deviceId, Clock clock,
                      Redactor redactor, Executor executor) {
        this.cloud = cloud;
        this.store = store;
        this.switchOn = switchOn;
        this.device = RecordKeys.isDeviceId(deviceId) ? deviceId : "";
        this.clock = clock;
        this.redactor = redactor == null ? Redactor.NONE : redactor;
        this.executor = executor;
        load();
    }

    public void start() {
        if (switchOn.getAsBoolean()) {
            kick();
        }
    }

    public boolean recordAudit(String answer) {
        return recordAudit(answer, AUDIT_QUESTION);
    }

    public boolean recordAudit(String answer, String question) {
        try {
            if (device.isEmpty() || !switchOn.getAsBoolean() || answer == null || PyValue.strip(answer).isEmpty()) {
                return false;
            }
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("question", cut(question, MAX_QUESTION));
            f.put("answer", cut(answer, MAX_TEXT));
            return queue(AUDIT_ROOT, f);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean recordScan(String question, String answer, int monitor, String model) {
        try {
            if (device.isEmpty() || !switchOn.getAsBoolean() || answer == null || PyValue.strip(answer).isEmpty()) {
                return false;
            }
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("question", cut(question, MAX_QUESTION));
            f.put("answer", cut(answer, MAX_TEXT));
            f.put("monitor", Long.valueOf(monitor));
            f.put("model", cut(model, 100));
            return queue(SCAN_ROOT, f);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public int pendingCount() {
        synchronized (lock) {
            return outbox.size();
        }
    }

    /** "off", "pending", "offline" (waiting and the last send failed) or "synced". */
    public String state() {
        if (!switchOn.getAsBoolean()) {
            return "off";
        }
        synchronized (lock) {
            return outbox.isEmpty() ? "synced" : (error.isEmpty() ? "pending" : "offline");
        }
    }

    public String lastError() {
        synchronized (lock) {
            return error;
        }
    }

    /** Sends what waits, oldest first. Blocking. */
    public void flush() {
        synchronized (flushLock) {
            if (!switchOn.getAsBoolean()) {
                return;
            }
            List<String> paths;
            synchronized (lock) {
                paths = new ArrayList<>(outbox.keySet());
            }
            for (String path : paths) {
                Map<String, Object> value;
                synchronized (lock) {
                    value = outbox.get(path);
                }
                if (value == null) {
                    continue;
                }
                try {
                    int cut = path.lastIndexOf('/');
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put(path.substring(cut + 1), new LinkedHashMap<>(value));
                    cloud.update(path.substring(0, cut), one);
                } catch (RuntimeException e) {
                    String m = redactor.redact(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                    synchronized (lock) {
                        error = m;
                    }
                    return;
                }
                synchronized (lock) {
                    if (outbox.get(path) == value) {
                        outbox.remove(path);
                    }
                    error = "";
                }
                persist();
            }
        }
    }

    private static String cut(String s, int max) {
        String t = s == null ? "" : s;
        return t.length() > max ? t.substring(0, max) : t;
    }

    private boolean queue(String root, Map<String, Object> fields) {
        Map<String, Object> value = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            Object v = e.getValue();
            value.put(e.getKey(), v instanceof String ? redactor.redact((String) v) : v);   // saved keys never reach the outbox file
        }
        String path;
        synchronized (lock) {
            Instant when = RecordKeys.uniqueUtc(lastWhen, clock.instant());   // same second: the later stamp moves forward
            lastWhen = when;
            value.put("time", RecordKeys.utcIso(clock.instant()));
            value.put("device", device);
            path = root + "/" + RecordKeys.recordKey(when, device);
            outbox.put(path, value);
            while (outbox.size() > MAX_OUTBOX) {
                outbox.remove(outbox.keySet().iterator().next());
            }
        }
        persist();
        kick();
        return true;
    }

    private void kick() {
        synchronized (lock) {
            if (running) {
                again = true;
                return;
            }
            running = true;
        }
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (true) {
                            flush();
                            synchronized (lock) {
                                if (!again) {
                                    running = false;
                                    return;
                                }
                                again = false;
                            }
                        }
                    } finally {
                        synchronized (lock) {
                            running = false;
                        }
                    }
                }
            });
        } catch (RuntimeException e) {
            synchronized (lock) {
                running = false;
            }
        }
    }

    private void persist() {
        try {
            List<Object> list = new ArrayList<>();
            synchronized (lock) {
                for (Map.Entry<String, Map<String, Object>> e : outbox.entrySet()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("path", e.getKey());
                    item.put("value", e.getValue());
                    list.add(item);
                }
            }
            store.put(OUTBOX_KEY, Json.stringify(list));
        } catch (RuntimeException e) {
            synchronized (lock) {
                error = String.valueOf(e.getMessage());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void load() {
        try {
            String raw = store.get(OUTBOX_KEY);
            Object parsed = raw == null || raw.isEmpty() ? null : Json.parse(raw);
            if (parsed instanceof List) {
                for (Object o : (List<?>) parsed) {
                    Map<?, ?> m = o instanceof Map ? (Map<?, ?>) o : null;
                    if (m != null && m.get("path") instanceof String && m.get("value") instanceof Map) {
                        String p = (String) m.get("path");
                        if (p.startsWith(AUDIT_ROOT + "/") || p.startsWith(SCAN_ROOT + "/")) {
                            outbox.put(p, (Map<String, Object>) m.get("value"));
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            outbox.clear();
        }
    }
}
