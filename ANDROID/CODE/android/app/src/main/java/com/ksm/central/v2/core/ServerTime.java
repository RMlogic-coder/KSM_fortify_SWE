package com.ksm.central.v2.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds the unmodifiable {@code {".sv":"timestamp"}} marker used by {@link CloudStore#SERVER_TIME}. */
final class ServerTime {
    private ServerTime() {
    }

    static Map<String, Object> make() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(".sv", "timestamp");
        return Collections.unmodifiableMap(m);
    }

    static boolean isMarker(Object value) {
        if (!(value instanceof Map)) {
            return false;
        }
        Map<?, ?> m = (Map<?, ?>) value;
        return m.size() == 1 && "timestamp".equals(m.get(".sv"));
    }
}
