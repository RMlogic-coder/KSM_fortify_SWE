package com.ksm.central.v2.core;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Saves and reads the settings: the Java twin of the desktop's {@code SettingsStore}.
 * A saved value wins, otherwise the default (phase A15 adds the .env import). Plain values are kept as text;
 * secrets go through the {@link SecretCodec} (Android Keystore) and are never kept in plain text on disk.
 * Every set, delete and reveal leaves one line in the local settings history. Pure Java, no Android imports.
 */
public final class SettingsRepository {
    public static final String SOURCE_STORE = "store";
    public static final String SOURCE_DEFAULT = "default";

    private static final String PREFIX_PLAIN = "v:";
    private static final String PREFIX_SECRET = "s:";
    private static final String KEY_HISTORY = "history";
    private static final int HISTORY_MAX_LINES = 300;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** Called with the changed keys after a save or delete. */
    public interface Listener {
        void onSettingsChanged(List<String> keys);
    }

    /** One setting as it is right now. {@code shown} is safe to display (secrets are masked). */
    public static final class Entry {
        public final String key;
        public final String value;
        public final String source;
        public final SettingDef def;
        public final String shown;

        Entry(String key, String value, String source, SettingDef def, String shown) {
            this.key = key;
            this.value = value;
            this.source = source;
            this.def = def;
            this.shown = shown;
        }
    }

    private final KeyValueStore store;
    private final SecretCodec codec;
    private final Clock clock;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, String> secretCache = new HashMap<>();
    private String problem = "";

    public SettingsRepository(KeyValueStore store, SecretCodec codec, Clock clock) {
        this.store = store;
        this.codec = codec;
        this.clock = clock;
    }

    private static SettingDef need(String key) {
        SettingDef d = SettingDefs.find(key);
        if (d == null) {
            throw new IllegalArgumentException("Unknown setting: " + key);
        }
        return d;
    }

    /** Text about a secret that could not be read (for example after a restore onto another phone); empty when fine. */
    public synchronized String problem() {
        return problem;
    }

    private String secretValue(String key) {
        if (secretCache.containsKey(key)) {
            return secretCache.get(key);
        }
        String stored = store.get(PREFIX_SECRET + key);
        String plain = "";
        if (stored != null && !stored.isEmpty()) {
            try {
                plain = codec.decrypt(stored);
            } catch (Exception e) {
                problem = "Could not read the saved " + key + " (" + e.getClass().getSimpleName()
                        + "). Enter it again in Settings.";
                plain = "";
            }
        }
        secretCache.put(key, plain);
        return plain;
    }

    public synchronized Entry resolve(String key) {
        SettingDef d = need(key);
        String value;
        String source;
        if (d.isSecret()) {
            String sv = secretValue(key);
            if (!sv.isEmpty()) {
                value = sv;
                source = SOURCE_STORE;
            } else {
                value = d.defaultValue;
                source = SOURCE_DEFAULT;
            }
        } else {
            String stored = store.get(PREFIX_PLAIN + key);
            if (stored != null) {
                value = stored;
                source = SOURCE_STORE;
            } else {
                value = d.defaultValue;
                source = SOURCE_DEFAULT;
            }
        }
        String shown = d.isSecret() ? SettingValidator.maskSecret(value) : value;
        return new Entry(key, value, source, d, shown);
    }

    public String get(String key) {
        return resolve(key).value;
    }

    public boolean getBool(String key) {
        return "true".equals(get(key));
    }

    public int getInt(String key) {
        try {
            return Integer.parseInt(get(key));
        } catch (NumberFormatException e) {
            return Integer.parseInt(need(key).defaultValue);
        }
    }

    public synchronized boolean hasStored(String key) {
        SettingDef d = need(key);
        if (d.isSecret()) {
            return !secretValue(key).isEmpty();
        }
        return store.get(PREFIX_PLAIN + key) != null;
    }

    /** Every setting, secrets included (as the desktop's snapshot does). Never log or upload this. */
    public Map<String, String> snapshot() {
        Map<String, String> out = new LinkedHashMap<>();
        for (SettingDef d : SettingDefs.ALL) {
            out.put(d.key, get(d.key));
        }
        return out;
    }

    /** Every secret in use, for the log scrubber. */
    public List<String> secretValues() {
        List<String> out = new ArrayList<>();
        for (String k : SettingDefs.secretKeys()) {
            String v = get(k);
            if (v != null && v.length() >= 6) {
                out.add(v);
            }
        }
        return out;
    }

    public Validation set(String key, String raw) {
        SettingDef d = SettingDefs.find(key);
        if (d == null) {
            return Validation.fail("Unknown setting: " + key);
        }
        Validation result = SettingValidator.validate(d, raw);
        if (!result.ok) {
            return result;
        }
        synchronized (this) {
            String sourceBefore = resolve(key).source;
            try {
                if (d.isSecret()) {
                    store.put(PREFIX_SECRET + key, codec.encrypt(result.value));
                    secretCache.put(key, result.value);
                } else {
                    store.put(PREFIX_PLAIN + key, result.value);
                }
            } catch (Exception e) {
                return Validation.fail("Could not save: " + e.getMessage());
            }
            audit("set", key, d.isSecret() ? "secret updated" : "source was " + sourceBefore);
        }
        notifyChanged(Collections.singletonList(key));
        return result;
    }

    public Validation delete(String key) {
        SettingDef d = SettingDefs.find(key);
        if (d == null) {
            return Validation.fail("Unknown setting: " + key);
        }
        synchronized (this) {
            if (d.isSecret()) {
                store.remove(PREFIX_SECRET + key);
                secretCache.remove(key);
            } else {
                store.remove(PREFIX_PLAIN + key);
            }
            audit("delete", key, "");
        }
        notifyChanged(Collections.singletonList(key));
        return Validation.ok("");
    }

    /** The full secret for the edit box. Leaves a line in the history. */
    public synchronized String reveal(String key) {
        SettingDef d = need(key);
        if (!d.isSecret()) {
            throw new IllegalArgumentException("Only secrets can be revealed.");
        }
        String value = get(key);
        audit("reveal", key, "");
        return value;
    }

    // -- history ---------------------------------------------------------------------------------------------

    private void audit(String action, String key, String note) {
        StringBuilder pad = new StringBuilder(action);
        while (pad.length() < 7) {
            pad.append(' ');
        }
        String line = (LocalDateTime.now(clock).format(STAMP) + " | " + pad + " | " + key + " | " + note);
        line = line.replaceAll("[ |]+$", "");
        String old = store.get(KEY_HISTORY);
        List<String> lines = new ArrayList<>();
        if (old != null && !old.isEmpty()) {
            Collections.addAll(lines, old.split("\n"));
        }
        lines.add(line);
        while (lines.size() > HISTORY_MAX_LINES) {
            lines.remove(0);
        }
        store.put(KEY_HISTORY, String.join("\n", lines));
    }

    /** Newest first. */
    public synchronized List<String> history(int limit) {
        String old = store.get(KEY_HISTORY);
        List<String> lines = new ArrayList<>();
        if (old != null && !old.isEmpty()) {
            Collections.addAll(lines, old.split("\n"));
        }
        int from = Math.max(0, lines.size() - limit);
        List<String> tail = new ArrayList<>(lines.subList(from, lines.size()));
        Collections.reverse(tail);
        return tail;
    }

    // -- listeners -------------------------------------------------------------------------------------------

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyChanged(List<String> keys) {
        for (Listener l : listeners) {
            try {
                l.onSettingsChanged(keys);
            } catch (RuntimeException ignored) {
                // a broken listener must never stop a save
            }
        }
    }
}
