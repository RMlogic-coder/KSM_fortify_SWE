package com.ksm.central.v2.core;

import java.util.Map;

/**
 * What every {@link TaskOps} operation returns; no exception ever leaves the operation layer.
 * <ul>
 * <li>{@code ok}: the operation was sent, found already done, or safely queued; false means refused or lost.</li>
 * <li>{@code state}: sent | queued | noop | missing | deleted | invalid | full | rejected | error.
 * ({@code rejected} is new in Java: the database rules refused the write; it is final, never retried.)</li>
 * </ul>
 */
public final class OpResult {
    public final boolean ok;
    public final String state;
    public final String taskId;
    public final String message;
    public final Map<String, Object> value;

    public OpResult(boolean ok, String state, String taskId, String message, Map<String, Object> value) {
        this.ok = ok;
        this.state = state;
        this.taskId = taskId == null ? "" : taskId;
        this.message = message == null ? "" : message;
        this.value = value;
    }

    public static OpResult of(boolean ok, String state, String taskId, String message) {
        return new OpResult(ok, state, taskId, message, null);
    }

    public static OpResult invalid(String message) {
        return of(false, "invalid", "", message);
    }

    @Override
    public String toString() {
        return "OpResult{" + (ok ? "ok" : "fail") + ", " + state + ", " + taskId + ", " + message + "}";
    }
}
