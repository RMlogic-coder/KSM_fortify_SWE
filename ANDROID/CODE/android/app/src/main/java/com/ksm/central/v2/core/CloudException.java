package com.ksm.central.v2.core;

/**
 * The cloud could not be used. Two kinds, because they need opposite handling (guide section 3, item 9):
 * <ul>
 * <li>{@link Kind#UNREACHABLE}: no network, timeout, server trouble. The operation is kept and sent again later.</li>
 * <li>{@link Kind#REJECTED}: the database rules refused the write (permission denied, validation failed). Retrying
 * can never help, so the operation is shown as refused and dropped, never retried forever.</li>
 * </ul>
 * The message is written for the person to read.
 */
public class CloudException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Kind { UNREACHABLE, REJECTED }

    private final Kind kind;

    public CloudException(String message) {
        this(Kind.UNREACHABLE, message);
    }

    public CloudException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    public boolean isRejected() {
        return kind == Kind.REJECTED;
    }
}
