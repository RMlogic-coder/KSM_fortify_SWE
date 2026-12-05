package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * WHEN automatic escalation is saved (phase A6): the scenarios of {@code tests/test_auto_escalation.py} that are about saving, plus
 * "two devices escalating at once leave one history line". Every write goes through the fake cloud that applies the database rules.
 */
public class EscalationRunnerTest {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final long NOW = 1793700000000L;                    // 2026-11-03T..Z, the REAL clock of these tests
    private static final long HOUR = 3600000L;

    private static String due(long hoursFromNow) {
        return TimeUtil.formatMs(NOW + hoursFromNow * HOUR);
    }

    /** One phone: its own picture of the cloud, its own operation layer and runner. */
    private static final class Phone {
        final MemoryTreeCloud cloud;
        final TaskStoreCore store = new TaskStoreCore(INDIA);
        final TaskOps ops;
        final Warp warp = new Warp();
        final AtomicLong clock = new AtomicLong(NOW);
        final EscalationRunner runner;
        volatile String offlineReason = "";

        Phone(MemoryTreeCloud cloud, long opsClockStart) {
            this.cloud = cloud;
            this.ops = new TaskOps(cloud, null, null, TestClock.ms(opsClockStart), null);
            this.ops.setUnreachableReason(new Supplier<String>() {
                @Override
                public String get() {
                    return offlineReason;
                }
            });
            this.runner = new EscalationRunner(store, ops, warp, new java.util.function.LongSupplier() {
                @Override
                public long getAsLong() {
                    return clock.get();
                }
            });
        }

        @SuppressWarnings("unchecked")
        void refresh() {
            store.onSchema(2L);
            Map<String, Object> ksm = (Map<String, Object>) cloud.tree.get("ksm");
            store.onTree(ksm == null ? null : ksm.get("tasks"));
        }
    }

    private static RulesCloud cloud() {
        return new RulesCloud(TestClock.ms(TestClock.START));
    }

    private static String add(MemoryTreeCloud cloud, String title, int imp, int urg, String dueUtc) {
        TaskOps seed = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 100), null);
        OpResult r = seed.addTask(title, imp, urg, dueUtc, null, "[MANUAL] Created.", null);
        assertTrue(r.toString(), r.ok);
        return r.taskId;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> task(MemoryTreeCloud c, String id) {
        return (Map<String, Object>) c.get("ksm/tasks/" + id);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> history(MemoryTreeCloud c, String id) {
        return (Map<String, Object>) task(c, id).get("history");
    }

    // ---- what it saves ----------------------------------------------------------------------------------------------------

    @Test
    public void twentyFourHoursOrLessRaisesUrgencyToThreeUnderTheFixedKey() {
        RulesCloud c = cloud();
        String id = add(c, "Due tomorrow", 2, 1, due(23));
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        EscalationRunner.Result r = p.runner.run();
        assertEquals(1, r.found);
        assertEquals(1, r.saved);
        assertEquals(3L, task(c, id).get("urg"));
        assertEquals("importance is never touched", 2L, task(c, id).get("imp"));
        @SuppressWarnings("unchecked")
        Map<String, Object> line = (Map<String, Object>) history(c, id).get("auto-24h");
        assertEquals("[AUTO] Urgency raised to 3: 24 hours or less left.", line.get("line"));
        assertTrue("every write was accepted by the database rules", c.denied.isEmpty());
    }

    @Test
    public void sevenDaysOrLessRaisesUrgencyToTwoUnderTheOtherKey() {
        RulesCloud c = cloud();
        String id = add(c, "Due in 5 days", 1, 1, due(5 * 24));
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        assertEquals(1, p.runner.run().saved);
        assertEquals(2L, task(c, id).get("urg"));
        assertTrue(history(c, id).containsKey("auto-1w"));
        assertFalse(history(c, id).containsKey("auto-24h"));
    }

    @Test
    public void nothingIsSavedForFarDeadlinesNoDeadlineAlreadyUrgentDoneOrDeletedTasks() {
        RulesCloud c = cloud();
        add(c, "Far", 1, 1, due(30 * 24));
        TaskOps seed = new TaskOps(c, null, null, TestClock.ms(TestClock.START + 100), null);
        seed.addTask("No deadline", 1, 1);
        add(c, "Already urgent", 1, 3, due(2));
        String done = add(c, "Done one", 1, 1, due(2));
        String gone = add(c, "Deleted one", 1, 1, due(2));
        seed.setDone(done, true);
        seed.deleteTask(gone);
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        EscalationRunner.Result r = p.runner.run();
        assertEquals(0, r.found);
        assertEquals(1L, task(c, done).get("urg"));
        assertEquals(1L, task(c, gone).get("urg"));
    }

    @Test
    public void aTaskIsTriedOncePerRunOfTheApp() {
        RulesCloud c = cloud();
        add(c, "Once", 1, 1, due(2));
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        assertEquals(1, p.runner.run().saved);
        int calls = c.calls.size();
        p.refresh();
        assertEquals(0, p.runner.run().found);
        assertEquals("the cloud was not even asked again", calls, c.calls.size());
        assertEquals(1, p.runner.handledCount());
    }

    @Test
    public void notReadyMeansNothing() {
        RulesCloud c = cloud();
        add(c, "Waiting", 1, 1, due(2));
        Phone p = new Phone(c, TestClock.START + 5000);          // never refreshed: the layout is not known
        assertEquals(0, p.runner.run().found);
        p.store.onSchema(1L);
        assertEquals(0, p.runner.run().found);
    }

    // ---- Warp ---------------------------------------------------------------------------------------------------------------------

    @Test
    public void whileWarpIsNotZeroNothingIsWrittenAndWhenItIsZeroAgainTheRealTimeDecides() {
        RulesCloud c = cloud();
        String id = add(c, "Warped", 1, 1, due(3 * 24));          // 3 days left in real time: urgency 2 only
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        p.warp.apply("2", "12");                                  // the screen would show it as under 24 hours
        int calls = c.calls.size();
        assertEquals(0, p.runner.run().found);
        assertEquals("not a single call to Firebase", calls, c.calls.size());
        assertEquals(1L, task(c, id).get("urg"));

        p.warp.apply("0", "0");
        assertEquals(1, p.runner.run().saved);
        assertEquals("the saved value comes from the REAL clock, not the warp", 2L, task(c, id).get("urg"));
        assertTrue(history(c, id).containsKey("auto-1w"));
        assertFalse(history(c, id).containsKey("auto-24h"));
    }

    // ---- two devices ----------------------------------------------------------------------------------------------------------------

    @Test
    public void twoDevicesEscalatingAtOnceLeaveOneChangeAndOneHistoryLine() {
        RulesCloud c = cloud();
        String id = add(c, "Both see it", 2, 1, due(10));
        Phone a = new Phone(c, TestClock.START + 5000);
        Phone b = new Phone(c, TestClock.START + 6000);
        a.refresh();
        b.refresh();                                               // both have the same old picture
        assertEquals(1, a.runner.run().found);
        assertEquals(1, b.runner.run().found);                     // B has not heard of A's write yet
        assertEquals(3L, task(c, id).get("urg"));
        assertEquals("Created. + ONE automatic line", 2, history(c, id).size());
        assertTrue(history(c, id).containsKey("auto-24h"));
        assertTrue(c.denied.isEmpty());
    }

    // ---- offline ----------------------------------------------------------------------------------------------------------------------

    @Test
    public void whileOfflineTheChangeIsQueuedCountsAsHandledAndIsSentLater() {
        RulesCloud c = cloud();
        String id = add(c, "Offline escalation", 1, 1, due(2));
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        p.offlineReason = "offline";
        EscalationRunner.Result r = p.runner.run();
        assertEquals(1, r.saved);
        assertEquals(1, p.ops.pendingCount());
        assertEquals(1L, task(c, id).get("urg"));

        // the waiting change is already part of what the screen works with: it is not made a second time
        assertEquals(0, p.runner.run().found);
        assertEquals(1, p.ops.pendingCount());
        assertEquals(3L, ((Number) p.store.cards(java.time.Instant.ofEpochMilli(NOW), p.ops.queuedOps()).get(0).urg).longValue());

        p.offlineReason = "";
        assertEquals(1, p.ops.flush().sent);
        assertEquals(3L, task(c, id).get("urg"));
        assertEquals(2, history(c, id).size());
    }

    // ---- failures ---------------------------------------------------------------------------------------------------------------------

    @Test
    public void aFullQueueIsTriedAgainAfterThirtySecondsNotOnEveryLook() {
        RulesCloud c = cloud();
        String id = add(c, "Retry", 1, 1, due(2));
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        p.offlineReason = "offline";
        p.ops.setMaxQueueForTest(0);
        assertEquals(0, p.runner.run().saved);                    // "full": nothing could be kept
        assertEquals(0, p.runner.run().found);                    // too soon: it does not even look
        p.clock.addAndGet(EscalationRunner.RETRY_MS + 1);
        p.offlineReason = "";
        p.ops.setMaxQueueForTest(10);
        assertEquals(1, p.runner.run().saved);
        assertEquals(3L, task(c, id).get("urg"));
    }

    /** A cloud that refuses every transaction (like a validation failure on the server) once {@code refuse} is set. */
    private static final class NoTransactions extends MemoryTreeCloud {
        NoTransactions(java.util.function.LongSupplier clock) {
            super(clock);
        }

        @Override
        public synchronized TxResult transaction(String path, TxFunction fn) {
            if (path.startsWith("ksm/tasks/") && refuse) {
                throw new CloudException(CloudException.Kind.REJECTED, "Firebase refused this change (permission denied).");
            }
            return super.transaction(path, fn);
        }

        volatile boolean refuse = false;
    }

    @Test
    public void aChangeTheRulesRefuseIsNotTriedAgainAndAgain() {
        NoTransactions c = new NoTransactions(TestClock.ms(TestClock.START));
        String id = add(c, "Refused", 1, 1, due(2));
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        c.refuse = true;
        EscalationRunner.Result r = p.runner.run();
        assertEquals(1, r.found);
        assertEquals(0, r.saved);
        assertEquals(1, p.ops.status().rejected);
        assertEquals(1L, task(c, id).get("urg"));
        assertEquals("handled: it is not tried on every look", 0, p.runner.run().found);
    }

    @Test
    public void aRunThatThrowsInsideNeverEscapes() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        EscalationRunner broken = new EscalationRunner(p.store, null, p.warp, null);      // no operation layer: a bug
        assertEquals(0, broken.run().saved);
    }

    @Test
    public void severalTasksAreAllSavedInOneRun() {
        RulesCloud c = cloud();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(add(c, "T" + i, 1, 1, due(1 + i)));
        }
        String week = add(c, "Week", 1, 1, due(100));
        Phone p = new Phone(c, TestClock.START + 5000);
        p.refresh();
        EscalationRunner.Result r = p.runner.run();
        assertEquals(6, r.saved);
        for (String id : ids) {
            assertEquals(3L, task(c, id).get("urg"));
        }
        assertEquals(2L, task(c, week).get("urg"));
        assertNull(task(c, week).get("deleted"));
    }
}
