package com.ksm.central.v2.core;

import java.util.Locale;

/** Log levels with the same names as the desktop's LOG_LEVEL setting. */
public enum LogLevel {
    DEBUG(10), INFO(20), WARNING(30), ERROR(40);

    public final int rank;

    LogLevel(int rank) {
        this.rank = rank;
    }

    /** Accepts the four names in any case, plus WARN; anything else gives DEBUG (log everything). */
    public static LogLevel fromName(String name) {
        if (name != null) {
            String n = name.trim().toUpperCase(Locale.ROOT);
            if ("WARN".equals(n)) {
                return WARNING;
            }
            for (LogLevel l : values()) {
                if (l.name().equals(n)) {
                    return l;
                }
            }
        }
        return DEBUG;
    }

    public String padded() {
        StringBuilder sb = new StringBuilder(name());
        while (sb.length() < 7) {
            sb.append(' ');
        }
        return sb.toString();
    }
}
