package com.ksm.central.v2.core;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * The online copy of the chat history (phase A10): the Java twin of the desktop's {@code ChatSync} plus the chat part of its
 * {@code SyncEngine} (outbox, flush, fetch_recent_chat). Every message goes to {@code ksm/chats/<session>/m000000...} with
 * {@code role, text, time, device}; "Clear context" opens a new session that starts with a {@code marker} message; at start the history
 * is loaded back to the latest marker. The outbox lives in a {@link KeyValueStore} so it survives a restart. Nothing here throws to
 * the chat: a problem is kept as text in {@link #status()}. Pure Java 8.
 */
public final class ChatSync {
    public static final String CHAT_ROOT = "ksm/chats";
    public static final int LOAD_LAST = 20;
    public static final int MAX_TEXT = 20000;
    public static final int MAX_OUTBOX = 5000;
    static final String OUTBOX_KEY = "chat_outbox";
    private static final Pattern SEGMENT = Pattern.compile("^[A-Za-z0-9_\\-:@+~]+$");

    /** What the chat gets back from {@link #loadRecent()}: lines like "User: ..." and "AI: ...", and an error text ("" = none). */
    public static final class Loaded {
        public final List<String> lines;
        public final String error;

        Loaded(List<String> lines, String error) {
            this.lines = lines;
            this.error = error;
        }
    }

    private final CloudStore cloud;
    private final KeyValueStore store;
    private final BooleanSupplier switchOn;
    private final String device;
    private final Clock clock;
    private final Redactor redactor;
    private final Executor executor;
    private final int loadLast;
    private final Object lock = new Object();
    private final Object flushLock = new Object();
    private final LinkedHashMap<String, Map<String, Object>> outbox = new LinkedHashMap<>();
    private Instant lastWhen;
    private String session;
    private int n;
    private String error = "";
    private int dropped;
    private boolean running;
    private boolean again;

    public ChatSync(CloudStore cloud, KeyValueStore store, BooleanSupplier switchOn, String deviceId, Clock clock,
                    Redactor redactor, Executor executor, int loadLast) {
        this.cloud = cloud;
        this.store = store;
        this.switchOn = switchOn;
        this.device = RecordKeys.isDeviceId(deviceId) ? deviceId : "";   // "" = unusable: nothing is queued
        this.clock = clock;
        this.redactor = redactor == null ? Redactor.NONE : redactor;
        this.executor = executor;
        this.loadLast = loadLast;
        this.session = newSessionId();
        loadOutbox();
    }

    // -- public ------------------------------------------------------------------------------

    /** The session key of the running session (it is never loaded back). */
    public String session() {
        synchronized (lock) {
            return session;
        }
    }

    /** Sends anything left in the outbox from last time (if the switch is on). */
    public void start() {
        if (on()) {
            kick();
        }
    }

    /** Queues one chat message for upload. True if queued. Never throws. */
    public boolean record(String role, String text) {
        try {
            if (!("user".equals(role) || "assistant".equals(role)) || device.isEmpty() || !on() || text == null
                    || PyValue.strip(text).isEmpty()) {
                return false;
            }
            return queue(role, text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Starts a new session that begins with a "context cleared" marker. Never throws. */
    public boolean recordClear() {
        try {
            synchronized (lock) {
                session = newSessionId();
                n = 0;
            }
            if (device.isEmpty() || !on()) {
                return false;
            }
            return queue("marker", "context cleared");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * The last {@code loadLast} messages (oldest first) as "User: ..." / "AI: ..." lines. Newest sessions first, stops at a session
     * that holds a marker (anything before the marker is dropped), skips the running session, reads old-format keys too. Empty when the
     * switch is off. Never throws.
     */
    public Loaded loadRecent() {
        try {
            if (!on()) {
                return new Loaded(new ArrayList<String>(), "");
            }
            String exclude = session();
            List<String> sessions = new ArrayList<>();
            for (String k : cloud.keys(CHAT_ROOT)) {
                if (SEGMENT.matcher(k).matches()) {
                    sessions.add(k);
                }
            }
            Collections.sort(sessions, RecordKeys.SESSION_ORDER);
            List<String[]> collected = new ArrayList<>();         // {role, text}
            for (int i = sessions.size() - 1; i >= 0; i--) {
                String sid = sessions.get(i);
                if (sid.equals(exclude)) {
                    continue;
                }
                Object raw = cloud.get(CHAT_ROOT + "/" + sid);
                if (!(raw instanceof Map)) {
                    continue;
                }
                List<String> keys = new ArrayList<>();
                for (Object k : ((Map<?, ?>) raw).keySet()) {
                    keys.add(String.valueOf(k));
                }
                Collections.sort(keys, new Comparator<String>() {
                    @Override
                    public int compare(String a, String b) {
                        return RecordKeys.compareCodePoints(a, b);
                    }
                });
                List<String[]> part = new ArrayList<>();
                boolean cleared = false;
                for (String k : keys) {
                    Object rec = ((Map<?, ?>) raw).get(k);
                    if (!(rec instanceof Map)) {
                        continue;
                    }
                    Object role = ((Map<?, ?>) rec).get("role");
                    Object text = ((Map<?, ?>) rec).get("text");
                    if ("marker".equals(role)) {
                        cleared = true;
                        part = new ArrayList<>();
                        continue;
                    }
                    if (("user".equals(role) || "assistant".equals(role)) && text instanceof String) {
                        part.add(new String[]{(String) role, redactor.redact((String) text)});
                    }
                }
                part.addAll(collected);
                collected = part;
                if (cleared || collected.size() >= loadLast) {
                    break;
                }
            }
            List<String> lines = new ArrayList<>();
            for (int i = Math.max(0, collected.size() - loadLast); i < collected.size(); i++) {
                String[] m = collected.get(i);
                lines.add(("user".equals(m[0]) ? "User: " : "AI: ") + m[1]);
            }
            return new Loaded(lines, "");
        } catch (RuntimeException e) {
            return new Loaded(new ArrayList<String>(), fail(e));
        }
    }

    /** Sends what is waiting, one message at a time, oldest first. Blocking. Never throws. */
    public void flush() {
        synchronized (flushLock) {
            try {
                if (!on()) {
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
                        Map<String, Object> one = new LinkedHashMap<>();
                        one.put(path.substring(CHAT_ROOT.length() + 1), new LinkedHashMap<>(value));
                        cloud.update(CHAT_ROOT, one);
                    } catch (CloudException e) {
                        fail(e);
                        return;
                    } catch (RuntimeException e) {
                        fail(e);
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
            } catch (RuntimeException e) {
                fail(e);
            }
        }
    }

    public int pendingCount() {
        synchronized (lock) {
            return outbox.size();
        }
    }

    /** "off", "pending", "offline" (waiting and the last send failed) or "synced". */
    public String state() {
        if (!on()) {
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

    // -- internals -----------------------------------------------------------------------------

    private boolean on() {
        return switchOn.getAsBoolean();
    }

    private String newSessionId() {
        synchronized (lock) {
            Instant when = RecordKeys.uniqueUtc(lastWhen, clock.instant());
            lastWhen = when;
            return RecordKeys.recordKey(when, device.isEmpty() ? "d-00000000" : device);
        }
    }

    private boolean queue(String role, String text) {
        String path;
        synchronized (lock) {
            path = CHAT_ROOT + "/" + session + "/" + RecordKeys.messageKey(n);
            n++;
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("role", role);
            value.put("text", redactor.redact(text));          // saved keys leave neither the phone nor the outbox file
            value.put("time", RecordKeys.utcIso(clock.instant()));
            value.put("device", device);
            outbox.remove(path);
            outbox.put(path, value);
            while (outbox.size() > MAX_OUTBOX) {
                String oldest = outbox.keySet().iterator().next();
                outbox.remove(oldest);
                dropped++;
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
                    loop();
                }
            });
        } catch (RuntimeException e) {
            synchronized (lock) {
                running = false;
            }
        }
    }

    private void loop() {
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

    private String fail(Exception e) {
        String msg = redactor.redact(e.getMessage() == null || e.getMessage().isEmpty() ? e.getClass().getSimpleName() : e.getMessage());
        synchronized (lock) {
            error = msg;
        }
        return msg;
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
            fail(e);
        }
    }

    private void loadOutbox() {
        try {
            String raw = store.get(OUTBOX_KEY);
            if (raw == null || raw.isEmpty()) {
                return;
            }
            Object parsed = Json.parse(raw);
            if (!(parsed instanceof List)) {
                return;
            }
            for (Object o : (List<?>) parsed) {
                if (o instanceof Map && ((Map<?, ?>) o).get("path") instanceof String && ((Map<?, ?>) o).get("value") instanceof Map) {
                    String path = (String) ((Map<?, ?>) o).get("path");
                    if (path.startsWith(CHAT_ROOT + "/")) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> v = (Map<String, Object>) ((Map<?, ?>) o).get("value");
                        outbox.put(path, v);
                    }
                }
            }
        } catch (RuntimeException e) {
            outbox.clear();          // a damaged outbox file must never stop the app
        }
    }
}
