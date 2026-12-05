package com.ksm.central.v2.core;

import java.security.SecureRandom;
import java.util.function.DoubleSupplier;
import java.util.regex.Pattern;

/**
 * Task ids and history keys (twins of {@code push_id} and {@code history_key} in {@code cloud_tasks.py}); the shapes are the
 * ones {@code database.rules.json} accepts.
 */
public final class TaskKeys {
    /** A task id: letters, digits, "_" and "-", 1 to 40 characters. */
    public static final Pattern ID = Pattern.compile("^[A-Za-z0-9_\\-]{1,40}$");
    /** A normal history key: {@code h<13 digits>-<4 of a-z0-9>}. */
    public static final Pattern HISTORY_KEY = Pattern.compile("^h[0-9]{13}-[a-z0-9]{4}$");
    public static final String AUTO_24H = "auto-24h";
    public static final String AUTO_1W = "auto-1w";
    /** The only history keys of automatic escalation. */
    public static final String[] AUTO_KEYS = {AUTO_24H, AUTO_1W};

    private static final String PUSH_CHARS = "-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz";
    private static final String KEY_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final String ORDERED_CHARS = "0123456789abcdefghijklmnopqrstuvwxyz";
    private static final int SEQ_SIZE = 36 * 36 * 36 * 36;
    private static final SecureRandom SECURE = new SecureRandom();
    private static final Object SEQ_LOCK = new Object();
    private static int seq = SECURE.nextInt(SEQ_SIZE / 2);

    private TaskKeys() {
    }

    public static boolean isValidId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static boolean isAutoKey(String key) {
        return AUTO_24H.equals(key) || AUTO_1W.equals(key);
    }

    /**
     * A Firebase-style push key: 8 characters from the time (so keys sort by creation) and 12 random characters. Unique even
     * when made offline on two devices; never "max(id)+1".
     */
    public static String pushId(long nowMs, DoubleSupplier rand) {
        DoubleSupplier rnd = rand != null ? rand : new DoubleSupplier() {
            @Override
            public double getAsDouble() {
                return SECURE.nextDouble();
            }
        };
        char[] head = new char[8];
        long n = nowMs;
        for (int i = 7; i >= 0; i--) {
            head[i] = PUSH_CHARS.charAt((int) (n % 64));
            n /= 64;
        }
        StringBuilder sb = new StringBuilder(20).append(head);
        for (int i = 0; i < 12; i++) {
            sb.append(PUSH_CHARS.charAt(((int) (rnd.getAsDouble() * 64)) % 64));
        }
        return sb.toString();
    }

    /**
     * {@code h<13-digit ms>-<4 of a-z0-9>}. With no {@code rand} the last four characters COUNT UP within one run, so two
     * entries made in the same millisecond on this phone sort in the order they were made. With {@code rand} (tests) they are random.
     */
    public static String historyKey(long atMs, DoubleSupplier rand) {
        StringBuilder sb = new StringBuilder("h");
        String ms = Long.toString(atMs);
        for (int i = ms.length(); i < 13; i++) {
            sb.append('0');
        }
        sb.append(ms).append('-');
        if (rand != null) {
            for (int i = 0; i < 4; i++) {
                sb.append(KEY_CHARS.charAt(((int) (rand.getAsDouble() * 36)) % 36));
            }
        } else {
            int value;
            synchronized (SEQ_LOCK) {
                seq = (seq + 1) % SEQ_SIZE;
                value = seq;
            }
            sb.append(base36(value));
        }
        return sb.toString();
    }

    static String base36(int n) {
        char[] out = new char[4];
        int v = n;
        for (int i = 3; i >= 0; i--) {
            out[i] = ORDERED_CHARS.charAt(v % 36);
            v /= 36;
        }
        return new String(out);
    }

    /** Test hook: puts the counter at a known place. */
    static void setSequenceForTest(int value) {
        synchronized (SEQ_LOCK) {
            seq = value;
        }
    }
}
