package com.ksm.central.v2.core;

/** Thrown by the function given to {@link CloudStore#transaction}: "do not write, the data is not what I expected". */
public class TransactionAbort extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public TransactionAbort() {
        super("transaction aborted", null, false, false);
    }
}
