package com.ksm.central.v2.core;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keys of chat sessions, chat messages, audits and scans (twins of the Phase 6 helpers in {@code cloud_sync.py}).
 * <ul>
 * <li>session, audit and scan key: {@code <UTC yyyymmddThhmmssZ>-<deviceId>}, for example {@code 20261102T093000Z-d-1a2b3c4d};</li>
 * <li>message key: {@code m000000}, {@code m000001}, ...;</li>
 * <li>the device id at the end of a key must equal the record's {@code device} field (the rules check it).</li>
 * </ul>
 * The rules allow only stamp + device in a key (no "-01" suffix), so two keys of one kind in the same second are told apart
 * by moving the later one forward by whole seconds ({@link #uniqueUtc}).
 */
public final class RecordKeys {
    public static final Pattern DEVICE_ID = Pattern.compile("^d-[0-9a-f]{8}$");
    public static final Pattern RECORD_KEY = Pattern.compile("^([0-9]{8}T[0-9]{6}Z)-(d-[0-9a-f]{8})$");
    public static final Pattern MESSAGE_KEY = Pattern.compile("^m[0-9]{6}$");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    private RecordKeys() {
    }

    /** The instant cut to whole seconds (the record formats have no fractions). */
    public static Instant wholeSeconds(Instant when) {
        return Instant.ofEpochSecond(when.getEpochSecond());
    }

    /** {@code 20261102T093000Z} (UTC). */
    public static String utcStamp(Instant when) {
        return STAMP.format(wholeSeconds(when).atOffset(ZoneOffset.UTC));
    }

    /** {@code 2026-11-02T09:30:00Z} (UTC): the {@code time} field of chat, audit and scan records. */
    public static String utcIso(Instant when) {
        return TimeUtil.format(wholeSeconds(when));
    }

    /** {@code <UTC stamp>-<deviceId>}: the chat session key and the audit and scan key. */
    public static String recordKey(Instant when, String deviceId) {
        return utcStamp(when) + "-" + deviceId;
    }

    /** {@code m000000}: the key of message number {@code index} (0 to 999999) inside a session. */
    public static String messageKey(int index) {
        if (index < 0 || index > 999999) {
            throw new IllegalArgumentException("message index out of range: " + index);
        }
        StringBuilder sb = new StringBuilder("m");
        String n = Integer.toString(index);
        for (int i = n.length(); i < 6; i++) {
            sb.append('0');
        }
        return sb.append(n).toString();
    }

    public static boolean isRecordKey(String key) {
        return key != null && RECORD_KEY.matcher(key).matches();
    }

    public static boolean isMessageKey(String key) {
        return key != null && MESSAGE_KEY.matcher(key).matches();
    }

    public static boolean isDeviceId(String id) {
        return id != null && DEVICE_ID.matcher(id).matches();
    }

    /** The device id at the end of a record key, or null if the key is not a record key. */
    public static String deviceOf(String key) {
        Matcher m = key == null ? null : RECORD_KEY.matcher(key);
        return m != null && m.matches() ? m.group(2) : null;
    }

    /**
     * The time to use for the next key of one kind on one device: {@code now} (whole seconds), or one second after
     * {@code last} when {@code now} is not later than {@code last}.
     */
    public static Instant uniqueUtc(Instant last, Instant now) {
        Instant when = wholeSeconds(now);
        if (last != null && !when.isAfter(last)) {
            when = last.plus(Duration.ofSeconds(1));
        }
        return when;
    }

    /**
     * Oldest first. Old Phase 4 keys (local time, no device) come before every new key; new keys sort by UTC stamp, then
     * device. Same order as Python's {@code session_sort_key}.
     */
    public static final Comparator<String> SESSION_ORDER = new Comparator<String>() {
        @Override
        public int compare(String a, String b) {
            Matcher ma = RECORD_KEY.matcher(String.valueOf(a));
            Matcher mb = RECORD_KEY.matcher(String.valueOf(b));
            boolean na = ma.matches();
            boolean nb = mb.matches();
            if (na != nb) {
                return na ? 1 : -1;                  // old-format keys first
            }
            if (!na) {
                return compareCodePoints(String.valueOf(a), String.valueOf(b));
            }
            int c = ma.group(1).compareTo(mb.group(1));
            return c != 0 ? c : ma.group(2).compareTo(mb.group(2));
        }
    };

    /** Python compares strings by code point; Java's compareTo uses UTF-16 units. They differ only for astral characters. */
    static int compareCodePoints(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return ca < cb ? -1 : 1;
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
}
