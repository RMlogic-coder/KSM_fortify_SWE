package com.ksm.central.v2.core;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * WHEN automatic escalation is saved: the Java twin of {@code TaskStore.run_auto_escalation} and {@code _send_escalations}
 * (data_store.py). {@link Escalation} decides what to change; {@link TaskOps#escalateTask} saves it under the fixed keys
 * {@code auto-24h} and {@code auto-1w}, so two devices doing it at once leave ONE change and ONE history line.
 * <ul>
 * <li>Writes nothing while Warp is not zero, while the layout is not ready, or for a done, deleted or already-urgent-enough task.</li>
 * <li>Uses the REAL clock: a saved value must never come from the warp.</li>
 * <li>Looks at the snapshot WITH the waiting operations on top, so a change that is still queued is not made twice.</li>
 * <li>A change is tried once per run of the app: its (task, key) pair goes into a handled set whatever the answer, except a
 * network-type failure ({@code error}, {@code full}), which waits {@link #RETRY_MS} and is tried again.</li>
 * <li>A change made while the phone is offline is queued by {@link TaskOps} and counts as handled.</li>
 * </ul>
 * Blocks while it talks to Firebase: call it from the background thread, never from the main thread. Thread safe.
 */
public final class EscalationRunner {
    public static final long RETRY_MS = 30_000L;

    /** What one run found and saved. */
    public static final class Result {
        /** How many changes were found to save. */
        public final int found;
        /** How many of them were sent or queued. */
        public final int saved;

        Result(int found, int saved) {
            this.found = found;
            this.saved = saved;
        }

        @Override
        public String toString() {
            return "Result{found=" + found + ", saved=" + saved + "}";
        }
    }

    private static final Result NOTHING = new Result(0, 0);

    private final TaskStoreCore store;
    private final TaskOps ops;
    private final Warp warp;
    private final LongSupplier clock;
    private final Set<String> handled = new HashSet<>();
    private long nextAllowedMs = 0L;

    /** @param clock the REAL time in milliseconds (never the warped time); null = the system clock */
    public EscalationRunner(TaskStoreCore store, TaskOps ops, Warp warp, LongSupplier clock) {
        this.store = store;
        this.ops = ops;
        this.warp = warp;
        this.clock = clock != null ? clock : new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        };
    }

    /** Finds what must be escalated now and saves it. Never throws. */
    public synchronized Result run() {
        try {
            long nowMs = clock.getAsLong();
            if (!store.isReady() || warp.isWarped() || nowMs < nextAllowedMs) {
                return NOTHING;
            }
            List<Escalation.Change> todo = Escalation.pending(store.viewSnapshot(ops.queuedOps()), Instant.ofEpochMilli(nowMs), handled);
            if (todo.isEmpty()) {
                return NOTHING;
            }
            int saved = 0;
            for (Escalation.Change c : todo) {
                if (warp.isWarped()) {                       // Warp may have been switched on while this ran: write nothing
                    break;
                }
                OpResult res = ops.escalateTask(c.taskId, c.urgency, c.key, c.line);
                if (res.state.equals("error") || res.state.equals("full")) {
                    nextAllowedMs = clock.getAsLong() + RETRY_MS;
                    break;
                }
                handled.add(Escalation.handledKey(c.taskId, c.key));
                if (res.state.equals("sent") || res.state.equals("queued")) {
                    saved++;
                }
            }
            return new Result(todo.size(), saved);
        } catch (RuntimeException e) {
            nextAllowedMs = clock.getAsLong() + RETRY_MS;     // escalation must never break the screen
            return NOTHING;
        }
    }

    /** How many (task, key) pairs this run of the app has handled (for tests and the log). */
    public synchronized int handledCount() {
        return handled.size();
    }
}
