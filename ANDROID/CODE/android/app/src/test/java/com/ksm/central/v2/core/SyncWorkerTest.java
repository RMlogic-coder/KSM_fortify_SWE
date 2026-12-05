package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.ZoneId;
import java.util.Map;
import java.util.function.Supplier;

/** The 30-second housekeeping: send what waits, then escalate. */
public class SyncWorkerTest {
    private static final long NOW = 1793700000000L;

    private static final class Rig {
        final MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        final TaskOps ops = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 1000), null);
        final TaskStoreCore store = new TaskStoreCore(ZoneId.of("Asia/Kolkata"));
        final Warp warp = new Warp();
        volatile String reason = "";
        final SyncWorker worker;

        Rig() {
            ops.setUnreachableReason(new Supplier<String>() {
                @Override
                public String get() {
                    return reason;
                }
            });
            worker = new SyncWorker(ops, new EscalationRunner(store, ops, warp, new java.util.function.LongSupplier() {
                @Override
                public long getAsLong() {
                    return NOW;
                }
            }));
        }
    }

    @Test
    public void aTickSendsWhatWaitsOnceTheConnectionIsBack() {
        Rig r = new Rig();
        r.reason = "offline";
        r.ops.addTask("Waiting", 1, 1);
        r.worker.tick();
        assertEquals(1, r.ops.pendingCount());
        r.reason = "";
        r.worker.tick();
        assertEquals(0, r.ops.pendingCount());
        assertEquals(1, ((Map<?, ?>) r.cloud.get("ksm/tasks")).size());
    }

    @Test
    public void whileTheFlagSaysOfflineTheCloudIsLeftAloneExceptEveryFourthTick() {
        Rig r = new Rig();
        r.reason = "offline";
        r.ops.addTask("Stuck?", 1, 1);
        for (int i = 1; i <= 3; i++) {
            r.worker.tick();
            assertTrue("tick " + i, r.cloud.calls.isEmpty());
        }
        r.worker.tick();                                              // the 4th: tried anyway, in case the flag is wrong
        assertEquals(0, r.ops.pendingCount());
        assertEquals(1, ((Map<?, ?>) r.cloud.get("ksm/tasks")).size());
    }

    @Test
    public void aTickWithNothingWaitingDoesNotTouchTheCloud() {
        Rig r = new Rig();
        r.worker.tick();
        assertTrue(r.cloud.calls.isEmpty());
    }

    @Test
    public void aTickAlsoEscalates() {
        Rig r = new Rig();
        TaskOps seed = new TaskOps(r.cloud, null, null, TestClock.ms(TestClock.START + 50), null);
        OpResult t = seed.addTask("Soon", 1, 1, TimeUtil.formatMs(NOW + 3600000L), null, "Created.", null);
        r.store.onSchema(2L);
        @SuppressWarnings("unchecked")
        Map<String, Object> ksm = (Map<String, Object>) r.cloud.tree.get("ksm");
        r.store.onTree(ksm.get("tasks"));
        r.worker.tick();
        assertEquals(3L, ((Map<?, ?>) r.cloud.get("ksm/tasks/" + t.taskId)).get("urg"));
    }
}
