package com.ksm.central.v2.core;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * The one answer of the top-bar chip and the MOBILE SYNC panel (phase A19): the Java twin of {@code WebAPI.get_sync_status}. Each online
 * copy (tasks, chat, records, settings) reports its state; the summary is {@code off}, {@code offline}, {@code pending} or {@code synced}
 * over the parts whose switch is on. Pure Java.
 */
public final class SyncSummary {
    /** One online copy as {@link #compute} needs it. */
    public static final class Part {
        public final String name;
        public final String state;
        public final boolean switchOn;
        public final int pending;
        public final String lastError;

        public Part(String name, String state, boolean switchOn, int pending, String lastError) {
            this.name = name;
            this.state = state == null ? "off" : state;
            this.switchOn = switchOn;
            this.pending = Math.max(0, pending);
            this.lastError = lastError == null ? "" : lastError;
        }
    }

    public final String state;
    public final String label;
    public final int pending;
    public final String lastSync;
    public final String error;

    private SyncSummary(String state, String label, int pending, String lastSync, String error) {
        this.state = state;
        this.label = label;
        this.pending = pending;
        this.lastSync = lastSync;
        this.error = error;
    }

    public static SyncSummary compute(List<Part> parts, long lastSyncMs, ZoneId zone) {
        List<Part> active = new ArrayList<>();
        int pending = 0;
        for (Part p : parts) {
            if (p.switchOn) {
                active.add(p);
                pending += p.pending;
            }
        }
        String state;
        boolean offline = false;
        boolean anyPending = false;
        for (Part p : active) {
            offline |= p.state.equals("offline") || p.state.equals("migration");
            anyPending |= p.state.equals("pending");
        }
        if (active.isEmpty()) {
            state = "off";
        } else if (offline) {
            state = "offline";
        } else if (pending > 0 || anyPending) {
            state = "pending";
        } else {
            state = "synced";
        }
        String last = lastSyncMs > 0 ? TimeUtil.localTextFromMs(lastSyncMs, zone) : "";
        String label = state.equals("off") ? "Off" : state.equals("synced") ? "Synced" : state.equals("offline") ? "Offline"
                : (pending > 0 ? "Pending " + pending : "Pending");
        String error = "";
        if (state.equals("offline")) {
            for (Part p : active) {
                if (!p.lastError.isEmpty()) {
                    error = p.lastError;
                    break;
                }
            }
        }
        return new SyncSummary(state, label, pending, last, error);
    }

    /** The line under SYNC NOW (twin of showSyncLast in app.js). */
    public String lastSyncLine() {
        if (state.equals("off")) {
            return "Last sync: nothing is sent online (every online-copy switch is off)";
        }
        return lastSync.isEmpty() ? "Last sync: not yet in this run" : "Last sync: " + lastSync;
    }

    /** The chip's tooltip (twin of refreshSyncChip in app.js). */
    public String tip() {
        String tip = state.equals("off") ? "Nothing is sent online: every online-copy switch is off."
                : (lastSync.isEmpty() ? "Not synced yet in this run." : "Last sync: " + lastSync);
        return error.isEmpty() ? tip : tip + "\n" + error;
    }
}
