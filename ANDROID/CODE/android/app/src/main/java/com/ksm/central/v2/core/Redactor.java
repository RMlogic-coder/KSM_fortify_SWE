package com.ksm.central.v2.core;

/**
 * Removes secrets from text that is about to leave the phone (task titles, history lines, chat text). The app passes
 * a redactor built on {@link LogScrubber} and the saved secrets; tests pass their own.
 */
public interface Redactor {
    Redactor NONE = new Redactor() {
        @Override
        public String redact(String text) {
            return text;
        }
    };

    String redact(String text);
}
