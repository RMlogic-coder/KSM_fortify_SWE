package com.ksm.central.v2.core;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

/**
 * The read side of the desktop's {@code SharedSettings} (phase A8): COMMON settings at {@code ksm/config/settings/<KEY>} and this
 * device's PER-DEVICE settings at {@code ksm/config/devices/<deviceId>/settings/<KEY>} are applied to the local settings (Firebase wins),
 * and {@link #seed} writes this phone's value for a key only where Firebase has none. LOCAL-ONLY and SECRET settings are never read
 * from or written to Firebase. A14.1 adds the write side: a local edit is saved locally at once and queued; {@link #flush} sends it in a
 * transaction that checks {@code updated_at} is still the one this phone last saw; if another client changed it meanwhile, their value
 * wins, is applied here, and a notice is kept ({@link #notices()}). Offline edits wait in a small state store and survive a restart.
 * Pure Java.
 */
public final class SharedSettings {
    public static final String COMMON_ROOT = PromptStore.CONFIG_ROOT + "/settings";
    public static final String DEVICES_ROOT = PromptStore.CONFIG_ROOT + "/devices";
    public static final int MAX_VALUE_CHARS = 2000;

    private final SettingsRepository settings;
    private final PromptAssembler secretTest;
    private final String deviceId;
    private final List<Map<String, Object>> notices = new ArrayList<>();
    private List<String> warnings = new ArrayList<>();
    private final ThreadLocal<Boolean> applying = new ThreadLocal<>();
    private final Map<String, Long> seen = new LinkedHashMap<>();
    private final Map<String, String> seenValue = new LinkedHashMap<>();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private long seq;
    private BooleanSupplier switchOn = () -> true;
    private Clock clock = Clock.systemUTC();
    private KeyValueStore stateStore;
    private Runnable sendHook;
    private String lastError = "";
    private Supplier<String> deviceName = () -> "This phone";
    private LongConsumer retryHook;
    private long retryDelayMs;
    public static final long RETRY_FIRST_MS = 30000L;
    public static final long RETRY_MAX_MS = 300000L;
    private boolean attached;
    public static final int MAX_NOTICES = 50;
    static final String STATE_KEY = "shared_settings_state";

    private static final class Pending {
        String value;
        long base;
        long seq;
    }

    /** What one {@link #flush} did. */
    public static final class FlushResult {
        public int sent;
        public int conflicts;
        public String error = "";
    }

    public SharedSettings(SettingsRepository settings, PromptAssembler secretTest, String deviceId) {
        this.settings = settings;
        this.secretTest = secretTest;
        this.deviceId = deviceId;
    }

    /** What one snapshot did: the keys applied, the ones needing a restart, and the warnings. */
    public static final class Result {
        public final List<String> applied = new ArrayList<>();
        public final List<String> restart = new ArrayList<>();
        public final List<String> conflicts = new ArrayList<>();
        public final List<String> warnings = new ArrayList<>();
    }

    /** COMMON first, then PER-DEVICE, in schema order; secrets and the phone-only keys are never shared. */
    public static List<String> shareableKeys() {
        List<String> keys = new ArrayList<>(SettingDefs.keysWithScope(SettingDef.SCOPE_COMMON));
        keys.addAll(SettingDefs.keysWithScope(SettingDef.SCOPE_PER_DEVICE));
        List<String> out = new ArrayList<>();
        for (String k : keys) {
            SettingDef d = SettingDefs.find(k);
            if (d != null && !d.isSecret() && !d.androidOnly) {
                out.add(k);
            }
        }
        return out;
    }

    /** True while a value that came from Firebase is being saved (A9 uses it to not send it back up). */
    public boolean isApplyingFromCloud() {
        return Boolean.TRUE.equals(applying.get());
    }

    /** The "Keep settings online" switch ({@code SYNC_SETTINGS}); off means nothing is queued or sent. Default: on. */
    public void setSwitch(BooleanSupplier s) {
        this.switchOn = s;
    }

    public void setClock(Clock c) {
        this.clock = c;
    }

    /** Called (on the editing thread) after an edit was queued: the app uses it to run {@link #flush} on the io thread. */
    public void setSendHook(Runnable r) {
        this.sendHook = r;
    }

    /** Keeps the waiting edits and the notices across a restart. Call once, before {@link #attach}. */
    public synchronized void setStateStore(KeyValueStore s) {
        this.stateStore = s;
        loadState();
    }

    public void setDeviceName(Supplier<String> n) {
        this.deviceName = n;
    }

    /** After a failed send the app is asked to call {@link #flush} again after this many milliseconds (30 s, 60 s ... 300 s). */
    public void setRetryHook(LongConsumer h) {
        this.retryHook = h;
    }

    /**
     * Writes this device's entry: name, kind and {@code last_seen} (server clock), like the desktop's register(). Only while the switch
     * is on. Returns "" or the problem in a sentence; never throws.
     */
    public String register(CloudStore cloud) {
        if (!enabled()) {
            return "";
        }
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", deviceName.get());
            m.put("kind", "android");
            m.put("last_seen", CloudStore.SERVER_TIME);
            cloud.update(DEVICES_ROOT + "/" + deviceId, m);
            return "";
        } catch (RuntimeException e) {
            return e.getMessage() == null || e.getMessage().isEmpty() ? e.getClass().getSimpleName() : e.getMessage();
        }
    }

    /** One line per notice for the Settings screen, empty when there is none. */
    public synchronized String noticeText() {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> n : notices) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(n.get("key")).append(": your value \"").append(n.get("mine")).append("\" was replaced by \"")
                    .append(n.get("theirs")).append("\" changed elsewhere.");
        }
        return sb.toString();
    }

    private boolean enabled() {
        try {
            return switchOn.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Starts watching the settings for edits made on this phone. Safe to call twice. */
    public void attach() {
        synchronized (this) {
            if (attached) {
                return;
            }
            attached = true;
        }
        settings.addListener(new SettingsRepository.Listener() {
            @Override
            public void onSettingsChanged(List<String> keys) {
                onLocalChange(keys);
            }
        });
    }

    void onLocalChange(List<String> keys) {
        if (isApplyingFromCloud()) {
            return;                                       // our own write of a value that came from Firebase
        }
        try {
            if (keys.contains("SYNC_SETTINGS") && enabled()) {
                fireHook();                               // just switched on: catch up
                return;
            }
            if (!enabled()) {
                return;
            }
            Set<String> allowed = new LinkedHashSet<>(shareableKeys());
            boolean queued = false;
            for (String k : keys) {
                if (allowed.contains(k) && queue(k)) {
                    queued = true;
                }
            }
            if (queued) {
                persist();
                fireHook();
            }
        } catch (RuntimeException e) {
            // a settings listener must never break the edit
        }
    }

    private void fireHook() {
        Runnable r = sendHook;
        if (r != null) {
            r.run();
        }
    }

    private synchronized boolean queue(String key) {
        String value = settings.get(key);
        seq++;
        Pending p = pending.get(key);
        if (p != null) {
            p.value = value;                              // several offline edits: the last value, the first base
            p.seq = seq;
            return true;
        }
        if (value.equals(seenValue.get(key))) {
            return false;                                 // same as Firebase already
        }
        p = new Pending();
        p.value = value;
        p.base = seen.containsKey(key) ? seen.get(key) : 0L;
        p.seq = seq;
        pending.put(key, p);
        return true;
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    public synchronized List<String> pendingKeys() {
        List<String> k = new ArrayList<>(pending.keySet());
        Collections.sort(k);
        return k;
    }

    public synchronized String lastError() {
        return lastError;
    }

    private String where(String key) {
        SettingDef d = SettingDefs.find(key);
        if (d == null || d.isSecret()) {
            return null;
        }
        if (SettingDef.SCOPE_COMMON.equals(d.scope)) {
            return COMMON_ROOT + "/" + key;
        }
        if (SettingDef.SCOPE_PER_DEVICE.equals(d.scope)) {
            return DEVICES_ROOT + "/" + deviceId + "/settings/" + key;
        }
        return null;
    }

    /** (ok, tidy value) or (false, reason): used before anything is sent and before anything from Firebase is accepted. */
    private Validation checkValue(String key, Object value) {
        if (!(value instanceof String)) {
            return Validation.fail("the value is not text");
        }
        String v = (String) value;
        if (v.codePointCount(0, v.length()) > MAX_VALUE_CHARS) {
            return Validation.fail("the value is too long to share");
        }
        if (secretTest.secretsIn(v)) {
            return Validation.fail("the value looks like an API key");
        }
        Validation r = SettingValidator.validate(SettingDefs.find(key), v);
        return r.ok ? r : Validation.fail(r.error == null || r.error.isEmpty() ? "the value is not valid" : r.error);
    }

    /**
     * Takes {@code ksm/config/settings} and {@code ksm/config/devices} and applies every valid COMMON value and every valid PER-DEVICE
     * value of THIS device. Any other key is ignored with a warning, whatever it holds. Never throws.
     */
    @SuppressWarnings("unchecked")
    public Result applySnapshot(Object common, Object devices) {
        Result out = new Result();
        try {
            Set<String> commonOk = new LinkedHashSet<>(SettingDefs.keysWithScope(SettingDef.SCOPE_COMMON));
            Set<String> deviceOk = new LinkedHashSet<>(SettingDefs.keysWithScope(SettingDef.SCOPE_PER_DEVICE));
            Object mine = devices instanceof Map ? ((Map<String, Object>) devices).get(deviceId) : null;
            Object mineSettings = mine instanceof Map ? ((Map<String, Object>) mine).get("settings") : null;
            Object[] sources = {common, mineSettings};
            Set<?>[] allowed = {commonOk, deviceOk};
            String[] labels = {"common", "this device"};
            for (int i = 0; i < 2; i++) {
                if (!(sources[i] instanceof Map)) {
                    continue;
                }
                for (Map.Entry<String, Object> e : ((Map<String, Object>) sources[i]).entrySet()) {
                    if (!allowed[i].contains(e.getKey())) {
                        out.warnings.add(e.getKey() + ": ignored, it is not a " + labels[i] + " setting");
                        continue;
                    }
                    applyOne(e.getKey(), e.getValue(), out);
                }
            }
        } catch (RuntimeException e) {
            out.warnings.add("settings from Firebase could not be read: " + e.getMessage());
        }
        synchronized (this) {
            warnings = new ArrayList<>(out.warnings);
        }
        persist();
        return out;
    }

    @SuppressWarnings("unchecked")
    private void applyOne(String key, Object nodeObj, Result out) {
        if (!(nodeObj instanceof Map) || !(((Map<String, Object>) nodeObj).get("updated_at") instanceof Number)) {
            out.warnings.add(key + ": ignored, the stored entry is not in the expected shape");
            return;
        }
        Validation v = checkValue(key, ((Map<String, Object>) nodeObj).get("value"));
        if (!v.ok) {
            out.warnings.add(key + ": ignored, " + v.error);
            return;
        }
        long at = ((Number) ((Map<String, Object>) nodeObj).get("updated_at")).longValue();
        synchronized (this) {
            Pending pend = pending.get(key);
            if (pend != null) {
                if (at == pend.base) {
                    return;                               // nothing new in Firebase: my edit still waits to go up
                }
                pending.remove(key);
                if (!v.value.equals(pend.value)) {        // changed elsewhere meanwhile: theirs wins, I am told
                    addNotice(key, pend.value, v.value);
                    out.conflicts.add(key);
                }
            }
            seen.put(key, at);
            seenValue.put(key, v.value);
        }
        if (v.value.equals(settings.get(key))) {
            return;
        }
        Validation saved;
        applying.set(Boolean.TRUE);
        try {
            saved = settings.set(key, v.value);
        } finally {
            applying.remove();
        }
        if (saved.ok) {
            out.applied.add(key);
            if (SettingDefs.find(key).restart) {
                out.restart.add(key);
            }
        } else {
            out.warnings.add(key + ": could not be saved here (" + saved.error + ")");
        }
    }

    /**
     * Writes this phone's value for every shareable setting that does NOT exist in Firebase yet. Never overwrites. Returns the number
     * of writes; may throw {@link CloudException}.
     */
    public int seed(CloudStore cloud, final String who) {
        int written = 0;
        for (String key : shareableKeys()) {
            String path = where(key);
            Validation v = checkValue(key, settings.get(key));
            if (path == null || !v.ok || isPending(key)) {
                continue;
            }
            final String value = v.value;
            CloudStore.TxResult r = cloud.transaction(path, new CloudStore.TxFunction() {
                @Override
                public Object apply(Object current) {
                    if (current != null) {
                        throw new TransactionAbort();            // it exists: never overwrite
                    }
                    Map<String, Object> node = new LinkedHashMap<>();
                    node.put("value", value);
                    node.put("updated_at", CloudStore.SERVER_TIME);
                    node.put("updated_by", who);
                    return node;
                }
            });
            written += r.committed ? 1 : 0;
        }
        return written;
    }

    private synchronized boolean isPending(String key) {
        return pending.containsKey(key);
    }

    private static String clip(String t) {
        return t.length() > 300 ? t.substring(0, 300) : t;
    }

    private String hide(String t) {
        return secretTest.secretsIn(t) ? "(hidden: looks like a key)" : t;
    }

    private void addNotice(String key, String mine, String theirs) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("key", key);
        n.put("mine", clip(hide(mine)));
        n.put("theirs", clip(hide(theirs)));
        n.put("at_ms", clock.millis());
        notices.add(n);
        while (notices.size() > MAX_NOTICES) {
            notices.remove(0);
        }
    }

    /** Edits that lost to another client's value: {key, mine, theirs, at_ms}, oldest first. */
    public synchronized List<Map<String, Object>> notices() {
        return Collections.unmodifiableList(new ArrayList<>(notices));
    }

    public int dismissNotices() {
        int n;
        synchronized (this) {
            n = notices.size();
            notices.clear();
        }
        persist();
        return n;
    }

    /**
     * Sends every edit that waits. A setting that another client changed meanwhile is not sent: their value wins and a notice is kept.
     * Stops at the first cloud failure (the rest stays queued). Never throws. Blocking: run it off the main thread.
     */
    public FlushResult flush(CloudStore cloud, String who) {
        FlushResult r = new FlushResult();
        if (!enabled()) {
            return r;
        }
        List<String> todo = pendingKeys();
        for (String key : todo) {
            Pending entry;
            synchronized (this) {
                Pending cur = pending.get(key);
                if (cur == null) {
                    continue;
                }
                entry = new Pending();
                entry.value = cur.value;
                entry.base = cur.base;
                entry.seq = cur.seq;
            }
            try {
                String outcome = sendOne(cloud, who, key, entry);
                if ("sent".equals(outcome)) {
                    r.sent++;
                } else if ("conflict".equals(outcome)) {
                    r.conflicts++;
                }
            } catch (RuntimeException e) {
                r.error = e.getMessage() == null || e.getMessage().isEmpty() ? e.getClass().getSimpleName() : e.getMessage();
                break;
            }
        }
        long delay = 0;
        synchronized (this) {
            lastError = r.error;
            if (r.error.isEmpty()) {
                retryDelayMs = 0;
            } else {
                retryDelayMs = retryDelayMs <= 0 ? RETRY_FIRST_MS : Math.min(RETRY_MAX_MS, retryDelayMs * 2);
                delay = retryDelayMs;
            }
        }
        persist();
        LongConsumer h = retryHook;
        if (delay > 0 && h != null) {
            h.accept(delay);
        }
        return r;
    }

    private void dropIfSame(String key, long s) {
        synchronized (this) {
            Pending cur = pending.get(key);
            if (cur != null && cur.seq == s) {
                pending.remove(key);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private String sendOne(CloudStore cloud, final String who, String key, Pending entry) {
        String path = where(key);
        Validation v = checkValue(key, entry.value);
        if (path == null || !v.ok) {
            dropIfSame(key, entry.seq);                   // never send it; the local value stays as it is
            synchronized (this) {
                warnings.add(key + ": not shared, " + (v.ok ? "it may not be stored online" : v.error));
            }
            return "skipped";
        }
        final String value = v.value;
        final long base = entry.base;
        CloudStore.TxResult tx = cloud.transaction(path, new CloudStore.TxFunction() {
            @Override
            public Object apply(Object current) {
                if (current instanceof Map && ((Map<String, Object>) current).get("updated_at") instanceof Number
                        && ((Number) ((Map<String, Object>) current).get("updated_at")).longValue() != base) {
                    throw new TransactionAbort();         // changed elsewhere since this phone last saw it
                }
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("value", value);
                node.put("updated_at", CloudStore.SERVER_TIME);
                node.put("updated_by", who);
                return node;
            }
        });
        if (!tx.committed) {
            Object theirs = tx.value instanceof Map ? tx.value : cloud.get(path);
            return lost(key, entry, theirs);
        }
        Object at = tx.value instanceof Map ? ((Map<String, Object>) tx.value).get("updated_at") : null;
        if (!(at instanceof Number)) {                    // the SDK may hand back the server-clock marker, not the time
            Object fresh = cloud.get(path);
            at = fresh instanceof Map ? ((Map<String, Object>) fresh).get("updated_at") : null;
        }
        synchronized (this) {
            seen.put(key, at instanceof Number ? ((Number) at).longValue() : 0L);
            seenValue.put(key, value);
            Pending later = pending.get(key);
            if (later != null && later.seq != entry.seq && at instanceof Number) {
                later.base = ((Number) at).longValue();   // edited again while this send ran: builds on what was just written
            }
        }
        dropIfSame(key, entry.seq);
        return "sent";
    }

    @SuppressWarnings("unchecked")
    private String lost(String key, Pending entry, Object theirsObj) {
        Map<String, Object> theirs = theirsObj instanceof Map ? (Map<String, Object>) theirsObj : null;
        if (theirs == null || !(theirs.get("updated_at") instanceof Number)) {
            synchronized (this) {                         // damaged node: overwrite it on the next send
                Pending cur = pending.get(key);
                if (cur != null) {
                    cur.base = 0;
                }
            }
            return "retry";
        }
        Validation ok = checkValue(key, theirs.get("value"));
        if (!ok.ok) {                                     // their value is not usable: keep mine, send it over theirs next time
            synchronized (this) {
                Pending cur = pending.get(key);
                if (cur != null) {
                    cur.base = ((Number) theirs.get("updated_at")).longValue();
                }
            }
            return "retry";
        }
        applyOne(key, theirs, new Result());              // sees the pending edit with an older base: theirs wins, notice added
        persist();
        return "conflict";
    }

    // ---- state (offline edits and notices survive a restart) ----
    @SuppressWarnings("unchecked")
    private synchronized void loadState() {
        try {
            String text = stateStore == null ? null : stateStore.get(STATE_KEY);
            if (text == null || text.isEmpty()) {
                return;
            }
            Object o = Json.parse(text);
            if (!(o instanceof Map)) {
                return;
            }
            Map<String, Object> m = (Map<String, Object>) o;
            Object p = m.get("pending");
            if (p instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) p).entrySet()) {
                    Object v = e.getValue();
                    if (v instanceof Map && shareableKeys().contains(e.getKey())) {
                        Map<String, Object> pm = (Map<String, Object>) v;
                        if (pm.get("value") instanceof String && pm.get("base") instanceof Number) {
                            Pending pd = new Pending();
                            pd.value = (String) pm.get("value");
                            pd.base = ((Number) pm.get("base")).longValue();
                            pd.seq = ++seq;
                            pending.put(e.getKey(), pd);
                        }
                    }
                }
            }
            Object n = m.get("notices");
            if (n instanceof List) {
                for (Object x : (List<Object>) n) {
                    if (x instanceof Map) {
                        notices.add(new LinkedHashMap<>((Map<String, Object>) x));
                    }
                }
            }
        } catch (RuntimeException e) {
            pending.clear();                              // a damaged state file is ignored, the local values stay
            notices.clear();
        }
    }

    private void persist() {
        KeyValueStore st = stateStore;
        if (st == null) {
            return;
        }
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> p = new LinkedHashMap<>();
            List<Map<String, Object>> n;
            synchronized (this) {
                for (Map.Entry<String, Pending> e : pending.entrySet()) {
                    Map<String, Object> pm = new LinkedHashMap<>();
                    pm.put("value", e.getValue().value);
                    pm.put("base", e.getValue().base);
                    p.put(e.getKey(), pm);
                }
                n = new ArrayList<>(notices);
            }
            m.put("pending", p);
            m.put("notices", n);
            st.put(STATE_KEY, Json.stringify(m));
        } catch (RuntimeException e) {
            // best effort: the edit itself is already saved locally
        }
    }

    public synchronized List<String> warnings() {
        return Collections.unmodifiableList(new ArrayList<>(warnings));
    }
}
