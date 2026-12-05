package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/** The Java versions of the scenarios in {@code tests/test_cloud_tasks.py}: S2, S3, S4, S5 and "the cloud never raises into the screen". */
public class TaskOpsTest {
    private static final String TASKS = "ksm/tasks";

    private static MemoryTreeCloud cloud() {
        return new MemoryTreeCloud(TestClock.ms(TestClock.START));
    }

    private static TaskOps ops(CloudStore cloud, long clockStart) {
        return new TaskOps(cloud, null, null, TestClock.ms(clockStart), null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> node(MemoryTreeCloud c, String id) {
        return (Map<String, Object>) c.get(TASKS + "/" + id);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> hist(MemoryTreeCloud c, String id) {
        return (Map<String, Object>) node(c, id).get("history");
    }

    private static int visible(MemoryTreeCloud c) {
        Object tasks = c.get(TASKS);
        int n = 0;
        if (tasks instanceof Map) {
            for (Object v : ((Map<?, ?>) tasks).values()) {
                if (!Boolean.TRUE.equals(((Map<?, ?>) v).get("deleted"))) {
                    n++;
                }
            }
        }
        return n;
    }

    // ---- add ----------------------------------------------------------------------------------------------------------------

    @Test
    public void addWritesTheV2ShapeWithUtcTimesAndOneHistoryEntry() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        OpResult r = o.addTask("Submit lab report", 2, 3, "2026-11-03 23:59:59", null, "Created.", null);
        assertTrue(r.toString(), r.ok && r.state.equals("sent"));
        Map<String, Object> t = node(c, r.taskId);
        assertEquals("Submit lab report", t.get("title"));
        assertEquals(2L, t.get("imp"));
        assertEquals(3L, t.get("urg"));
        assertEquals("2026-11-03T18:29:59Z", t.get("expected_at"));
        assertTrue(((String) t.get("created_at")).endsWith("Z"));
        assertTrue(t.get("updated_at") instanceof Long);
        assertFalse("no id field inside the task", t.containsKey("id"));
        assertFalse(t.containsKey("deleted"));
        assertEquals(1, hist(c, r.taskId).size());
        Map<?, ?> entry = (Map<?, ?>) hist(c, r.taskId).values().iterator().next();
        assertEquals("Created.", entry.get("line"));
        assertTrue(hist(c, r.taskId).keySet().iterator().next().matches("h[0-9]{13}-[a-z0-9]{4}"));
    }

    @Test
    public void addWithoutDeadlineHasNoExpectedAtAndAnOldIdCanBeKept() {
        MemoryTreeCloud c = cloud();
        OpResult r = ops(c, TestClock.START + 1000).addTask("Old one", 1, 1, null, null, "Migrated.", "101");
        assertEquals("101", r.taskId);
        assertFalse(node(c, "101").containsKey("expected_at"));
        assertEquals("Migrated.", ((Map<?, ?>) hist(c, "101").values().iterator().next()).get("line"));
    }

    @Test
    public void twoAddsGetDifferentIdsNeverMaxPlusOne() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String a = o.addTask("A", 1, 1).taskId;
        String b = o.addTask("A", 1, 1).taskId;
        assertFalse(a.equals(b));
        assertEquals(2, visible(c));
    }

    @Test
    public void addRefusesBadInputWithoutThrowingOrWriting() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String[] states = {
                o.addTask("", 1, 1).state, o.addTask("   ", 1, 1).state, o.addTask(null, 1, 1).state,
                o.addTask("x", 0, 1).state, o.addTask("x", 1, 4).state, o.addTask("x", 1, 1, "tomorrow", null, "Created.", null).state,
                o.addTask("x", 1, 1, null, "garbage", "Created.", null).state, o.addTask("x", 1, 1, null, null, "Created.", "a/b").state,
                o.addTask(new String(new char[501]).replace('\0', 'x'), 1, 1).state};
        for (String s : states) {
            assertEquals("invalid", s);
        }
        assertNull(c.get(TASKS));
        assertEquals(0, c.writeCount());
        assertEquals(0, o.pendingCount());
    }

    @Test
    public void aTitleOf500IsAllowedAndALongHistoryLineIsCutNotRefused() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        assertEquals("sent", o.addTask(new String(new char[500]).replace('\0', 'x'), 1, 1).state);
        String longLine = new String(new char[1500]).replace('\0', 'y');
        OpResult r = o.addTask("Cut", 1, 1, null, null, longLine, null);
        String stored = (String) ((Map<?, ?>) hist(c, r.taskId).values().iterator().next()).get("line");
        assertEquals(1000, stored.length());
        assertTrue(stored.endsWith("\u2026"));
    }

    @Test
    public void cuttingALineNeverSplitsAnEmoji() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 998; i++) {
            sb.append('a');
        }
        sb.append("\uD83D\uDE00\uD83D\uDE00");               // two emoji: the cut falls between the halves of the first one
        OpResult r = o.addTask("Emoji", 1, 1, null, null, sb.toString(), null);
        String stored = (String) ((Map<?, ?>) hist(c, r.taskId).values().iterator().next()).get("line");
        assertTrue(stored.length() <= 1000);
        assertFalse("no lone high surrogate", Character.isHighSurrogate(stored.charAt(stored.length() - 2)));
        assertTrue(stored.endsWith("\u2026"));
    }

    @Test
    public void titlesAndLinesAreTrimmed() {
        MemoryTreeCloud c = cloud();
        OpResult r = ops(c, TestClock.START + 1000).addTask("  Padded  \n", 1, 1);
        assertEquals("Padded", node(c, r.taskId).get("title"));
    }

    // ---- S3: offline ---------------------------------------------------------------------------------------------------------

    @Test
    public void s3OfflineAddIsQueuedThenArrivesExactlyOnceAfterReconnecting() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        c.online = false;
        OpResult r = o.addTask("Written on a train", 2, 2);
        assertTrue(r.ok && r.state.equals("queued"));
        assertEquals(1, o.pendingCount());
        assertEquals("offline", o.status().state);
        assertFalse(o.status().lastError.isEmpty());
        assertEquals(0, o.flush().sent);
        assertEquals(1, o.pendingCount());
        c.online = true;
        TaskOps.FlushResult out = o.flush();
        assertEquals(1, out.sent);
        assertEquals(0, out.left);
        assertEquals("", out.error);
        assertEquals("synced", o.status().state);
        assertEquals(1, visible(c));
        assertEquals(0, o.flush().sent);
        assertEquals(1, visible(c));
    }

    @Test
    public void s3ADuplicateDeliveryOfTheSameAddLeavesOneTaskWithOneHistoryEntry() {
        final MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Once", 1, 2).taskId;
        Map<String, Object> first = node(c, tid);
        // the very same add arrives a second time (a lost answer, then a replay): a TaskOps with the same op in its queue
        QueueStoreMemory store = new QueueStoreMemory();
        Map<String, Object> op = new LinkedHashMap<>();
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("title", "Once");
        task.put("imp", 1L);
        task.put("urg", 2L);
        task.put("created_at", first.get("created_at"));
        op.put("op", "add");
        op.put("id", tid);
        op.put("task", task);
        op.put("at_ms", 5L);
        op.put("key", "h0000000000005-aaaa");
        op.put("line", "Created.");
        op.put("op_id", "5-0001-000001");
        store.ops.add(op);
        TaskOps replay = new TaskOps(c, store, null, TestClock.ms(TestClock.START + 5000), null);
        assertEquals(1, replay.pendingCount());
        assertEquals(1, replay.flush().sent);
        assertEquals(first, node(c, tid));
        assertEquals(1, hist(c, tid).size());
    }

    @Test
    public void s3AMoveQueuedBehindAnAddGoesOutInOrder() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        c.online = false;
        String tid = o.addTask("Ordered", 1, 1).taskId;
        assertEquals("queued", o.moveTask(tid, 2, 3, "").state);
        List<Map<String, Object>> q = o.queuedOps();
        assertEquals("add", q.get(0).get("op"));
        assertEquals("move", q.get(1).get("op"));
        c.online = true;
        o.flush();
        Map<String, Object> t = node(c, tid);
        assertEquals(2L, t.get("imp"));
        assertEquals(3L, t.get("urg"));
        assertEquals(2, hist(c, tid).size());
    }

    @Test
    public void anOperationAfterAReconnectFlushesTheWaitingOnesFirst() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        c.online = false;
        o.addTask("First", 1, 1);
        c.online = true;
        OpResult r = o.addTask("Second", 1, 1);
        assertTrue(r.ok);
        assertEquals("sent", r.state);
        assertEquals(0, o.pendingCount());
        assertEquals(2, visible(c));
    }

    static final class QueueStoreMemory implements QueueStore {
        final List<Map<String, Object>> ops = new ArrayList<>();
        int rejected;
        int saves;
        boolean failLoad;

        @Override
        public List<Map<String, Object>> load() {
            if (failLoad) {
                throw new IllegalStateException("damaged");
            }
            List<Map<String, Object>> copy = new ArrayList<>();
            for (Map<String, Object> m : ops) {
                copy.add(PyValue.copyMap(m));
            }
            return copy;
        }

        @Override
        public void save(List<Map<String, Object>> list, int rej) {
            ops.clear();
            ops.addAll(list);
            rejected = rej;
            saves++;
        }
    }

    @Test
    public void queuedOperationsSurviveARestartInOrder() {
        MemoryTreeCloud c = cloud();
        QueueStoreMemory store = new QueueStoreMemory();
        TaskOps o = new TaskOps(c, store, null, TestClock.ms(TestClock.START + 1000), null);
        c.online = false;
        String tid = o.addTask("Survives", 1, 1).taskId;
        o.moveTask(tid, 1, 2, "");
        assertEquals(2, store.ops.size());
        MemoryTreeCloud back = cloud();                                   // "the app was restarted"; the cloud is back
        TaskOps o2 = new TaskOps(back, store, null, TestClock.ms(TestClock.START + 5000), null);
        assertEquals(2, o2.queuedOps().size());
        assertEquals("add", o2.queuedOps().get(0).get("op"));
        TaskOps.FlushResult f = o2.flush();
        assertEquals(2, f.sent);
        assertEquals(0, f.left);
        assertEquals(2L, node(back, tid).get("urg"));
        assertTrue("the saved queue is empty again", store.ops.isEmpty());
    }

    @Test
    public void aDamagedQueueStartsEmptyAndTheAppKeepsWorking() {
        QueueStoreMemory store = new QueueStoreMemory();
        store.failLoad = true;
        TaskOps o = new TaskOps(cloud(), store, null, TestClock.ms(TestClock.START + 1000), null);
        assertEquals(0, o.pendingCount());
        assertEquals("sent", o.addTask("Still works", 1, 1).state);
    }

    @Test
    public void queueEntriesWithoutAnOpOrIdAreIgnoredOnLoad() {
        QueueStoreMemory store = new QueueStoreMemory();
        store.ops.add(new LinkedHashMap<String, Object>());
        Map<String, Object> noId = new LinkedHashMap<>();
        noId.put("op", "delete");
        store.ops.add(noId);
        assertEquals(0, new TaskOps(cloud(), store, null, null, null).pendingCount());
    }

    @Test
    public void theQueueHasALimitAndRefusesMoreInWords() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        o.setMaxQueueForTest(3);
        c.online = false;
        List<String> states = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            states.add(o.addTask("t" + i, 1, 1).state);
        }
        assertEquals("[queued, queued, queued, full, full]", states.toString());
        assertEquals(3, o.pendingCount());
        assertTrue(o.addTask("t9", 1, 1).message.contains("Too many changes"));
    }

    // ---- move: only up, S4 ----------------------------------------------------------------------------------------------------

    @Test
    public void moveRaisesBothValuesAndWritesOneHistoryEntry() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Up", 1, 1).taskId;
        OpResult r = o.moveTask(tid, 2, 3, "");
        assertEquals("sent", r.state);
        Map<String, Object> t = node(c, tid);
        assertEquals(2L, t.get("imp"));
        assertEquals(3L, t.get("urg"));
        assertEquals(2, hist(c, tid).size());
        boolean found = false;
        for (Object e : hist(c, tid).values()) {
            found |= "Moved to importance 2, urgency 3.".equals(((Map<?, ?>) e).get("line"));
        }
        assertTrue(found);
    }

    @Test
    public void moveNeverLowersAndALowerOrEqualMoveWritesNothing() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("High", 3, 3).taskId;
        int writes = c.writeCount();
        for (int[] p : new int[][]{{1, 1}, {3, 3}, {2, 3}, {3, 1}}) {
            OpResult r = o.moveTask(tid, p[0], p[1], "");
            assertTrue(r.ok);
            assertEquals("noop", r.state);
        }
        assertEquals(writes + 4, c.writeCount());                          // four transactions, none of which changed anything
        assertEquals(1, hist(c, tid).size());
        assertEquals(3L, node(c, tid).get("imp"));
    }

    @Test
    public void moveMixedTakesTheHigherOfEachAxis() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Mixed", 2, 1).taskId;
        assertEquals("sent", o.moveTask(tid, 1, 3, "").state);
        assertEquals(2L, node(c, tid).get("imp"));
        assertEquals(3L, node(c, tid).get("urg"));
    }

    @Test
    public void s4TwoClientsMoveTheSameTaskTheHigherValueWinsWhateverTheOrder() {
        for (int order = 0; order < 2; order++) {
            MemoryTreeCloud c = cloud();
            TaskOps a = ops(c, TestClock.START + 1000);
            TaskOps b = ops(c, TestClock.START + 2000);
            String tid = a.addTask("Shared", 1, 1).taskId;
            if (order == 0) {
                a.moveTask(tid, 2, 3, "");
                b.moveTask(tid, 3, 2, "");
            } else {
                b.moveTask(tid, 3, 2, "");
                a.moveTask(tid, 2, 3, "");
            }
            assertEquals("order " + order, 3L, node(c, tid).get("imp"));
            assertEquals("order " + order, 3L, node(c, tid).get("urg"));
        }
    }

    @Test
    public void s4ManyMovesFromTwoThreadsEndAtTheHighestValuesWithOneHistoryEntryEach() throws Exception {
        final MemoryTreeCloud c = cloud();
        final TaskOps a = ops(c, TestClock.START + 1000);
        final TaskOps b = ops(c, TestClock.START + 100000);
        final String tid = a.addTask("Race", 1, 1).taskId;
        final List<String> results = new CopyOnWriteArrayList<>();
        Thread ta = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 10; i++) {
                    for (int[] p : new int[][]{{1, 2}, {2, 2}, {2, 3}, {1, 1}}) {
                        results.add(a.moveTask(tid, p[0], p[1], "").state);
                    }
                }
            }
        });
        Thread tb = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 10; i++) {
                    for (int[] p : new int[][]{{2, 1}, {3, 1}, {3, 2}, {1, 1}}) {
                        results.add(b.moveTask(tid, p[0], p[1], "").state);
                    }
                }
            }
        });
        ta.start();
        tb.start();
        ta.join();
        tb.join();
        assertEquals(3L, node(c, tid).get("imp"));
        assertEquals(3L, node(c, tid).get("urg"));
        int sent = Collections.frequency(results, "sent");
        assertEquals("Created + one entry per move that really changed something", 1 + sent, hist(c, tid).size());
        for (String s : results) {
            assertTrue(s, s.equals("sent") || s.equals("noop"));
        }
    }

    @Test
    public void aTransactionFirebaseRetriesWithStaleDataStillGivesTheRightAnswer() {
        MemoryTreeCloud c = new MemoryTreeCloud(TestClock.ms(TestClock.START)) {
            @Override
            public synchronized TxResult transaction(String path, TxFunction fn) {
                try {
                    Map<String, Object> stale = new LinkedHashMap<>();         // the discarded first attempt with a guess
                    stale.put("title", "stale");
                    stale.put("imp", 1L);
                    stale.put("urg", 1L);
                    stale.put("updated_at", 1L);
                    fn.apply(stale);
                } catch (TransactionAbort ignored) {
                    // expected for some functions
                }
                return super.transaction(path, fn);
            }
        };
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Retry", 1, 1).taskId;
        assertEquals("sent", o.moveTask(tid, 2, 2, "").state);
        assertEquals(2L, node(c, tid).get("imp"));
        assertEquals(2L, node(c, tid).get("urg"));
    }

    // ---- S2: two clients, different changes ------------------------------------------------------------------------------------

    @Test
    public void s2TwoClientsChangeDifferentTasksAndBothChangesAreKept() {
        MemoryTreeCloud c = cloud();
        TaskOps a = ops(c, TestClock.START + 1000);
        TaskOps b = ops(c, TestClock.START + 2000);
        String t1 = a.addTask("One", 1, 1).taskId;
        String t2 = b.addTask("Two", 1, 1).taskId;
        a.moveTask(t1, 3, 3, "");
        b.setDone(t2, true);
        assertEquals(3L, node(c, t1).get("imp"));
        assertNull(node(c, t1).get("done"));
        assertEquals(Boolean.TRUE, node(c, t2).get("done"));
        assertEquals(1L, node(c, t2).get("imp"));
    }

    @Test
    public void s2TwoClientsChangeDifferentFieldsOfTheSameTaskAndBothAreKept() {
        MemoryTreeCloud c = cloud();
        TaskOps a = ops(c, TestClock.START + 1000);
        TaskOps b = ops(c, TestClock.START + 2000);
        String tid = a.addTask("Shared", 1, 1).taskId;
        assertEquals("sent", a.setFields(tid, "Renamed", TaskOps.UNCHANGED, "").state);
        assertEquals("sent", b.setFields(tid, null, "2026-12-01T10:00:00Z", "").state);
        assertEquals("Renamed", node(c, tid).get("title"));
        assertEquals("2026-12-01T10:00:00Z", node(c, tid).get("expected_at"));
    }

    @Test
    public void aFieldChangeWritesOnlyTheTouchedFieldsInOneUpdate() {
        final List<Map<String, Object>> updates = new ArrayList<>();
        MemoryTreeCloud c = new MemoryTreeCloud(TestClock.ms(TestClock.START)) {
            @Override
            public synchronized void update(String path, Map<String, Object> mapping) {
                updates.add(new LinkedHashMap<>(mapping));
                super.update(path, mapping);
            }
        };
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Touch", 1, 1).taskId;
        o.setFields(tid, "Only title", TaskOps.UNCHANGED, "");
        assertEquals(1, updates.size());
        Map<String, Object> u = updates.get(0);
        assertEquals("[title, updated_at]", new java.util.TreeSet<>(u.keySet()).toString());
        assertEquals(CloudStore.SERVER_TIME, u.get("updated_at"));
        o.setDone(tid, true);
        assertEquals(2, updates.size());
        assertEquals(4, updates.get(1).size());                       // updated_at, done, done_at, one history entry
        assertTrue(updates.get(1).containsKey("done_at"));
    }

    @Test
    public void setFieldsCanClearTheDeadlineAndRefusesAnEmptyChange() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Clear", 1, 1, "2026-12-01T10:00:00Z", null, "Created.", null).taskId;
        assertNotNull(node(c, tid).get("expected_at"));
        assertEquals("sent", o.setFields(tid, null, null, "").state);
        assertFalse(node(c, tid).containsKey("expected_at"));
        OpResult r = o.setFields(tid, null, TaskOps.UNCHANGED, "");
        assertFalse(r.ok);
        assertEquals("invalid", r.state);
        assertEquals("invalid", o.setFields(tid, "", TaskOps.UNCHANGED, "").state);
        assertEquals("invalid", o.setFields(tid, null, "not a date", "").state);
    }

    @Test
    public void setFieldsWithANoteAddsAHistoryLine() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Note", 1, 1).taskId;
        o.setFields(tid, "Note v2", TaskOps.UNCHANGED, "Renamed.");
        assertEquals(2, hist(c, tid).size());
        o.setFields(tid, "Note v3", TaskOps.UNCHANGED, "");
        assertEquals("no note, no new line", 2, hist(c, tid).size());
    }

    // ---- done, delete, history --------------------------------------------------------------------------------------------------

    @Test
    public void doneKeepsTheTaskAndItsCellAndCanBeReopened() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Finish", 2, 3).taskId;
        assertEquals("sent", o.setDone(tid, true).state);
        Map<String, Object> t = node(c, tid);
        assertEquals(Boolean.TRUE, t.get("done"));
        assertTrue(t.get("done_at") instanceof Long);
        assertEquals(2L, t.get("imp"));
        assertEquals(2, hist(c, tid).size());
        assertEquals("sent", o.setDone(tid, false).state);
        assertEquals(Boolean.FALSE, node(c, tid).get("done"));
        assertEquals(3, hist(c, tid).size());
        assertEquals(1, visible(c));
    }

    @Test
    public void deleteIsAMarkerTheNodeAndItsHistoryStay() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Gone", 1, 1).taskId;
        assertEquals("sent", o.deleteTask(tid).state);
        Map<String, Object> t = node(c, tid);
        assertEquals(Boolean.TRUE, t.get("deleted"));
        assertEquals("Gone", t.get("title"));
        assertEquals(1, hist(c, tid).size());
        assertEquals(0, visible(c));
    }

    @Test
    public void aMoveOnADeletedTaskChangesNothingAndSaysSo() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Gone", 1, 1).taskId;
        o.deleteTask(tid);
        OpResult r = o.moveTask(tid, 3, 3, "");
        assertEquals("deleted", r.state);
        assertTrue(r.ok);
        assertEquals(1L, node(c, tid).get("imp"));
    }

    @Test
    public void historyEntriesAreAddedAndARetryWithTheSameKeyWritesOnce() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Hist", 1, 1).taskId;
        assertEquals("sent", o.appendHistory(tid, "Called the lab.", null).state);
        assertEquals(2, hist(c, tid).size());
        o.appendHistory(tid, "Event", "h1793600999999-aaaa");
        o.appendHistory(tid, "Event again", "h1793600999999-aaaa");
        assertEquals(3, hist(c, tid).size());
        assertEquals("invalid", o.appendHistory(tid, "", null).state);
        assertEquals("invalid", o.appendHistory(tid, "x", "not-a-key").state);
        assertEquals("sent", o.appendHistory(tid, "auto key", "auto-1w").state);
    }

    @Test
    public void s5AStaleQueueNeverBringsBackOrChangesADeletedTask() {
        MemoryTreeCloud c = cloud();
        TaskOps phone = ops(c, TestClock.START + 1000);
        TaskOps pc = ops(c, TestClock.START + 2000);
        String tid = phone.addTask("Doomed", 1, 1).taskId;
        c.online = false;
        assertEquals("queued", pc.moveTask(tid, 3, 3, "").state);                       // the PC was offline and moved it
        assertEquals("queued", pc.addTask("Doomed", 1, 1, null, null, "Created.", tid).state);   // and replays an old add of the same id
        c.online = true;
        assertEquals("sent", phone.deleteTask(tid).state);                               // the phone deleted it meanwhile
        TaskOps.FlushResult out = pc.flush();
        Map<String, Object> t = node(c, tid);
        assertEquals(0, out.left);
        assertEquals(Boolean.TRUE, t.get("deleted"));
        assertEquals(1L, t.get("imp"));
        assertEquals(1L, t.get("urg"));
        assertEquals(0, visible(c));
    }

    @Test
    public void operationsOnATaskThatIsNotInFirebaseAreDroppedAndWriteNothing() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        OpResult[] rs = {o.moveTask("nope", 2, 2, ""), o.deleteTask("nope"), o.setDone("nope", true),
                o.appendHistory("nope", "x", null), o.setFields("nope", "x", TaskOps.UNCHANGED, "")};
        for (OpResult r : rs) {
            assertEquals("missing", r.state);
            assertFalse(r.ok);
        }
        assertNull(c.get(TASKS));
        assertEquals(0, o.pendingCount());
    }

    @Test
    public void aQueuedOperationForAMissingTaskIsDroppedAndTheOnesBehindItStillGo() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        c.online = false;
        o.deleteTask("ghost");
        o.addTask("Real", 1, 1);
        c.online = true;
        TaskOps.FlushResult f = o.flush();
        assertEquals(2, f.sent);
        assertEquals(0, f.left);
        assertEquals(1, visible(c));
    }

    // ---- the cloud misbehaving ---------------------------------------------------------------------------------------------------

    @Test
    public void withTheCloudDownNoOperationThrowsAndAllAreQueued() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Before", 1, 1).taskId;
        c.online = false;
        OpResult[] rs = {o.addTask("a", 1, 1), o.moveTask(tid, 2, 2, ""), o.deleteTask(tid), o.setDone(tid, true),
                o.appendHistory(tid, "x", null), o.setFields(tid, "y", TaskOps.UNCHANGED, "")};
        for (OpResult r : rs) {
            assertTrue(r.toString(), r.ok && r.state.equals("queued"));
        }
        assertEquals(6, o.pendingCount());
        assertEquals(6, o.flush().left);
    }

    @Test
    public void aSurprisingErrorFromTheCloudIsContainedAndTheOperationIsDroppedNotRetriedForever() {
        MemoryTreeCloud c = new MemoryTreeCloud(TestClock.ms(TestClock.START)) {
            @Override
            public synchronized TxResult transaction(String path, TxFunction fn) {
                throw new IllegalStateException("bug in the cloud adapter");
            }
        };
        TaskOps o = ops(c, TestClock.START + 1000);
        OpResult r = o.addTask("x", 1, 1);
        assertFalse(r.ok);
        assertEquals("error", r.state);
        assertEquals(0, o.pendingCount());
        assertEquals(1, o.status().rejected);
    }

    @Test
    public void aSurprisingErrorInTheQueueDoesNotBlockTheOperationsBehindIt() {
        MemoryTreeCloud c = new MemoryTreeCloud(TestClock.ms(TestClock.START)) {
            @Override
            public synchronized TxResult transaction(String path, TxFunction fn) {
                if (path.endsWith("/bad")) {
                    throw new IllegalArgumentException("odd");
                }
                return super.transaction(path, fn);
            }
        };
        TaskOps o = ops(c, TestClock.START + 1000);
        c.online = false;
        o.addTask("bad", 1, 1, null, null, "Created.", "bad");
        o.addTask("good", 1, 1, null, null, "Created.", "good");
        c.online = true;
        TaskOps.FlushResult f = o.flush();
        assertEquals(0, f.left);
        assertNotNull(node(c, "good"));
        assertNull(node(c, "bad"));
        assertEquals(1, o.status().rejected);
    }

    @Test
    public void aKeyPastedIntoATitleOrALineNeverLeavesThePhone() {
        Redactor secret = new Redactor() {
            @Override
            public String redact(String text) {
                return text.replace("SECRETKEY123", "***");
            }
        };
        MemoryTreeCloud c = cloud();
        TaskOps o = new TaskOps(c, null, secret, TestClock.ms(TestClock.START + 1000), null);
        String tid = o.addTask("use SECRETKEY123 now", 1, 1).taskId;
        o.appendHistory(tid, "key SECRETKEY123 pasted", null);
        o.setFields(tid, "again SECRETKEY123", TaskOps.UNCHANGED, "");
        assertFalse(c.tree.toString().contains("SECRETKEY123"));
        assertEquals("again ***", node(c, tid).get("title"));
        c.online = false;
        TaskOps o2 = new TaskOps(c, null, secret, TestClock.ms(TestClock.START + 9000), null);
        o2.appendHistory(tid, "queued SECRETKEY123", null);
        assertFalse(o2.queuedOps().toString().contains("SECRETKEY123"));
    }

    // ---- Java only: refused writes are final ---------------------------------------------------------------------------------------

    @Test
    public void aWriteTheRulesRefuseIsRejectedAtOnceAndNeverQueued() {
        RulesCloud c = new RulesCloud(TestClock.ms(TestClock.START));
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Checked", 2, 3).taskId;
        // Make the stored task impossible to write to: a stray field the rules do not know (as if another client wrote it).
        c.put("ksm/tasks/" + tid + "/stray", 1L);
        OpResult r = o.setDone(tid, true);
        assertFalse(r.ok);
        assertEquals("rejected", r.state);
        assertEquals("a refused write is never kept for a retry", 0, o.pendingCount());
        assertEquals(1, o.status().rejected);
        assertFalse(c.denied.isEmpty());
    }

    @Test
    public void aRefusedOperationInTheQueueIsDroppedAndTheOnesBehindItStillGo() {
        RulesCloud c = new RulesCloud(TestClock.ms(TestClock.START));
        TaskOps o = ops(c, TestClock.START + 1000);
        String bad = o.addTask("Bad one", 1, 1).taskId;
        c.put("ksm/tasks/" + bad + "/stray", 1L);                      // from now on every write to this task is refused
        c.online = false;
        o.setDone(bad, true);
        o.addTask("Good one", 1, 1);
        assertEquals(2, o.pendingCount());
        c.online = true;
        TaskOps.FlushResult f = o.flush();
        assertEquals(0, f.left);
        assertEquals(1, o.status().rejected);
        assertEquals(2, visible(c));
        assertEquals("synced", o.status().state);
    }

    @Test
    public void escalationSavesUrgencyOnlyWithTheFixedKeyAndTwoPhonesLeaveOneLine() {
        MemoryTreeCloud c = cloud();
        TaskOps a = ops(c, TestClock.START + 1000);
        TaskOps b = ops(c, TestClock.START + 2000);
        String tid = a.addTask("Soon", 2, 1).taskId;
        OpResult first = a.escalateTask(tid, 3, "auto-24h", "[AUTO] Urgency raised to 3: 24 hours or less left.");
        OpResult second = b.escalateTask(tid, 3, "auto-24h", "[AUTO] Urgency raised to 3: 24 hours or less left.");
        assertEquals("sent", first.state);
        assertEquals("noop", second.state);
        assertEquals(2L, node(c, tid).get("imp"));                    // importance is never touched
        assertEquals(3L, node(c, tid).get("urg"));
        assertEquals(2, hist(c, tid).size());
        assertTrue(hist(c, tid).containsKey("auto-24h"));
    }

    @Test
    public void escalationRefusesBadInputAndNeverChangesAFinishedOrDeletedTask() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Soon", 2, 1).taskId;
        assertEquals("invalid", o.escalateTask(tid, 3, "h1793600000000-aaaa", "").state);
        assertEquals("invalid", o.escalateTask(tid, 4, "auto-24h", "").state);
        assertEquals("invalid", o.escalateTask("a/b", 3, "auto-24h", "").state);
        o.deleteTask(tid);
        assertEquals("deleted", o.escalateTask(tid, 3, "auto-24h", "").state);
        assertEquals(1L, node(c, tid).get("urg"));
    }

    @Test
    public void theDefaultEscalationLineIsUsedWhenNoneIsGiven() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        String tid = o.addTask("Soon", 2, 1).taskId;
        o.escalateTask(tid, 3, "auto-1w", "");
        assertEquals("[AUTO] Urgency raised to 3.", ((Map<?, ?>) hist(c, tid).get("auto-1w")).get("line"));
    }

    @Test
    public void statusChipStatesAreSyncedPendingAndOffline() {
        MemoryTreeCloud c = cloud();
        TaskOps o = ops(c, TestClock.START + 1000);
        assertEquals("synced", o.status().state);
        c.online = false;
        o.addTask("x", 1, 1);
        assertEquals("offline", o.status().state);
        assertEquals(1, o.status().pending);
        c.online = true;
        o.flush();
        assertEquals("synced", o.status().state);
        assertTrue(o.status().lastSyncMs > 0);
    }

    @Test
    public void anUnreadableTitleOrIdNeverThrows() {
        TaskOps o = ops(cloud(), TestClock.START + 1000);
        assertEquals("invalid", o.moveTask(null, 1, 1, "").state);
        assertEquals("invalid", o.deleteTask("").state);
        assertEquals("invalid", o.setDone("x y", true).state);
        assertEquals("invalid", o.appendHistory(null, "x", null).state);
        assertEquals("invalid", o.setFields("a.b", "x", TaskOps.UNCHANGED, "").state);
    }
}
