package com.ksm.central.v2.core;

import java.util.Random;
import java.util.regex.Pattern;

/**
 * The id and friendly name of THIS phone, like the desktop's {@code device_identity()}:
 * id {@code d-} plus 8 lower-case hex characters, made once and kept; the name defaults to the phone model.
 * The id ends every chat, audit and scan key, so it must never change.
 */
public final class DeviceIdentity {
    private static final Pattern ID_RE = Pattern.compile("^d-[0-9a-f]{8}$");
    static final String KEY_ID = "device_id";
    static final String KEY_NAME = "device_name";

    private final KeyValueStore store;
    private final Random random;
    private final String defaultName;

    public DeviceIdentity(KeyValueStore store, Random random, String defaultName) {
        this.store = store;
        this.random = random;
        this.defaultName = defaultName;
    }

    public static boolean isValidId(String id) {
        return id != null && ID_RE.matcher(id).matches();
    }

    public static String newId(Random random) {
        byte[] b = new byte[4];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder("d-");
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    private static String cleanName(String name) {
        String n = name == null ? "" : SettingValidator.pyStrip(name);
        if (n.length() > 80) {
            n = SettingValidator.pyStrip(n.substring(0, 80));
        }
        return n;
    }

    /** The id; made and saved the first time. */
    public synchronized String deviceId() {
        String id = store.get(KEY_ID);
        if (!isValidId(id)) {
            id = newId(random);
            store.put(KEY_ID, id);
        }
        return id;
    }

    /** The friendly name; made and saved the first time. */
    public synchronized String name() {
        String name = cleanName(store.get(KEY_NAME));
        if (name.isEmpty()) {
            name = cleanName(defaultName);
            if (name.isEmpty()) {
                name = "This phone";
            }
            store.put(KEY_NAME, name);
        }
        return name;
    }

    public synchronized void setName(String name) {
        String n = cleanName(name);
        if (!n.isEmpty()) {
            store.put(KEY_NAME, n);
        }
    }
}
