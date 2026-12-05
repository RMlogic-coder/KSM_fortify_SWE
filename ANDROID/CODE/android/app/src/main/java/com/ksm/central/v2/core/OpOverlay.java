package com.ksm.central.v2.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shows the waiting (not yet sent) operations on top of the last snapshot of {@code ksm/tasks}, so a change made offline is
 * visible at once. The Java twin of {@code apply_op} and {@code TaskStore._view_snap} in {@code data_store.py}; the rules are the ones
 * of {@code TaskOps.apply}: an add only if the task is absent, {@code imp} and {@code urg} only go up, a deleted task stays
 * deleted. Applying the same operation twice changes nothing (idempotent), so an operation that is already in the snapshot
 * (it was sent) does no harm. Pure Java; golden-tested against the Python function.
 */
public final class OpOverlay {
    private OpOverlay() {
    }

    /** A deep copy of {@code snapshot} with every operation applied in order. A bad operation is skipped. */
    public static Map<String, Object> view(Map<String, Object> snapshot, List<Map<String, Object>> ops) {
        Map<String, Object> snap = PyValue.copyMap(snapshot);
        if (ops != null) {
            for (Map<String, Object> op : ops) {
                try {
                    apply(snap, op);
                } catch (RuntimeException e) {
                    // "A waiting task operation could not be shown": the others still are
                }
            }
        }
        return snap;
    }

    private static boolean truthy(Object v) {
        return v != null && !Boolean.FALSE.equals(v) && !"".equals(v) && !(v instanceof Number && ((Number) v).doubleValue() == 0.0);
    }

    private static Map<String, Object> entry(Object at, String line) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("at_ms", at);
        e.put("line", line);
        return e;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return (Map<String, Object>) o;
    }

    /** The effect of one operation on {@code snap} ({@code id -> stored record}); changes {@code snap} in place. */
    public static void apply(Map<String, Object> snap, Map<String, Object> op) {
        Object kind = op.get("op");
        String tid = String.valueOf(op.get("id"));
        Object at = op.get("at_ms");
        Object keyObj = op.get("key");
        String key = keyObj == null ? null : String.valueOf(keyObj);
        if ("add".equals(kind)) {
            if (snap.containsKey(tid)) {
                return;
            }
            Object task = op.get("task");
            Map<String, Object> rec = task instanceof Map ? PyValue.copyMap(asMap(task)) : new LinkedHashMap<String, Object>();
            Map<String, Object> hist = new LinkedHashMap<>();
            hist.put(truthy(keyObj) ? key : "h0", entry(at, truthy(op.get("line")) ? String.valueOf(op.get("line")) : "Created."));
            rec.put("history", hist);
            snap.put(tid, rec);
            return;
        }
        Object found = snap.get(tid);
        if (!(found instanceof Map) || !((Map<?, ?>) found).containsKey("title")) {
            return;
        }
        Map<String, Object> rec = asMap(found);
        if ("delete".equals(kind)) {
            rec.put("deleted", Boolean.TRUE);
            return;
        }
        if (Boolean.TRUE.equals(rec.get("deleted"))) {
            return;
        }
        Map<String, Object> hist;
        if (rec.get("history") instanceof Map) {
            hist = asMap(rec.get("history"));
        } else {
            hist = new LinkedHashMap<>();
            rec.put("history", hist);
        }
        if ("move".equals(kind)) {
            long imp = Math.max(PyValue.intOr(rec.get("imp"), 1), PyValue.intOr(op.get("imp"), 1));
            long urg = Math.max(PyValue.intOr(rec.get("urg"), 1), PyValue.intOr(op.get("urg"), 1));
            if (PyValue.numEquals(rec.get("imp"), imp) && PyValue.numEquals(rec.get("urg"), urg)) {
                return;
            }
            rec.put("imp", imp);
            rec.put("urg", urg);
            if (key != null) {
                hist.put(key, entry(at, truthy(op.get("line")) ? String.valueOf(op.get("line"))
                        : "Moved to importance " + imp + ", urgency " + urg + "."));
            }
        } else if ("done".equals(kind)) {
            boolean done = truthy(op.get("done"));
            rec.put("done", done);
            if (done) {
                rec.put("done_at", at);
            }
            if (key != null) {
                hist.put(key, entry(at, done ? "Marked done." : "Reopened."));
            }
        } else if ("history".equals(kind)) {
            if (key != null) {
                hist.put(key, entry(at, truthy(op.get("line")) ? String.valueOf(op.get("line")) : ""));
            }
        } else if ("set".equals(kind)) {
            Object fields = op.get("fields");
            if (fields instanceof Map) {
                for (Map.Entry<String, Object> f : asMap(fields).entrySet()) {
                    if (f.getValue() == null) {
                        rec.remove(f.getKey());
                    } else {
                        rec.put(f.getKey(), f.getValue());
                    }
                }
            }
            if (truthy(op.get("line")) && key != null) {
                hist.put(key, entry(at, String.valueOf(op.get("line"))));
            }
        }
    }
}
