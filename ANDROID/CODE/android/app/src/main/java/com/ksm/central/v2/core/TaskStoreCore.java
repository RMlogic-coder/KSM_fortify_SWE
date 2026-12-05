package com.ksm.central.v2.core;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The reading side of the desktop's {@code TaskStore} (data_store.py) without any network or file code, so it can be tested on a
 * plain JVM. It keeps the last snapshot of {@code ksm/tasks}, the layout version, and the facts the screen needs. A4 is read-only:
 * nothing here ever writes to Firebase.
 * <ul>
 * <li>The saved copy (cache) is only a starting picture. The first live snapshot REPLACES it: a task that is not in the live
 * snapshot is gone and never comes back from the copy (rule 8, scenario S5). The copy is never uploaded.</li>
 * <li>Tasks are shown only on layout 2 or higher. On layout 1 or an unreadable version the list is empty and the banner text says why.</li>
 * <li>Deleted and done tasks are not shown (like the desktop's {@code all_tasks}).</li>
 * </ul>
 * Thread safe.
 */
public final class TaskStoreCore {
    public static final int CACHE_VERSION = 1;
    public static final String MIGRATION_TEXT = "Tasks live in Firebase, which is not converted to the new layout yet (migration needed). "
            + "Tasks cannot be shown or changed until that step has run.";

    /** What the sync chip and the banner need. */
    public static final class Status {
        /** synced | pending | offline | migration */
        public final String state;
        public final boolean ready;
        public final boolean migrationNeeded;
        public final boolean listening;
        public final boolean seen;
        public final String lastError;

        Status(String state, boolean ready, boolean migrationNeeded, boolean listening, boolean seen, String lastError) {
            this.state = state;
            this.ready = ready;
            this.migrationNeeded = migrationNeeded;
            this.listening = listening;
            this.seen = seen;
            this.lastError = lastError;
        }
    }

    private final ZoneId zone;
    private Map<String, Object> snap = new LinkedHashMap<>();
    private Integer schema;
    private boolean checked;
    private boolean seen;
    private boolean listening;
    private String error = "";
    private String cacheWarning = "";

    /** @param zone the phone's zone, used only to show local times */
    public TaskStoreCore(ZoneId zone) {
        this.zone = zone;
    }

    // ---- the saved copy ------------------------------------------------------------------------------------------------

    /**
     * Loads the saved copy (JSON text, or null when there is none). A damaged copy is ignored and the result says so.
     * @return "" or a warning sentence for the banner
     */
    public synchronized String loadCache(String text) {
        if (text == null) {
            return "";
        }
        try {
            Object data = Json.parse(text);
            if (!(data instanceof Map) || !(((Map<?, ?>) data).get("tasks") instanceof Map)) {
                throw new IllegalArgumentException("unexpected shape");
            }
            Map<?, ?> m = (Map<?, ?>) data;
            Object sc = m.get("schema");
            snap = TaskModel.usableRecords(m.get("tasks"));
            schema = (sc instanceof Long || sc instanceof Integer) ? Integer.valueOf(((Number) sc).intValue()) : null;
            cacheWarning = "";
            return "";
        } catch (RuntimeException e) {
            snap = new LinkedHashMap<>();
            schema = null;
            cacheWarning = "The saved copy of the tasks could not be read (unreadable file); it will be loaded again from Firebase.";
            return cacheWarning;
        }
    }

    /** The text to save as the copy: layout version and the last snapshot. Never contains anything but task records. */
    public synchronized String cacheJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", (long) CACHE_VERSION);
        out.put("schema", schema == null ? null : Long.valueOf(schema));
        out.put("tasks", PyValue.copy(snap));
        return Json.stringify(out);
    }

    // ---- facts from Firebase ----------------------------------------------------------------------------------------------

    /**
     * The value of {@code ksm/meta/schema} as read from Firebase (null or not a number counts as 0). Below 2 the list is emptied.
     * @return true when the copy on disk should be saved again
     */
    public synchronized boolean onSchema(Object raw) {
        int sc = (raw instanceof Number && !(raw instanceof Boolean)) ? ((Number) raw).intValue() : 0;
        boolean changed = schema == null || schema != sc;
        schema = sc;
        checked = true;
        if (sc < 2) {
            snap = new LinkedHashMap<>();
            seen = false;
            error = "";
            return true;
        }
        return changed;
    }

    /** The whole {@code ksm/tasks} tree after any change (a map, a list for dense integer keys, or null). It REPLACES the copy. */
    public synchronized void onTree(Object tree) {
        snap = TaskModel.usableRecords(PyValue.copy(tree));      // a private copy: later changes by the caller never leak in
        seen = true;
        error = "";
    }

    /** A read or listen failed: keep working from the saved copy and say why. */
    public synchronized void onError(String message) {
        error = message == null || message.isEmpty() ? "Could not reach Firebase." : message;
    }

    /** The live listener is attached (true) or lost (false). */
    public synchronized void setListening(boolean on) {
        listening = on;
    }

    // ---- what the screen shows ---------------------------------------------------------------------------------------------

    /** Tasks may be shown only on layout 2 or higher. */
    public synchronized boolean isReady() {
        return schema != null && schema >= 2;
    }

    /** A line for the red banner when the task list cannot be used (empty when all is well). Same wording as the desktop. */
    public synchronized String loadWarning() {
        if (schema != null && schema >= 2) {
            return cacheWarning;
        }
        if (checked) {
            return MIGRATION_TEXT;
        }
        return "Waiting for Firebase to open the task list" + (error.isEmpty() ? "." : " (" + error + ").");
    }

    public synchronized Status status() {
        boolean ready = schema != null && schema >= 2;
        boolean migration = checked && !ready;
        String state;
        if (migration) {
            state = "migration";
        } else if (!ready) {
            state = error.isEmpty() ? "pending" : "offline";
        } else if (listening && seen) {
            state = "synced";
        } else {
            state = error.isEmpty() ? "pending" : "offline";
        }
        return new Status(state, ready, migration, listening, seen, error);
    }

    /** How many task records the last snapshot holds (deleted and done ones included). For the status line. */
    public synchronized int recordCount() {
        return snap.size();
    }

    /**
     * The visible tasks at the moment {@code now}, oldest first (like the desktop's {@code all_tasks}): not deleted, not done,
     * with the urgency that automatic escalation computes, and with the chip texts the Matrix draws. Nothing is saved.
     */
    public synchronized List<MatrixCard> cards(Instant now) {
        return cards(now, null);
    }

    /** A deep copy of the last snapshot with the waiting operations shown on top (see {@link OpOverlay}); {@code ops} may be null. */
    public synchronized Map<String, Object> viewSnapshot(List<Map<String, Object>> ops) {
        return OpOverlay.view(snap, ops);
    }

    /**
     * Like {@link #cards(Instant)}, with the changes that are still waiting to be sent ({@code queuedOps}, may be null) shown on top
     * of the snapshot, as the desktop's {@code all_tasks} does: an add made offline is visible at once.
     */
    public synchronized List<MatrixCard> cards(Instant now, List<Map<String, Object>> queuedOps) {
        List<MatrixCard> out = new ArrayList<>();
        if (!isReady()) {
            return out;
        }
        long nowSec = now.getEpochSecond();
        Map<String, Object> records = queuedOps == null || queuedOps.isEmpty() ? snap : OpOverlay.view(snap, queuedOps);
        for (Map.Entry<String, Object> e : records.entrySet()) {
            Object rec = e.getValue();
            if (!(rec instanceof Map)) {
                continue;
            }
            Map<?, ?> r = (Map<?, ?>) rec;
            if (Boolean.TRUE.equals(r.get("deleted")) || Boolean.TRUE.equals(r.get("done"))) {
                continue;
            }
            TaskModel t = TaskModel.from(e.getKey(), rec);
            if (t == null) {
                continue;
            }
            int urg = t.urg;
            Escalation.Change esc = Escalation.forRecord(e.getKey(), rec, now);
            if (esc != null) {
                urg = esc.urgency;
            }
            List<String> history = new ArrayList<>();
            for (TaskModel.HistoryEntry h : t.history) {
                history.add("[" + TimeUtil.localTextFromMs(h.atMs, zone) + "] " + h.line);
            }
            String dueLocal = TimeUtil.localText(t.expectedAt, zone);
            java.time.Instant due = TimeUtil.parseUtc(t.expectedAt);
            String remaining = "";
            boolean overdue = false;
            if (due != null && !dueLocal.isEmpty()) {
                remaining = MatrixCard.remainingText(due.getEpochSecond(), nowSec);
                overdue = remaining.equals("OVERDUE");
            }
            boolean auto = !history.isEmpty() && history.get(history.size() - 1).contains("[AUTO]");
            out.add(new MatrixCard(t.id, t.title, t.imp, urg, t.createdAt, t.expectedAt, dueLocal, Collections.unmodifiableList(history),
                    remaining, overdue, auto && !overdue, MatrixCard.isUrgentNow(t.imp, urg)));
        }
        final ZoneId z = zone;
        Collections.sort(out, new Comparator<MatrixCard>() {
            @Override
            public int compare(MatrixCard a, MatrixCard b) {
                int c = RecordKeys.compareCodePoints(TimeUtil.localText(a.createdUtc, z), TimeUtil.localText(b.createdUtc, z));
                return c != 0 ? c : RecordKeys.compareCodePoints(a.id, b.id);
            }
        });
        return out;
    }
}
