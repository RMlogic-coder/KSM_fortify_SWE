package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small helpers that give JSON-like values the same answers Python's {@code int()}, {@code str().strip()} and
 * {@code json.loads(json.dumps(x))} give in the desktop code. Written with Java 8 APIs only (the phone's minSdk 26 has no
 * {@code String.strip()}).
 */
final class PyValue {
    private PyValue() {
    }

    /** Python {@code str.strip()}: removes leading and trailing white space (Unicode aware). */
    static String strip(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && isSpace(s.charAt(a))) {
            a++;
        }
        while (b > a && isSpace(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085';
    }

    /**
     * Python {@code int(value)} for the values Firebase can hold: whole or fractional numbers (cut towards zero), booleans
     * (True = 1) and text such as "2". Returns null where Python would raise (null, other text, other objects).
     */
    static Long toInt(Object value) {
        if (value instanceof Boolean) {
            return ((Boolean) value) ? 1L : 0L;
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return null;
            }
            return (long) d;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            String t = strip((String) value).replace("_", "");
            if (t.matches("[+-]?[0-9]+")) {
                try {
                    return Long.parseLong(t.startsWith("+") ? t.substring(1) : t);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** {@code int(value or default)}: Python's "or" turns null, 0, false and "" into the default first. */
    static long intOr(Object value, long dflt) {
        if (value == null || Boolean.FALSE.equals(value) || "".equals(value)
                || (value instanceof Number && ((Number) value).doubleValue() == 0.0)) {
            return dflt;
        }
        Long n = toInt(value);
        return n == null ? dflt : n;
    }

    /** True when {@code value} is a number (not a boolean) equal to {@code n}: Python's {@code n == value}. */
    static boolean numEquals(Object value, long n) {
        return value instanceof Number && !(value instanceof Boolean) && ((Number) value).doubleValue() == (double) n;
    }

    /** A deep copy of a JSON-like value (maps, lists, scalars), like {@code json.loads(json.dumps(v))}. */
    @SuppressWarnings("unchecked")
    static Object copy(Object value) {
        if (value instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                out.put(String.valueOf(e.getKey()), copy(e.getValue()));
            }
            return out;
        }
        if (value instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<Object>) value) {
                out.add(copy(o));
            }
            return out;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> copyMap(Map<String, Object> m) {
        return (Map<String, Object>) copy(m);
    }
}
