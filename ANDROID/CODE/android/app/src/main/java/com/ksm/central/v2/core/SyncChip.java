package com.ksm.central.v2.core;

import java.time.ZoneId;

/**
 * What the online-copy chip says: {@code Synced}, {@code Pending N}, {@code Offline} or {@code Off}. The Java twin of
 * {@code TaskStore.status()} and the label rules of {@code WebAPI.get_sync_status} (the desktop has the same chip). The tasks are
 * the only online copy the phone has so far, so the chip describes them.
 * <ul>
 * <li>{@code off}: the phone cannot talk to Firebase at all yet (not set up, or not signed in).</li>
 * <li>{@code offline}: it can, but the connection is down or the last try failed; also the layout migration case (like the desktop).</li>
 * <li>{@code pending}: changes are waiting, or the live list has not arrived yet.</li>
 * <li>{@code synced}: nothing waits and the live listener has delivered.</li>
 * </ul>
 * On the desktop an error text is what makes the state "offline"; the phone's Firebase SDK reports a lost connection through
 * {@code .info/connected} instead of an error, so {@code connected == false} counts as offline here.
 */
public final class SyncChip {
    public static final String OFF_TIP = "Nothing is sent online: this phone is not set up for Firebase or not signed in yet.";
    public static final String OFFLINE_TEXT = "The phone is offline or Firebase cannot be reached.";

    public final String state;
    public final String label;
    public final String tip;

    private SyncChip(String state, String label, String tip) {
        this.state = state;
        this.label = label;
        this.tip = tip;
    }

    /**
     * @param core      the tasks' state ({@link TaskStoreCore#status()})
     * @param queue     the waiting operations' state ({@link TaskOps#status()})
     * @param connected Firebase's own connection flag
     * @param canTalk   the phone is set up for Firebase and signed in
     */
    public static SyncChip compute(TaskStoreCore.Status core, TaskOps.Status queue, boolean connected, boolean canTalk, ZoneId zone) {
        if (!canTalk) {
            return new SyncChip("off", "Off", OFF_TIP);
        }
        String error = !core.lastError.isEmpty() ? core.lastError : queue.lastError;
        int pending = queue.pending;
        String state;
        if (core.migrationNeeded) {
            state = "offline";                                   // the desktop's chip says Offline for this too
        } else if (!core.ready) {
            state = error.isEmpty() ? "pending" : "offline";
        } else if (pending > 0) {
            state = error.isEmpty() ? "pending" : "offline";
        } else if (core.listening && core.seen) {
            state = "synced";
        } else {
            state = error.isEmpty() ? "pending" : "offline";
        }
        if (!connected) {
            state = "offline";
        }
        if (error.isEmpty() && !connected) {
            error = OFFLINE_TEXT;
        }
        if (core.migrationNeeded && error.isEmpty()) {
            error = TaskStoreCore.MIGRATION_TEXT;
        }
        String label = state.equals("synced") ? "Synced" : state.equals("offline") ? "Offline"
                : (pending > 0 ? "Pending " + pending : "Pending");
        String tip = queue.lastSyncMs > 0 ? "Last sync: " + TimeUtil.localTextFromMs(queue.lastSyncMs, zone) : "Not synced yet in this run.";
        if (!error.isEmpty() && !state.equals("synced")) {
            tip += "\n" + error;
        }
        return new SyncChip(state, label, tip);
    }
}
