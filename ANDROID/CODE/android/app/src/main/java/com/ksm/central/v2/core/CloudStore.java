package com.ksm.central.v2.core;

import java.util.Map;

/**
 * What {@link TaskOps} needs from Firebase (the Java twin of Python's {@code CloudStore}). Pure Java: the Android
 * implementation (phase A4/A5, {@code cloud/CloudClient}) and the test fakes both implement it.
 * <p>
 * Values are plain JSON-like objects: {@code Map<String,Object>}, {@code List<Object>}, {@code String}, {@code Long}
 * (whole numbers), {@code Double}, {@code Boolean}, or {@code null}. The server clock is the map {@link #SERVER_TIME}.
 * Every method may throw {@link CloudException}.
 */
public interface CloudStore {
    /** Firebase fills this in with the server clock (milliseconds) when it is written: {@code {".sv":"timestamp"}}. */
    Map<String, Object> SERVER_TIME = ServerTime.make();

    /** The value at {@code path}, or null. */
    Object get(String path);

    /**
     * The child keys of {@code path} (a shallow list), empty when there is nothing. The default reads the whole node; a real store may
     * override it with something cheaper.
     */
    default java.util.List<String> keys(String path) {
        Object v = get(path);
        java.util.List<String> out = new java.util.ArrayList<>();
        if (v instanceof Map) {
            for (Object k : ((Map<?, ?>) v).keySet()) {
                out.add(String.valueOf(k));
            }
        }
        return out;
    }

    /** One multi-path write: every key of {@code mapping} is a path below {@code path}; a null value deletes it. */
    void update(String path, Map<String, Object> mapping);

    /** Reads the value, lets {@code fn} decide the new value, writes it only if nobody changed it meanwhile. */
    TxResult transaction(String path, TxFunction fn);

    interface TxFunction {
        /** Returns the new value; throws {@link TransactionAbort} to write nothing. May be called more than once. */
        Object apply(Object current);
    }

    final class TxResult {
        public final boolean committed;
        public final Object value;

        public TxResult(boolean committed, Object value) {
            this.committed = committed;
            this.value = value;
        }
    }
}
