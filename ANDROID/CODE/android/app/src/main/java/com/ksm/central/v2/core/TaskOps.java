package com.ksm.central.v2.core;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The operation layer for tasks in Firebase (layout v2): the Java twin of {@code TaskOps} in {@code cloud_tasks.py}.
 * Every client sends OPERATIONS, never a whole task list:
 * <ul>
 * <li>add: a new task (one transaction; "already there" means it was sent before, so it is never added twice);</li>
 * <li>move: imp and urg only go up (one transaction stores the higher of the stored and the wanted value);</li>
 * <li>delete: {@code deleted: true} marker; the node is never removed and a delete is never undone;</li>
 * <li>done: {@code done: true} + {@code done_at} (or {@code done: false} to reopen);</li>
 * <li>history: one entry under {@code history/<key>};</li>
 * <li>set: change the title and/or the deadline.</li>
 * </ul>
 * Rules this class lives by (same as Python):
 * <ul>
 * <li>Never throws into the caller: every public method returns an {@link OpResult}.</li>
 * <li>An unreachable cloud puts the operation in the queue; the queue replays in order and replay is safe.</li>
 * <li>An existing task is changed with one multi-path {@code update} of only the touched fields plus {@code updated_at}
 * (the server clock) in the same write. The only whole-task writes are the add and the move transaction.</li>
 * <li>Every stored time is UTC text ending in "Z". {@code updated_at} is always the server clock.</li>
 * <li>Text that goes online passes through the {@link Redactor} first.</li>
 * </ul>
 * Differences from Python, on purpose: (1) a write the database rules REFUSE ({@link CloudException#isRejected()}) is
 * final: shown as {@code rejected} and dropped, never retried forever (guide item 9); (2) text limits count UTF-16 units,
 * which is what the rules count, so a title Python allows can be refused here only if it holds many emoji;
 * (3) the queue is kept through a {@link QueueStore} ({@link FileQueueStore} on the phone, so it survives closing the app);
 * (4) an optional "unreachable reason" ({@link #setUnreachableReason}) lets the app skip a try that is sure to wait 15 seconds: the
 * change goes straight into the queue and is sent when the connection is back.
 * <p>
 * Thread safe. Java 8 APIs only.
 */
public final class TaskOps {
    public static final int QUEUE_VERSION = 1;
    public static final int MAX_QUEUE = 2000;
    public static final int TITLE_MAX = 500;
    public static final int LINE_MAX = 1000;

    private final CloudStore cloud;
    private final QueueStore queueStore;
    private final LongSupplier clock;
    private final DoubleSupplier rand;
    private final Redactor redactor;
    private final Object lock = new Object();
    private final Object sendLock = new Object();
    private final AtomicInteger opSeq = new AtomicInteger();
    private final SecureRandom secure = new SecureRandom();
    private final List<Map<String, Object>> queue = new ArrayList<>();
    private int maxQueue = MAX_QUEUE;
    private String error = "";
    private int rejected;
    private long lastSyncMs;
    private Supplier<String> unreachableReason;
    private Listener listener;
    private final List<String> rejectionNotes = new ArrayList<>();

    /** Told about the things worth a log line (queued, replayed, refused). May be called from any thread. */
    public interface Listener {
        void onEvent(String text);
    }

    /** @param queueStore null keeps the queue in memory only; @param clock null = real time; @param rand null = secure random */
    public TaskOps(CloudStore cloud, QueueStore queueStore, Redactor redactor, LongSupplier clock, DoubleSupplier rand) {
        this.cloud = cloud;
        this.queueStore = queueStore;
        this.redactor = redactor != null ? redactor : Redactor.NONE;
        this.clock = clock != null ? clock : new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        };
        this.rand = rand;
        if (queueStore != null) {
            try {
                for (Map<String, Object> op : queueStore.load()) {
                    if (op != null && op.get("op") != null && op.get("id") != null) {
                        queue.add(op);
                    }
                }
                rejected = Math.max(0, queueStore.loadRejected());
            } catch (RuntimeException e) {
                queue.clear();                       // a damaged queue must never stop the app
            }
        }
    }

    public TaskOps(CloudStore cloud) {
        this(cloud, null, null, null, null);
    }

    /** Test hook: a smaller limit for the queue. */
    void setMaxQueueForTest(int n) {
        maxQueue = n;
    }

    /**
     * Tells the operation layer WHY Firebase cannot be used right now (offline, not signed in, not set up): the supplier returns
     * an empty text when it can. While it returns a reason, a change goes straight into the queue and the queue is not replayed, so
     * the person never waits for a time-out. Null (the default) means "always try".
     */
    public void setUnreachableReason(Supplier<String> reason) {
        this.unreachableReason = reason;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** The empty text when Firebase may be tried now, otherwise the reason it cannot. */
    private String whyNot() {
        Supplier<String> s = unreachableReason;
        if (s == null) {
            return "";
        }
        try {
            String r = s.get();
            return r == null ? "" : r;
        } catch (RuntimeException e) {
            return "";                                   // a broken hint must never block sending
        }
    }

    /** True when Firebase may be tried now (see {@link #setUnreachableReason}). */
    public boolean isReachable() {
        return whyNot().isEmpty();
    }

    private void event(String text) {
        Listener l = listener;
        if (l != null) {
            try {
                l.onEvent(text);
            } catch (RuntimeException e) {
                // a log line must never break sending
            }
        }
    }

    /**
     * The sentences about waiting changes that Firebase's rules REFUSED while the queue was being sent (final: they are dropped, never
     * retried). Each is returned once; the screen shows them to the person. (A change refused right when it is made is not here: its
     * {@link OpResult} says so.)
     */
    public List<String> drainRejectionNotes() {
        synchronized (lock) {
            List<String> out = new ArrayList<>(rejectionNotes);
            rejectionNotes.clear();
            return out;
        }
    }

    private void noteRejection(Map<String, Object> op, String why) {
        String text = "A waiting change (" + describe(op) + ") was not accepted by Firebase and was dropped: " + why;
        synchronized (lock) {
            rejectionNotes.add(text);
            while (rejectionNotes.size() > 20) {
                rejectionNotes.remove(0);
            }
        }
        event(text);
    }

    /** A short name of an operation for the person, never the whole content. */
    static String describe(Map<String, Object> op) {
        Object kind = op.get("op");
        if ("add".equals(kind) && op.get("task") instanceof Map && ((Map<?, ?>) op.get("task")).get("title") instanceof String) {
            String title = (String) ((Map<?, ?>) op.get("task")).get("title");
            return "add \"" + (title.length() > 40 ? title.substring(0, 39) + "\u2026" : title) + "\"";
        }
        return String.valueOf(kind) + " task " + op.get("id");
    }

    // ---- status ------------------------------------------------------------------------------------------------------

    public int pendingCount() {
        synchronized (lock) {
            return queue.size();
        }
    }

    /** A copy of the waiting operations, oldest first. */
    public List<Map<String, Object>> queuedOps() {
        synchronized (lock) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> op : queue) {
                out.add(PyValue.copyMap(op));
            }
            return out;
        }
    }

    /** The chip state: {@code synced} (nothing waiting), {@code pending} (waiting) or {@code offline} (waiting and the last try failed). */
    public Status status() {
        synchronized (lock) {
            int pending = queue.size();
            String state = pending == 0 ? "synced" : (!error.isEmpty() ? "offline" : "pending");
            return new Status(state, pending, error, rejected, lastSyncMs);
        }
    }

    public static final class Status {
        public final String state;
        public final int pending;
        public final String lastError;
        public final int rejected;
        public final long lastSyncMs;

        Status(String state, int pending, String lastError, int rejected, long lastSyncMs) {
            this.state = state;
            this.pending = pending;
            this.lastError = lastError;
            this.rejected = rejected;
            this.lastSyncMs = lastSyncMs;
        }
    }

    // ---- public operations ---------------------------------------------------------------------------------------------

    /** Adds a task with a new push key, "Created." as its first history line and no deadline. */
    public OpResult addTask(String title, int imp, int urg) {
        return addTask(title, imp, urg, null, null, "Created.", null);
    }

    /**
     * Adds a task. {@code taskId} is only for migration (the 14 old ids); new tasks get a push key made here, so the same call
     * is safe to replay and never needs the network to pick an id. {@code expectedAt} and {@code createdAt} may be UTC text, old
     * India-time text, or an {@link Instant}; null creation time means now.
     */
    public OpResult addTask(String title, int imp, int urg, Object expectedAt, Object createdAt, String line, String taskId) {
        try {
            long now = clock.getAsLong();
            Object t = text(title, TITLE_MAX, "title", false, false);
            if (t instanceof OpResult) {
                return (OpResult) t;
            }
            if (!isLevel(imp) || !isLevel(urg)) {
                return OpResult.invalid("Importance and urgency must be whole numbers from 1 to 3.");
            }
            String tid = taskId != null && !taskId.isEmpty() ? taskId : TaskKeys.pushId(now, rand);
            if (!TaskKeys.isValidId(tid)) {
                return OpResult.invalid("That task id is not allowed.");
            }
            String created = createdAt != null ? TimeUtil.utcText(createdAt) : TimeUtil.formatMs(now);
            if (created == null) {
                return OpResult.of(false, "invalid", tid, "The creation time could not be read.");
            }
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("title", t);
            record.put("imp", (long) imp);
            record.put("urg", (long) urg);
            record.put("created_at", created);
            if (expectedAt != null && !"".equals(expectedAt)) {
                String due = TimeUtil.utcText(expectedAt);
                if (due == null) {
                    return OpResult.of(false, "invalid", tid, "The deadline could not be read.");
                }
                record.put("expected_at", due);
            }
            Object note = text(line == null ? "Created." : line, LINE_MAX, "history line", true, false);
            if (note instanceof OpResult) {
                return (OpResult) note;
            }
            Map<String, Object> op = new LinkedHashMap<>();
            op.put("op", "add");
            op.put("id", tid);
            op.put("task", record);
            op.put("at_ms", now);
            op.put("key", TaskKeys.historyKey(now, rand));
            op.put("line", note);
            return submit(op);
        } catch (RuntimeException e) {
            return OpResult.of(false, "error", "", "The task could not be added.");
        }
    }

    /**
     * Moves a task to a cell at least as high on both axes: the stored value is the higher of stored and wanted, so two phones
     * moving at once agree and nothing is ever lowered. (The "one importance step at a time" rule stays with the caller.)
     */
    public OpResult moveTask(String taskId, int imp, int urg, String line) {
        try {
            if (!TaskKeys.isValidId(taskId)) {
                return OpResult.invalid("That task id is not allowed.");
            }
            if (!isLevel(imp) || !isLevel(urg)) {
                return OpResult.of(false, "invalid", taskId, "Importance and urgency must be whole numbers from 1 to 3.");
            }
            Object note = text(line, LINE_MAX, "history line", true, true);
            if (note instanceof OpResult) {
                return (OpResult) note;
            }
            long now = clock.getAsLong();
            Map<String, Object> op = new LinkedHashMap<>();
            op.put("op", "move");
            op.put("id", taskId);
            op.put("imp", (long) imp);
            op.put("urg", (long) urg);
            op.put("at_ms", now);
            op.put("key", TaskKeys.historyKey(now, rand));
            op.put("line", ((String) note).isEmpty() ? "Moved to importance " + imp + ", urgency " + urg + "." : note);
            return submit(op);
        } catch (RuntimeException e) {
            return OpResult.of(false, "error", String.valueOf(taskId), "The task could not be moved.");
        }
    }

    /**
     * Automatic escalation: raises only {@code urg} (importance is never touched) and writes ONE history entry under the fixed
     * key {@code auto-24h} or {@code auto-1w}. It is a move underneath, so if another phone (or an earlier run) already raised it,
     * nothing is written and the result is {@code noop}. A done or deleted task is never changed. The caller decides whether it
     * may be called at all (never while Warp is not zero).
     */
    public OpResult escalateTask(String taskId, int urg, String key, String line) {
        try {
            if (!TaskKeys.isValidId(taskId)) {
                return OpResult.invalid("That task id is not allowed.");
            }
            if (!isLevel(urg)) {
                return OpResult.of(false, "invalid", taskId, "Urgency must be a whole number from 1 to 3.");
            }
            if (!TaskKeys.isAutoKey(key)) {
                return OpResult.of(false, "invalid", taskId, "That is not an automatic history key.");
            }
            Object note = text(line, LINE_MAX, "history line", true, true);
            if (note instanceof OpResult) {
                return (OpResult) note;
            }
            Map<String, Object> op = new LinkedHashMap<>();
            op.put("op", "move");
            op.put("id", taskId);
            op.put("imp", 1L);
            op.put("urg", (long) urg);
            op.put("at_ms", clock.getAsLong());
            op.put("key", key);
            op.put("line", ((String) note).isEmpty() ? "[AUTO] Urgency raised to " + urg + "." : note);
            return submit(op);
        } catch (RuntimeException e) {
            return OpResult.of(false, "error", String.valueOf(taskId), "The urgency could not be raised.");
        }
    }

    /** Marks a task deleted ({@code deleted: true}). The node stays, so the delete reaches every device and no stale copy undoes it. */
    public OpResult deleteTask(String taskId) {
        return simple("delete", taskId, null);
    }

    /** Finishing a task keeps it (greyed, can be reopened); {@code done=false} reopens it. */
    public OpResult setDone(String taskId, boolean done) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("done", done);
        return simple("done", taskId, extra);
    }

    /** Adds one history entry. A caller that retries the same event passes the same {@code key} so it is written once. */
    public OpResult appendHistory(String taskId, String line, String key) {
        try {
            Object note = text(line, LINE_MAX, "history line", true, false);
            if (note instanceof OpResult) {
                return (OpResult) note;
            }
            if (key != null && !TaskKeys.HISTORY_KEY.matcher(key).matches() && !TaskKeys.isAutoKey(key)) {
                return OpResult.of(false, "invalid", String.valueOf(taskId), "That history key is not allowed.");
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("line", note);
            if (key != null) {
                extra.put("key", key);
            }
            return simple("history", taskId, extra);
        } catch (RuntimeException e) {
            return OpResult.of(false, "error", String.valueOf(taskId), "The history line could not be added.");
        }
    }

    /** Marker for {@link #setFields}: keep the deadline as it is. */
    public static final Object UNCHANGED = new Object();

    /**
     * Changes the title and/or the deadline. {@code title == null} keeps the title; {@code expectedAt == null} CLEARS the
     * deadline; {@link #UNCHANGED} keeps it.
     */
    public OpResult setFields(String taskId, String title, Object expectedAt, String line) {
        try {
            Map<String, Object> fields = new LinkedHashMap<>();
            if (title != null) {
                Object t = text(title, TITLE_MAX, "title", false, false);
                if (t instanceof OpResult) {
                    return (OpResult) t;
                }
                fields.put("title", t);
            }
            if (expectedAt != UNCHANGED) {
                if (expectedAt == null || "".equals(expectedAt)) {
                    fields.put("expected_at", null);
                } else {
                    String due = TimeUtil.utcText(expectedAt);
                    if (due == null) {
                        return OpResult.of(false, "invalid", String.valueOf(taskId), "The deadline could not be read.");
                    }
                    fields.put("expected_at", due);
                }
            }
            if (fields.isEmpty()) {
                return OpResult.of(false, "invalid", String.valueOf(taskId), "Nothing to change.");
            }
            Object note = text(line, LINE_MAX, "history line", true, true);
            if (note instanceof OpResult) {
                return (OpResult) note;
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("fields", fields);
            extra.put("line", note);
            return simple("set", taskId, extra);
        } catch (RuntimeException e) {
            return OpResult.of(false, "error", String.valueOf(taskId), "The task could not be changed.");
        }
    }

    /**
     * Sends the queued operations in order. Stops at the first one the cloud cannot be reached for, so the order is kept.
     * A refused operation is dropped and counted. Never throws.
     */
    public FlushResult flush() {
        return flush(false);
    }

    /**
     * Same as {@link #flush()}. Unless {@code force} is true, nothing is tried while {@link #setUnreachableReason} says Firebase cannot
     * be used (the queue just waits); {@code force} tries anyway, for the case where that hint is wrong.
     */
    public FlushResult flush(boolean force) {
        int sent = 0;
        try {
            String why = force ? "" : whyNot();
            if (!why.isEmpty()) {
                synchronized (lock) {
                    if (!queue.isEmpty() && error.isEmpty()) {
                        error = why;                         // the chip shows Offline while changes wait
                    }
                    return new FlushResult(0, queue.size(), error);
                }
            }
            synchronized (sendLock) {
                while (true) {
                    Map<String, Object> op;
                    synchronized (lock) {
                        if (queue.isEmpty()) {
                            break;
                        }
                        op = queue.get(0);
                    }
                    try {
                        apply(op);
                    } catch (CloudException e) {
                        if (!e.isRejected()) {
                            synchronized (lock) {
                                error = nonEmpty(redactor.redact(e.getMessage()), "Could not reach Firebase.");
                                op.put("tries", PyValue.intOr(op.get("tries"), 0) + 1);
                            }
                            persist();
                            break;
                        }
                        synchronized (lock) {
                            rejected++;               // the rules refused it: final, so it leaves the queue
                        }
                        noteRejection(op, nonEmpty(redactor.redact(e.getMessage()), "Firebase refused this change."));
                    } catch (RuntimeException e) {
                        synchronized (lock) {
                            rejected++;               // a bug or a bad operation must not block the ones behind it
                        }
                        noteRejection(op, "it could not be sent.");
                    }
                    synchronized (lock) {
                        if (!queue.isEmpty() && queue.get(0) == op) {
                            queue.remove(0);
                        }
                        error = "";
                        lastSyncMs = clock.getAsLong();
                    }
                    sent++;
                    persist();
                }
            }
        } catch (RuntimeException e) {
            // flush must never throw
        }
        if (sent > 0) {
            event("Sent " + sent + " waiting change" + (sent == 1 ? "" : "s") + " to Firebase.");
        }
        synchronized (lock) {
            return new FlushResult(sent, queue.size(), error);
        }
    }

    public static final class FlushResult {
        public final int sent;
        public final int left;
        public final String error;

        FlushResult(int sent, int left, String error) {
            this.sent = sent;
            this.left = left;
            this.error = error;
        }
    }

    // ---- internals -------------------------------------------------------------------------------------------------------

    private static boolean isLevel(int v) {
        return v >= 1 && v <= 3;
    }

    private static String nonEmpty(String s, String dflt) {
        return s == null || s.isEmpty() ? dflt : s;
    }

    /** Returns the cleaned text, or an {@link OpResult} when it is not allowed. */
    private Object text(String value, int limit, String what, boolean cut, boolean allowEmpty) {
        String text = PyValue.strip(redactor.redact(value == null ? "" : value));
        if (text.isEmpty() && !allowEmpty) {
            return OpResult.invalid("The " + what + " cannot be empty.");
        }
        if (text.length() > limit) {
            if (!cut) {
                return OpResult.invalid("The " + what + " is longer than " + limit + " characters.");
            }
            int end = limit - 1;
            if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;                                // never split an emoji in half
            }
            text = text.substring(0, end) + "\u2026";
        }
        return text;
    }

    private OpResult simple(String kind, String taskId, Map<String, Object> extra) {
        try {
            if (!TaskKeys.isValidId(taskId)) {
                return OpResult.invalid("That task id is not allowed.");
            }
            long now = clock.getAsLong();
            Map<String, Object> op = new LinkedHashMap<>();
            op.put("op", kind);
            op.put("id", taskId);
            op.put("at_ms", now);
            if (extra != null) {
                op.putAll(extra);
            }
            if (kind.equals("history") || kind.equals("set") || kind.equals("done")) {
                Object given = op.get("key");
                op.put("key", given != null && !"".equals(given) ? given : TaskKeys.historyKey(now, rand));
            }
            return submit(op);
        } catch (RuntimeException e) {
            return OpResult.of(false, "error", String.valueOf(taskId), "The change could not be made.");
        }
    }

    private String newOpId(long at) {
        double r = rand != null ? rand.getAsDouble() : secure.nextDouble();
        return String.format("%d-%04x-%06d", at, opSeq.incrementAndGet() & 0xffff, (int) (r * 1e6));
    }

    /** Sends now when the queue is empty; otherwise goes behind the queue (order is kept). An unreachable cloud queues it. */
    private OpResult submit(Map<String, Object> op) {
        op.put("op_id", newOpId(((Number) op.get("at_ms")).longValue()));
        String id = (String) op.get("id");
        boolean behind;
        synchronized (lock) {
            behind = !queue.isEmpty();
            if (behind) {
                if (queue.size() >= maxQueue) {
                    return OpResult.of(false, "full", id, "Too many changes are waiting to be sent. Reconnect and try again.");
                }
                queue.add(op);
            }
        }
        if (behind) {
            persist();
            flush();
            boolean still = false;
            synchronized (lock) {
                for (Map<String, Object> o : queue) {
                    if (op.get("op_id").equals(o.get("op_id"))) {
                        still = true;
                        break;
                    }
                }
            }
            return OpResult.of(true, still ? "queued" : "sent", id, still ? "Waiting for the connection." : "");
        }
        String why = whyNot();
        if (!why.isEmpty()) {
            return queueAfterFailure(op, new CloudException(why));      // no use waiting for a time-out: keep it and send it later
        }
        OpResult result;
        try {
            result = apply(op);
        } catch (CloudException e) {
            if (e.isRejected()) {
                synchronized (lock) {
                    rejected++;
                }
                persist();
                return OpResult.of(false, "rejected", id, nonEmpty(redactor.redact(e.getMessage()), "Firebase refused this change."));
            }
            return queueAfterFailure(op, e);
        } catch (RuntimeException e) {
            synchronized (lock) {
                rejected++;
            }
            persist();
            return OpResult.of(false, "error", id, "The change could not be made.");
        }
        synchronized (lock) {
            error = "";
            lastSyncMs = clock.getAsLong();
        }
        return result;
    }

    private OpResult queueAfterFailure(Map<String, Object> op, CloudException e) {
        String id = (String) op.get("id");
        synchronized (lock) {
            error = nonEmpty(redactor.redact(e.getMessage()), "Could not reach Firebase.");
            if (queue.size() >= maxQueue) {
                return OpResult.of(false, "full", id, "Too many changes are waiting to be sent. Reconnect and try again.");
            }
            op.put("tries", 1L);
            queue.add(op);
        }
        persist();
        event("A change (" + describe(op) + ") is waiting for the connection: " + nonEmpty(error, "Could not reach Firebase."));
        return OpResult.of(true, "queued", id, "Saved here; it will be sent when Firebase can be reached.");
    }

    private void persist() {
        if (queueStore == null) {
            return;
        }
        List<Map<String, Object>> copy;
        int rej;
        synchronized (lock) {
            copy = new ArrayList<>();
            for (Map<String, Object> op : queue) {
                copy.add(PyValue.copyMap(op));
            }
            rej = rejected;
        }
        try {
            queueStore.save(copy, rej);
        } catch (RuntimeException e) {
            // saving the queue is best effort
        }
    }

    private static Map<String, Object> entry(long at, String line) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("at_ms", at);
        e.put("line", line);
        return e;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return (Map<String, Object>) o;
    }

    /** Runs one operation against the cloud. Throws {@link CloudException} when the cloud cannot be used. */
    @SuppressWarnings("unchecked")
    private OpResult apply(final Map<String, Object> op) {
        final String kind = (String) op.get("op");
        final String tid = (String) op.get("id");
        final String node = "ksm/tasks/" + tid;
        final long at = ((Number) op.get("at_ms")).longValue();
        final String key = (String) op.get("key");

        if (kind.equals("add")) {
            final Map<String, Object> record = PyValue.copyMap(asMap(op.get("task")));
            record.put("updated_at", CloudStore.SERVER_TIME);
            Map<String, Object> hist = new LinkedHashMap<>();
            Object line = op.get("line");
            hist.put(key, entry(at, line == null || "".equals(line) ? "Created." : (String) line));
            record.put("history", hist);
            CloudStore.TxResult r = cloud.transaction(node, new CloudStore.TxFunction() {
                @Override
                public Object apply(Object current) {
                    if (current != null) {
                        throw new TransactionAbort();   // already there: an earlier send arrived, so never a second copy
                    }
                    return PyValue.copy(record);
                }
            });
            return new OpResult(true, r.committed ? "sent" : "noop", tid, r.committed ? "" : "The task was already added.",
                    r.value instanceof Map ? asMap(r.value) : null);
        }

        if (kind.equals("move")) {
            final String[] why = {""};
            final long wantImp = ((Number) op.get("imp")).longValue();
            final long wantUrg = ((Number) op.get("urg")).longValue();
            CloudStore.TxResult r = cloud.transaction(node, new CloudStore.TxFunction() {
                @Override
                public Object apply(Object current) {
                    why[0] = "";
                    if (!(current instanceof Map) || !((Map<?, ?>) current).containsKey("title")) {
                        why[0] = "missing";
                        throw new TransactionAbort();
                    }
                    Map<String, Object> cur = asMap(current);
                    if (Boolean.TRUE.equals(cur.get("deleted"))) {
                        why[0] = "deleted";
                        throw new TransactionAbort();
                    }
                    long imp = Math.max(PyValue.intOr(cur.get("imp"), 1), wantImp);
                    long urg = Math.max(PyValue.intOr(cur.get("urg"), 1), wantUrg);
                    if (PyValue.numEquals(cur.get("imp"), imp) && PyValue.numEquals(cur.get("urg"), urg)) {
                        why[0] = "noop";
                        throw new TransactionAbort();
                    }
                    Map<String, Object> neu = PyValue.copyMap(cur);
                    neu.put("imp", imp);
                    neu.put("urg", urg);
                    neu.put("updated_at", CloudStore.SERVER_TIME);
                    Map<String, Object> hist = neu.get("history") instanceof Map ? asMap(neu.get("history")) : new LinkedHashMap<String, Object>();
                    Object line = op.get("line");
                    hist.put(key, entry(at, line == null || "".equals(line)
                            ? "Moved to importance " + imp + ", urgency " + urg + "." : (String) line));
                    neu.put("history", hist);
                    return neu;
                }
            });
            if (r.committed) {
                return new OpResult(true, "sent", tid, "", r.value instanceof Map ? asMap(r.value) : null);
            }
            String w = why[0].isEmpty() ? "noop" : why[0];
            String msg = w.equals("missing") ? "That task is not in Firebase."
                    : w.equals("deleted") ? "That task was deleted." : "The task was already at that cell or higher.";
            return new OpResult(w.equals("noop") || w.equals("deleted"), w, tid, msg, r.value instanceof Map ? asMap(r.value) : null);
        }

        // The other operations change an existing task with one multi-path update of only the touched fields.
        if (cloud.get(node + "/title") == null) {
            return OpResult.of(false, "missing", tid, "That task is not in Firebase.");
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("updated_at", CloudStore.SERVER_TIME);
        if (kind.equals("delete")) {
            changes.put("deleted", Boolean.TRUE);
        } else if (kind.equals("done")) {
            boolean done = Boolean.TRUE.equals(op.get("done"));
            changes.put("done", done);
            if (done) {
                changes.put("done_at", at);
            }
            changes.put("history/" + key, entry(at, done ? "Marked done." : "Reopened."));
        } else if (kind.equals("history")) {
            changes.put("history/" + key, entry(at, (String) op.get("line")));
        } else if (kind.equals("set")) {
            Map<String, Object> fields = asMap(op.get("fields"));
            for (Map.Entry<String, Object> f : fields.entrySet()) {
                changes.put(f.getKey(), f.getValue());           // a null value deletes the field (clears the deadline)
            }
            Object line = op.get("line");
            if (line != null && !"".equals(line)) {
                changes.put("history/" + key, entry(at, (String) line));
            }
        } else {
            throw new IllegalArgumentException("unknown operation " + kind);
        }
        cloud.update(node, changes);
        return OpResult.of(true, "sent", tid, "");
    }
}
