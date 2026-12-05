package com.ksm.central.v2.core;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Automatic escalation (data layout rule 7), the Java twin of {@code escalation_for} in {@code data_store.py}.
 * <ul>
 * <li>24 hours or less left (or overdue): urgency 3, history key {@code auto-24h};</li>
 * <li>7 days or less left: urgency at least 2, history key {@code auto-1w};</li>
 * <li>done or deleted tasks, tasks without a readable deadline, and tasks already urgent enough are skipped;</li>
 * <li>nothing is ever lowered.</li>
 * </ul>
 * This class only DECIDES. It is pure: the clock is passed in. WHEN to run it (on start, on a timer, never while Warp is not
 * zero) is phase A6; SAVING is {@link TaskOps#escalateTask}, which writes under the fixed keys so two phones leave one line.
 */
public final class Escalation {
    public static final Duration URGENT_WINDOW = Duration.ofHours(24);
    public static final Duration SOON_WINDOW = Duration.ofDays(7);

    private Escalation() {
    }

    /** What must be saved for one task. */
    public static final class Change {
        public final String taskId;
        public final int urgency;
        public final String key;
        public final String line;

        public Change(String taskId, int urgency, String key, String line) {
            this.taskId = taskId;
            this.urgency = urgency;
            this.key = key;
            this.line = line;
        }
    }

    /**
     * For one stored record at the moment {@code now}: the change to save, or null. {@code taskId} only labels the result.
     * Never lowers anything.
     */
    public static Change forRecord(String taskId, Object record, Instant now) {
        if (!(record instanceof Map)) {
            return null;
        }
        Map<?, ?> rec = (Map<?, ?>) record;
        if (Boolean.TRUE.equals(rec.get("deleted")) || Boolean.TRUE.equals(rec.get("done"))) {
            return null;
        }
        Instant due = TimeUtil.parseUtc(rec.get("expected_at"));
        Long stored = PyValue.toInt(rec.get("urg"));
        if (due == null || stored == null) {
            return null;
        }
        Duration left = Duration.between(now, due);
        int wanted;
        String key;
        String why;
        if (left.compareTo(URGENT_WINDOW) <= 0) {
            wanted = 3;
            key = TaskKeys.AUTO_24H;
            why = "24 hours or less left";
        } else if (left.compareTo(SOON_WINDOW) <= 0) {
            wanted = 2;
            key = TaskKeys.AUTO_1W;
            why = "7 days or less left";
        } else {
            return null;
        }
        if (wanted <= stored) {
            return null;
        }
        return new Change(taskId, wanted, key, "[AUTO] Urgency raised to " + wanted + ": " + why + ".");
    }

    /**
     * All changes to save for a snapshot of raw records ({@code id -> record}), skipping the {@code (id + "|" + key)} pairs
     * already handled in this run (the desktop's {@code _escalated} set). The caller must not call this while Warp is not zero.
     */
    public static List<Change> pending(Map<String, Object> records, Instant now, Set<String> handled) {
        List<Change> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : records.entrySet()) {
            Change c = forRecord(e.getKey(), e.getValue(), now);
            if (c != null && (handled == null || !handled.contains(handledKey(c.taskId, c.key)))) {
                out.add(c);
            }
        }
        return out;
    }

    public static String handledKey(String taskId, String key) {
        return taskId + "|" + key;
    }
}
