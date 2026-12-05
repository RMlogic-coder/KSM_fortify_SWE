package com.ksm.central.v2.core;

import java.time.Instant;
import java.util.regex.Pattern;

/**
 * The testing time warp (Warp Days / Hours) of the desktop, the twin of {@code TaskStore.set_time_warp} and
 * {@code WebAPI.apply_warp}. The Matrix works with {@code real time + offset}; while the offset is not zero NOTHING is saved to
 * Firebase by automatic escalation ({@link EscalationRunner}). Applying replaces the offset, it does not add to it, and applying
 * 0 and 0 switches the warp off.
 * <p>
 * Same texts as the desktop. Differences on purpose: an empty box means 0 (like the page's {@code value || "0"}); numbers that the
 * desktop would crash on (infinity, or a date beyond the year 9999) get a sentence instead. Thread safe. Java 8 APIs only.
 */
public final class Warp {
    public static final String BAD_NUMBERS = "Warp days/hours must be numbers.";
    public static final String TOO_LARGE = "That Warp is too large: the date would leave the years 1 to 9999.";
    /** About 1580 years either way: from today that stays inside the years 1 to 9999. */
    static final double LIMIT_MS = 5.0e13;

    private static final Pattern NUMBER = Pattern.compile("^[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?$");

    private volatile long offsetMs = 0L;

    /**
     * Sets the warp from the two boxes of the screen.
     * @return null when it was applied, otherwise the sentence to show (and nothing changed)
     */
    public String apply(String days, String hours) {
        double d = parse(days);
        double h = parse(hours);
        if (Double.isNaN(d) || Double.isNaN(h)) {
            return BAD_NUMBERS;
        }
        double ms = d * 86400000.0 + h * 3600000.0;
        if (Double.isNaN(ms) || Double.isInfinite(ms) || Math.abs(ms) > LIMIT_MS) {
            return TOO_LARGE;
        }
        offsetMs = Math.round(ms);
        return null;
    }

    /** The number in a box, or NaN when it is not one. A box that is empty (or only spaces) is 0. */
    private static double parse(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return 0.0;
        }
        if (!NUMBER.matcher(t).matches()) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    public boolean isWarped() {
        return offsetMs != 0L;
    }

    public long offsetMs() {
        return offsetMs;
    }

    /** The time the screen works with: the real time plus the offset. */
    public Instant now(Instant real) {
        return real.plusMillis(offsetMs);
    }

    /** Empty when Warp is off, otherwise a short line such as {@code Warp +1d 2h}. */
    public String describe() {
        long ms = offsetMs;
        if (ms == 0L) {
            return "";
        }
        long totalMin = Math.abs(ms) / 60000L;
        long days = totalMin / 1440L;
        long hours = (totalMin % 1440L) / 60L;
        long mins = totalMin % 60L;
        StringBuilder b = new StringBuilder("Warp ").append(ms < 0 ? "-" : "+");
        if (days > 0) {
            b.append(days).append("d ");
        }
        if (hours > 0) {
            b.append(hours).append("h ");
        }
        if (mins > 0 || (days == 0 && hours == 0)) {
            b.append(mins).append("m");
        }
        return b.toString().trim();
    }
}
