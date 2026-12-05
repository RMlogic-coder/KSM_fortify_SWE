package com.ksm.central.v2.core;

import java.util.Collection;
import java.util.regex.Pattern;

/**
 * Removes secrets from any text before it is logged or shown. Does what the desktop does (replaces every stored secret
 * with ***) and also hides key-shaped text that was never saved, such as a key pasted into a chat message.
 */
public final class LogScrubber {
    private static final Pattern GROQ_KEY = Pattern.compile("gsk_[0-9A-Za-z]{16,}");
    private static final Pattern GOOGLE_KEY = Pattern.compile("AIza[0-9A-Za-z_\\-]{20,}");
    private static final Pattern KEY_PARAM = Pattern.compile(
            "(?i)(api[_-]?key|authorization|bearer|x-goog-api-key)(\\s*[=:]\\s*|\\s+)[^\\s&\"']{8,}");

    private LogScrubber() {
    }

    public static String redact(String text, Collection<String> secrets) {
        if (text == null) {
            return "";
        }
        String out = text;
        if (secrets != null) {
            for (String s : secrets) {
                if (s != null && s.length() >= 6 && out.contains(s)) {
                    out = out.replace(s, "***");
                }
            }
        }
        out = GROQ_KEY.matcher(out).replaceAll("gsk_***");
        out = GOOGLE_KEY.matcher(out).replaceAll("AIza***");
        out = KEY_PARAM.matcher(out).replaceAll("$1$2***");
        return out;
    }
}
