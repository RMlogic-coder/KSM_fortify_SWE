package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Prepares values for the Firebase SDK and reads them back. The only special value is the server clock: our
 * {@link CloudStore#SERVER_TIME} becomes a fresh map {@code {".sv":"timestamp"}} (the SDK accepts that map as the server-time marker),
 * numbers stay {@code Long}/{@code Double}, and every map and list is copied so the SDK never receives an unmodifiable one.
 */
public final class FirebaseValues {
    private FirebaseValues() {
    }

    /** A copy of {@code value} that is safe to hand to {@code setValue} / {@code updateChildren}. */
    public static Object toFirebase(Object value) {
        if (ServerTime.isMarker(value)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(".sv", "timestamp");
            return m;
        }
        if (value instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                out.put(String.valueOf(e.getKey()), toFirebase(e.getValue()));
            }
            return out;
        }
        if (value instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<?>) value) {
                out.add(toFirebase(o));
            }
            return out;
        }
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return Long.valueOf(((Number) value).longValue());
        }
        if (value instanceof Float) {
            return Double.valueOf(((Number) value).doubleValue());
        }
        return value;
    }

    /** The mapping of a multi-path update, converted value by value (a null value stays null: it deletes the path). */
    public static Map<String, Object> toFirebaseMap(Map<String, Object> mapping) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : mapping.entrySet()) {
            out.put(e.getKey(), toFirebase(e.getValue()));
        }
        return out;
    }

    /** Whole numbers the SDK returns as {@code Integer} become {@code Long}, so the operation layer sees one number type. */
    public static Object fromFirebase(Object value) {
        if (value instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                out.put(String.valueOf(e.getKey()), fromFirebase(e.getValue()));
            }
            return out;
        }
        if (value instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<?>) value) {
                out.add(fromFirebase(o));
            }
            return out;
        }
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return Long.valueOf(((Number) value).longValue());
        }
        return value;
    }
}
