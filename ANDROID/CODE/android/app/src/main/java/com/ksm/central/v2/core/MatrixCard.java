package com.ksm.central.v2.core;

import java.util.List;

/**
 * One task as the Matrix screen draws it: a chip in its cell, a line in the URGENT NOW or TO-DO panel, and the TASK DETAILS.
 * Built by {@link TaskStoreCore#cards}. Read-only. The rules come from the desktop ({@code data_store.all_tasks} and
 * {@code renderMatrix} in {@code app.js}).
 */
public final class MatrixCard {
    public final String id;
    public final String title;
    public final int imp;
    /** The urgency to SHOW: the stored one, or the higher one that automatic escalation computes (rule 7). */
    public final int urg;
    /** UTC text as stored, or "". */
    public final String createdUtc;
    /** UTC text as stored, or "" when there is no deadline. */
    public final String dueUtc;
    /** Local {@code YYYY-MM-DD HH:MM:SS}, or "" (shown as "no deadline" in the details). */
    public final String dueLocal;
    /** One line per history entry, oldest first: {@code [local time] text}. */
    public final List<String> history;
    /** "2d 3h 5m", "3h 5m", "OVERDUE" or "" (no deadline). */
    public final String remaining;
    public final boolean overdue;
    /** The last history line is an automatic change: the chip time is drawn in the warning colour (not when overdue). */
    public final boolean auto;
    /** Goes in the URGENT NOW panel (otherwise TO-DO). */
    public final boolean urgentNow;

    MatrixCard(String id, String title, int imp, int urg, String createdUtc, String dueUtc, String dueLocal,
               List<String> history, String remaining, boolean overdue, boolean auto, boolean urgentNow) {
        this.id = id;
        this.title = title;
        this.imp = imp;
        this.urg = urg;
        this.createdUtc = createdUtc;
        this.dueUtc = dueUtc;
        this.dueLocal = dueLocal;
        this.history = history;
        this.remaining = remaining;
        this.overdue = overdue;
        this.auto = auto;
        this.urgentNow = urgentNow;
    }

    /** "imp,urg": the cell this card belongs to. */
    public String cellKey() {
        return imp + "," + urg;
    }

    /** The desktop's remaining-time text for a deadline and the current time (whole seconds). */
    public static String remainingText(long dueEpochSec, long nowEpochSec) {
        long total = dueEpochSec - nowEpochSec;
        if (total <= 0) {
            return "OVERDUE";
        }
        long d = total / 86400;
        long h = (total % 86400) / 3600;
        long m = (total % 3600) / 60;
        return d > 0 ? (d + "d " + h + "h " + m + "m") : (h + "h " + m + "m");
    }

    /** The desktop's rule for the URGENT NOW panel. */
    public static boolean isUrgentNow(int imp, int urg) {
        return (urg == 3 && imp >= 2) || (urg == 2 && imp == 3);
    }
}
