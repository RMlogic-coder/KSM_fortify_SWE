package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * A faithful in-memory Firebase tree (nested, like the real database), the Java twin of Python's {@code MemoryTreeCloud}:
 * writing a parent replaces everything below it, reading a parent returns everything below it, nulls and empty objects are not
 * kept, the server-time marker becomes the clock. {@code online = false} simulates no network. A transaction is one step.
 */
class MemoryTreeCloud implements CloudStore {
    final Map<String, Object> tree = new LinkedHashMap<>();
    volatile boolean online = true;
    final List<String> calls = new ArrayList<>();
    private final LongSupplier clock;

    MemoryTreeCloud(LongSupplier clock) {
        this.clock = clock;
    }

    void check() {
        if (!online) {
            throw new CloudException("Could not reach Firebase. Check your internet connection (or proxy).");
        }
    }

    static String[] parts(String path) {
        List<String> out = new ArrayList<>();
        for (String p : path.split("/")) {
            if (!p.isEmpty()) {
                out.add(p);
            }
        }
        return out.toArray(new String[0]);
    }

    synchronized Object node(String path) {
        Object n = tree;
        for (String p : parts(path)) {
            if (!(n instanceof Map) || !((Map<?, ?>) n).containsKey(p)) {
                return null;
            }
            n = ((Map<?, ?>) n).get(p);
        }
        return n;
    }

    @Override
    public synchronized Object get(String path) {
        check();
        calls.add("get " + path);
        Object n = node(path);
        return n == null ? null : PyValue.copy(n);
    }

    /** Test helper: a plain write (not part of the interface). */
    synchronized void set(String path, Object value) {
        check();
        calls.add("set " + path);
        put(path, value);
    }

    @SuppressWarnings("unchecked")
    static Object resolve(Object v, long now) {
        if (ServerTime.isMarker(v)) {
            return now;
        }
        if (v instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                out.put(String.valueOf(e.getKey()), resolve(e.getValue(), now));
            }
            return out;
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    static Object clean(Object v) {
        if (v instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                Object c = clean(e.getValue());
                if (c != null && !(c instanceof Map && ((Map<?, ?>) c).isEmpty())) {
                    out.put(String.valueOf(e.getKey()), c);
                }
            }
            return out;
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    void put(String path, Object value) {
        String[] parts = parts(path);
        Object v = value == null ? null : clean(resolve(PyValue.copy(value), clock.getAsLong()));
        Map<String, Object> n = tree;
        for (int i = 0; i < parts.length - 1; i++) {
            Object nxt = n.get(parts[i]);
            if (!(nxt instanceof Map)) {
                if (v == null) {
                    return;
                }
                nxt = new LinkedHashMap<String, Object>();
                n.put(parts[i], nxt);
            }
            n = (Map<String, Object>) nxt;
        }
        if (v == null || (v instanceof Map && ((Map<?, ?>) v).isEmpty())) {
            n.remove(parts[parts.length - 1]);
        } else {
            n.put(parts[parts.length - 1], v);
        }
        prune(tree);
    }

    @SuppressWarnings("unchecked")
    private void prune(Map<String, Object> n) {
        for (String k : new ArrayList<>(n.keySet())) {
            Object c = n.get(k);
            if (c instanceof Map) {
                prune((Map<String, Object>) c);
                if (((Map<?, ?>) c).isEmpty()) {
                    n.remove(k);
                }
            }
        }
    }

    @Override
    public synchronized void update(String path, Map<String, Object> mapping) {
        check();
        calls.add("update " + path);
        for (Map.Entry<String, Object> e : mapping.entrySet()) {
            String rel = e.getKey();
            while (rel.startsWith("/")) {
                rel = rel.substring(1);
            }
            put(stripEnd(path) + "/" + rel, e.getValue());
        }
    }

    static String stripEnd(String p) {
        String s = p;
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    @Override
    public synchronized TxResult transaction(String path, TxFunction fn) {
        check();
        calls.add("transaction " + path);
        Object node = node(path);
        Object current = node == null ? null : PyValue.copy(node);
        Object neu;
        try {
            neu = fn.apply(current);
        } catch (TransactionAbort a) {
            return new TxResult(false, current);
        }
        put(path, neu);
        Object after = node(path);
        return new TxResult(true, after == null ? null : PyValue.copy(after));
    }

    /** The write calls so far (a read is not a write). */
    synchronized int writeCount() {
        int n = 0;
        for (String c : calls) {
            if (c.startsWith("set ") || c.startsWith("update ") || c.startsWith("transaction ") || c.startsWith("delete ")) {
                n++;
            }
        }
        return n;
    }
}
