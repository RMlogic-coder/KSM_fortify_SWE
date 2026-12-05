package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The task part of {@code database.rules.json} (the {@code ksm/tasks/$id} rules) written as Java, so the fake cloud in the
 * JVM tests refuses what the real database would refuse. It judges the WHOLE task node after a write (the strict reading),
 * and {@code TaskRulesTest} proves it gives the same answer as the real rules simulator on 76 recorded cases
 * ({@code rules_cases.json}, made by {@code tools/make_task_fixtures.py}).
 * <p>
 * A written server-time marker is kept as {@link #NOW} while checking, because the rule is {@code updated_at === now}: only a
 * value that came from the server clock in THIS write passes (a plain number, or the old value left in place, does not).
 */
final class TaskRules {
    static final Object NOW = new Object() {
        @Override
        public String toString() {
            return "<server now>";
        }
    };

    private static final Pattern DATE = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$");
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{1,40}$");
    private static final Pattern HISTORY = Pattern.compile("^(h[0-9]{13}-[a-z0-9]{4}|auto-24h|auto-1w|L[0-9]{3,4})$");
    private static final Set<String> FIELDS = new LinkedHashSet<>(Arrays.asList(
            "title", "imp", "urg", "created_at", "expected_at", "done", "done_at", "deleted", "updated_at", "history"));

    private TaskRules() {
    }

    /** Returns null when the write is allowed, or the reason it is refused. {@code updates} holds absolute paths. */
    @SuppressWarnings("unchecked")
    static String check(Map<String, Object> tree, Map<String, Object> updates) {
        Map<String, Object> before = tree == null ? new LinkedHashMap<String, Object>() : (Map<String, Object>) PyValue.copy(tree);
        Map<String, Object> after = (Map<String, Object>) PyValue.copy(before);
        Set<String> touched = new LinkedHashSet<>();
        boolean wholeCollection = false;
        for (Map.Entry<String, Object> u : updates.entrySet()) {
            String[] p = MemoryTreeCloud.parts(u.getKey());
            if (p.length >= 3 && p[0].equals("ksm") && p[1].equals("tasks")) {
                touched.add(p[2]);
            } else if (p.length == 2 && p[0].equals("ksm") && p[1].equals("tasks")) {
                wholeCollection = true;
            }
            write(after, p, copyMarked(u.getValue()));
        }
        if (wholeCollection) {
            touched.addAll(keys(tasks(before)));
            touched.addAll(keys(tasks(after)));
        }
        for (String id : touched) {
            String why = checkNode(id, tasks(before).get(id), tasks(after).get(id));
            if (why != null) {
                return why;
            }
        }
        return null;
    }

    /** The same map with every server-time marker replaced by {@link #NOW}. */
    private static Object copyMarked(Object v) {
        if (ServerTime.isMarker(v)) {
            return NOW;
        }
        if (v instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                out.put(String.valueOf(e.getKey()), copyMarked(e.getValue()));
            }
            return out;
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tasks(Map<String, Object> root) {
        Object ksm = root.get("ksm");
        Object t = ksm instanceof Map ? ((Map<String, Object>) ksm).get("tasks") : null;
        return t instanceof Map ? (Map<String, Object>) t : new LinkedHashMap<String, Object>();
    }

    private static List<String> keys(Map<String, Object> m) {
        return new ArrayList<>(m.keySet());
    }

    @SuppressWarnings("unchecked")
    private static void write(Map<String, Object> root, String[] parts, Object value) {
        Map<String, Object> n = root;
        for (int i = 0; i < parts.length - 1; i++) {
            Object nxt = n.get(parts[i]);
            if (!(nxt instanceof Map)) {
                if (value == null) {
                    return;
                }
                nxt = new LinkedHashMap<String, Object>();
                n.put(parts[i], nxt);
            }
            n = (Map<String, Object>) nxt;
        }
        String last = parts[parts.length - 1];
        if (value == null || (value instanceof Map && ((Map<?, ?>) value).isEmpty())) {
            n.remove(last);
        } else {
            n.put(last, value);
        }
        prune(root);
    }

    @SuppressWarnings("unchecked")
    private static void prune(Map<String, Object> n) {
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

    @SuppressWarnings("unchecked")
    private static String checkNode(String id, Object oldNode, Object newNode) {
        String at = "/ksm/tasks/" + id;
        // .write
        if (newNode == null) {
            return ".write denied at " + at + " (a task is never removed)";
        }
        if (!(newNode instanceof Map)) {
            return ".write denied at " + at + " (not an object)";
        }
        Map<String, Object> n = (Map<String, Object>) newNode;
        Map<String, Object> o = oldNode instanceof Map ? (Map<String, Object>) oldNode : null;
        for (String need : new String[]{"title", "imp", "urg", "created_at", "updated_at"}) {
            if (!n.containsKey(need)) {
                return ".write denied at " + at + " (missing " + need + ")";
            }
        }
        if (n.get("updated_at") != NOW) {
            return ".write denied at " + at + " (updated_at is not the server clock)";
        }
        if (o != null && o.containsKey("deleted") && !Boolean.TRUE.equals(n.get("deleted"))) {
            return ".write denied at " + at + " (a deleted task stays deleted)";
        }
        // .validate
        if (!ID.matcher(id).matches()) {
            return ".validate denied at " + at + " (id)";
        }
        for (String k : n.keySet()) {
            if (!FIELDS.contains(k)) {
                return ".validate denied at " + at + "/" + k + " (unknown field)";
            }
        }
        Object title = n.get("title");
        if (!(title instanceof String) || ((String) title).isEmpty() || ((String) title).length() > 500) {
            return ".validate denied at " + at + "/title";
        }
        for (String lv : new String[]{"imp", "urg"}) {
            Object v = n.get(lv);
            if (!isWhole(v) || num(v) < 1 || num(v) > 3) {
                return ".validate denied at " + at + "/" + lv;
            }
            if (o != null && o.containsKey(lv) && o.get(lv) instanceof Number && num(v) < num(o.get(lv))) {
                return ".validate denied at " + at + "/" + lv + " (never lowered)";
            }
        }
        if (!(n.get("created_at") instanceof String) || !DATE.matcher((String) n.get("created_at")).matches()) {
            return ".validate denied at " + at + "/created_at";
        }
        if (n.containsKey("expected_at")
                && (!(n.get("expected_at") instanceof String) || !DATE.matcher((String) n.get("expected_at")).matches())) {
            return ".validate denied at " + at + "/expected_at";
        }
        if (n.containsKey("done")) {
            Object d = n.get("done");
            if (!(d instanceof Boolean) || (Boolean.TRUE.equals(d) && !isNumber(n.get("done_at")))) {
                return ".validate denied at " + at + "/done";
            }
        }
        if (n.containsKey("done_at") && (!isNumber(n.get("done_at")) || num(n.get("done_at")) <= 0)) {
            return ".validate denied at " + at + "/done_at";
        }
        if (n.containsKey("deleted") && !Boolean.TRUE.equals(n.get("deleted"))) {
            return ".validate denied at " + at + "/deleted";
        }
        if (!isNumber(n.get("updated_at"))) {
            return ".validate denied at " + at + "/updated_at";
        }
        Object hist = n.get("history");
        if (n.containsKey("history")) {
            if (!(hist instanceof Map)) {
                return ".validate denied at " + at + "/history";
            }
            for (Map.Entry<String, Object> e : ((Map<String, Object>) hist).entrySet()) {
                String hk = at + "/history/" + e.getKey();
                if (!HISTORY.matcher(e.getKey()).matches() || !(e.getValue() instanceof Map)) {
                    return ".validate denied at " + hk;
                }
                Map<String, Object> h = (Map<String, Object>) e.getValue();
                if (!h.containsKey("at_ms") || !h.containsKey("line")) {
                    return ".validate denied at " + hk + " (needs at_ms and line)";
                }
                for (String k : h.keySet()) {
                    if (!k.equals("at_ms") && !k.equals("line")) {
                        return ".validate denied at " + hk + "/" + k;
                    }
                }
                if (!isNumber(h.get("at_ms")) || num(h.get("at_ms")) <= 0) {
                    return ".validate denied at " + hk + "/at_ms";
                }
                Object line = h.get("line");
                if (!(line instanceof String) || ((String) line).isEmpty() || ((String) line).length() > 1000) {
                    return ".validate denied at " + hk + "/line";
                }
            }
        }
        return null;
    }

    /** Firebase's isNumber(): a number, or the server clock. Booleans and text are not numbers. */
    private static boolean isNumber(Object v) {
        return v == NOW || (v instanceof Number);
    }

    private static boolean isWhole(Object v) {
        return v instanceof Number && ((Number) v).doubleValue() % 1 == 0;
    }

    private static double num(Object v) {
        return v == NOW ? Double.MAX_VALUE : ((Number) v).doubleValue();
    }
}
