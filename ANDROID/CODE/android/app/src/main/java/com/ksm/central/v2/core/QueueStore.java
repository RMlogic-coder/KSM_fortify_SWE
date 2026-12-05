package com.ksm.central.v2.core;

import java.util.List;
import java.util.Map;

/**
 * Where {@link TaskOps} keeps its waiting operations between runs. The tests use a memory copy; the phone uses
 * {@link FileQueueStore}, which survives a restart (phase A6). Operations are JSON-like maps.
 */
public interface QueueStore {
    /** The saved operations, oldest first, or an empty list. Never throws. */
    List<Map<String, Object>> load();

    /** Saves the waiting operations and the count of refused ones. Never throws. */
    void save(List<Map<String, Object>> ops, int rejected);

    /** The count of refused operations saved with the queue (read after {@link #load()}); 0 when unknown. */
    default int loadRejected() {
        return 0;
    }
}
