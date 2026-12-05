package com.ksm.central.v2.core;

/**
 * Sorts a Firebase Realtime Database error into the two kinds {@link CloudException} knows (guide section 3, item 9):
 * a REFUSED write is final (the rules said no), everything else is trouble with the connection or the server and may be tried again.
 * Pure Java: the Android adapter passes {@code DatabaseError.getCode()} here, so the sorting is unit tested.
 */
public final class CloudErrors {
    // The codes of com.google.firebase.database.DatabaseError (they are public constants of the SDK and never change).
    public static final int DATA_STALE = -1;
    public static final int OPERATION_FAILED = -2;
    public static final int PERMISSION_DENIED = -3;
    public static final int DISCONNECTED = -4;
    public static final int EXPIRED_TOKEN = -6;
    public static final int INVALID_TOKEN = -7;
    public static final int MAX_RETRIES = -8;
    public static final int OVERRIDDEN_BY_SET = -9;
    public static final int UNAVAILABLE = -10;
    public static final int USER_CODE_EXCEPTION = -11;
    public static final int NETWORK_ERROR = -24;
    public static final int WRITE_CANCELED = -25;

    private CloudErrors() {
    }

    /** REJECTED only for "permission denied" (the rules refuse this write, also when a value fails their checks). */
    public static CloudException.Kind kindFor(int code) {
        return code == PERMISSION_DENIED ? CloudException.Kind.REJECTED : CloudException.Kind.UNREACHABLE;
    }

    /**
     * Reads (the SDK's {@code get()}) report a failure as an exception with text, not a code. "Permission denied" is the only final one.
     */
    public static CloudException.Kind kindForMessage(String message) {
        String m = message == null ? "" : message.toLowerCase(java.util.Locale.ROOT);
        return m.contains("permission denied") || m.contains("permission_denied") ? CloudException.Kind.REJECTED
                : CloudException.Kind.UNREACHABLE;
    }

    /** A sentence for the person; never contains data from the database. */
    public static String messageFor(int code) {
        switch (code) {
            case PERMISSION_DENIED:
                return "Firebase refused this change (permission denied). Check that you are signed in as the owner account.";
            case DISCONNECTED:
            case NETWORK_ERROR:
            case UNAVAILABLE:
                return "Could not reach Firebase. Check your internet connection.";
            case EXPIRED_TOKEN:
            case INVALID_TOKEN:
                return "The sign-in has expired. Sign in again on the Sync tab.";
            case MAX_RETRIES:
                return "Firebase was busy with other changes; try again.";
            case WRITE_CANCELED:
            case OVERRIDDEN_BY_SET:
                return "The change was cancelled before it reached Firebase.";
            default:
                return "Firebase could not complete the change (error " + code + ").";
        }
    }

    /** The exception to throw for a Firebase error code. */
    public static CloudException exceptionFor(int code) {
        return new CloudException(kindFor(code), messageFor(code));
    }
}
