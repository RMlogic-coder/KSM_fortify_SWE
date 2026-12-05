package com.ksm.central.v2.core;

/**
 * The periodic housekeeping of the phone's online copy: send what waits, then save automatic escalation. The Java twin of the
 * desktop's watchdog ({@code TaskStore._watch}) plus the escalation call on every refresh. The app calls {@link #tick()} about every
 * 30 seconds, and whenever the connection or the task list changes, ON THE BACKGROUND THREAD (it can block while it talks to Firebase).
 * <p>
 * While Firebase's own connection flag says "down", the queue is not tried (no waiting for a time-out); but every
 * {@link #FORCE_EVERY} ticks it is tried anyway, in case the flag is wrong. Thread safe.
 */
public final class SyncWorker {
    public static final int FORCE_EVERY = 4;

    private final TaskOps ops;
    private final EscalationRunner escalation;
    private int ticks = 0;

    public SyncWorker(TaskOps ops, EscalationRunner escalation) {
        this.ops = ops;
        this.escalation = escalation;
    }

    /** One round: replay the waiting changes in order, then escalate. Never throws. */
    public synchronized void tick() {
        try {
            ticks++;
            if (ops.pendingCount() > 0) {
                boolean force = !ops.isReachable() && ticks % FORCE_EVERY == 0;
                ops.flush(force);
            }
            escalation.run();
        } catch (RuntimeException e) {
            // housekeeping must never break the app
        }
    }
}
