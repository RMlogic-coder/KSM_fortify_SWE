package com.ksm.central.v2.core;

/** Result of checking one value: the desktop's {@code Validation}. */
public final class Validation {
    public final boolean ok;
    public final String value;
    public final String error;
    public final String warning;

    private Validation(boolean ok, String value, String error, String warning) {
        this.ok = ok;
        this.value = value;
        this.error = error;
        this.warning = warning;
    }

    public static Validation ok(String value) {
        return new Validation(true, value, "", "");
    }

    public static Validation ok(String value, String warning) {
        return new Validation(true, value, "", warning == null ? "" : warning);
    }

    public static Validation fail(String error) {
        return new Validation(false, "", error, "");
    }
}
