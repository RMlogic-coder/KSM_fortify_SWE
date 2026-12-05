package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One stored task (schema 2) as the screens will see it. Read-only. Built from the raw record Firebase delivers; a record
 * without {@code title}, {@code imp} and {@code urg}, or with unreadable values, gives null (twin of {@code view_task} and
 * {@code _tree_to_snap} in {@code data_store.py}).
 * <p>
 * Times stay as stored (UTC text, or milliseconds for {@code at_ms} and {@code done_at}); {@link TimeUtil} turns them into
 * local text only for display. The task id is text (a push key, or "101" to "114" for the migrated tasks).
 */
public final class TaskModel {
    /** One history line. Sorted by {@code (atMs, key)}, as on the desktop. */
    public static final class HistoryEntry {
        public final long atMs;
        public final String key;
        public final String line;

        HistoryEntry(long atMs, String key, String line) {
            this.atMs = atMs;
            this.key = key;
            this.line = line;
        }
    }

    public final String id;
    public final String title;
    public final int imp;
    public final int urg;
    /** UTC text, or "" when missing. */
    public final String createdAt;
    /** UTC text, or "" when the task has no (readable) deadline. */
    public final String expectedAt;
    public final boolean done;
    /** Milliseconds since 1970, or 0. */
    public final long doneAt;
    public final boolean deleted;
    /** Server clock of the last write in milliseconds, or 0. */
    public final long updatedAt;
    public final List<HistoryEntry> history;

    private TaskModel(String id, String title, int imp, int urg, String createdAt, String expectedAt, boolean done,
                      long doneAt, boolean deleted, long updatedAt, List<HistoryEntry> history) {
        this.id = id;
        this.title = title;
        this.imp = imp;
        this.urg = urg;
        this.createdAt = createdAt;
        this.expectedAt = expectedAt;
        this.done = done;
        this.doneAt = doneAt;
        this.deleted = deleted;
        this.updatedAt = updatedAt;
        this.history = history;
    }

    /** True when the matrix must show this task: deleted tasks are hidden (rule 6). */
    public boolean isVisible() {
        return !deleted;
    }

    /** The deadline as an instant, or null when there is none. */
    public java.time.Instant dueInstant() {
        return TimeUtil.parseUtc(expectedAt);
    }

    /** Builds a task from one raw record, or null when the record is not a usable task. */
    public static TaskModel from(String id, Object record) {
        if (!(record instanceof Map)) {
            return null;
        }
        Map<?, ?> rec = (Map<?, ?>) record;
        if (!rec.containsKey("title") || !rec.containsKey("imp") || !rec.containsKey("urg")) {
            return null;
        }
        Long imp = PyValue.toInt(rec.get("imp"));
        Long urg = PyValue.toInt(rec.get("urg"));
        Object title = rec.get("title");
        if (imp == null || urg == null || title == null) {
            return null;
        }
        List<HistoryEntry> entries = new ArrayList<>();
        Object hist = rec.get("history");
        if (hist instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) hist).entrySet()) {
                if (e.getValue() instanceof Map) {
                    Map<?, ?> v = (Map<?, ?>) e.getValue();
                    Long at = PyValue.toInt(v.get("at_ms"));
                    Object line = v.get("line");
                    entries.add(new HistoryEntry(at == null ? 0L : at, String.valueOf(e.getKey()),
                            line == null || "".equals(line) ? "" : String.valueOf(line)));
                }
            }
        }
        Collections.sort(entries, new Comparator<HistoryEntry>() {
            @Override
            public int compare(HistoryEntry a, HistoryEntry b) {
                if (a.atMs != b.atMs) {
                    return a.atMs < b.atMs ? -1 : 1;
                }
                return RecordKeys.compareCodePoints(a.key, b.key);
            }
        });
        Object exp = rec.get("expected_at");
        Object created = rec.get("created_at");
        Long doneAt = PyValue.toInt(rec.get("done_at"));
        Long updatedAt = PyValue.toInt(rec.get("updated_at"));
        return new TaskModel(id, String.valueOf(title), (int) (long) imp, (int) (long) urg,
                created instanceof String ? (String) created : "", exp instanceof String ? (String) exp : "",
                Boolean.TRUE.equals(rec.get("done")), doneAt == null ? 0L : doneAt,
                Boolean.TRUE.equals(rec.get("deleted")), updatedAt == null ? 0L : updatedAt,
                Collections.unmodifiableList(entries));
    }

    /**
     * What the live listener delivers for {@code ksm/tasks}: a map, or a list when the keys are dense integers, or null.
     * Returns the raw records of the usable tasks by id (unusable records are skipped).
     */
    public static Map<String, Object> usableRecords(Object tree) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (tree instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) tree).entrySet()) {
                put(out, String.valueOf(e.getKey()), e.getValue());
            }
        } else if (tree instanceof List) {
            List<?> list = (List<?>) tree;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) != null) {
                    put(out, String.valueOf(i), list.get(i));
                }
            }
        }
        return out;
    }

    private static void put(Map<String, Object> out, String id, Object rec) {
        if (rec instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) rec;
            if (m.containsKey("title") && m.containsKey("imp") && m.containsKey("urg")) {
                out.put(id, rec);
            }
        }
    }

    /** All usable tasks of a tree as models (deleted ones included; the caller hides them), in the tree's order. */
    public static List<TaskModel> fromTree(Object tree) {
        List<TaskModel> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : usableRecords(tree).entrySet()) {
            TaskModel t = from(e.getKey(), e.getValue());
            if (t != null) {
                out.add(t);
            }
        }
        return out;
    }
}
