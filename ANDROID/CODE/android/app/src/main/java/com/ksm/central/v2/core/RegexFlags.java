package com.ksm.central.v2.core;

import java.util.regex.Pattern;

/**
 * Python's regex is Unicode-aware by default. On the JVM that needs {@code UNICODE_CHARACTER_CLASS}; Android's regex engine (ICU) refuses
 * that flag with IllegalArgumentException but is already Unicode-aware, so there the flag must be left out.
 */
final class RegexFlags {
    /** {@code UNICODE_CHARACTER_CLASS} where the platform supports it, else 0. */
    static final int UNICODE_CLASS = detect();

    private RegexFlags() {
    }

    private static int detect() {
        try {
            Pattern.compile("a", Pattern.UNICODE_CHARACTER_CLASS);
            return Pattern.UNICODE_CHARACTER_CLASS;
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
