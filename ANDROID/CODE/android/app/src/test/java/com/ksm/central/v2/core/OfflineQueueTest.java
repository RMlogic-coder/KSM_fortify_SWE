package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Phase A6, the offline queue against the fake cloud: scenarios S1, S3 and S5, a restart in the middle (the queue file),
 * a refusal by the rules during replay, the "do not wait for a time-out" hint and the log lines. Each scenario of the desktop's
 * {@code test_cloud_tasks.py} that concerns waiting changes has its twin here.
 */
public class OfflineQueueTest {
    private static final String TASKS = "ksm/tasks";

    /** The reason text the app gives while the phone is offline (a switch the test flips). */
    private static final class Link implements Supplier<String> {
        volatile String reason = "";

        @Override
        public String get() {
            return reason;
        }
    }

    private static File queueFile() throws Exception {
        File d = Files.createTempDirectory("ksm-offline-test").toFile();
        d.deleteOnExit();
        return new File(d, "task_ops_queue.json");
    }

    /** One "run of the app": operation layer + file queue; a second one on the same file is the app after a restart. */
    private static TaskOps phone(CloudStore cloud, File file, Link link, long clockStart) {
        TaskOps o = new TaskOps(cloud, new FileQueueStore(file), null, TestClock.ms(clockStart), null);
        if (link != null) {
            o.setUnreachableReason(link);
        }
        return o;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tasks(MemoryTreeCloud c) {
        Object t = c.get(TASKS);
        return t == null ? new java.util.LinkedHashMap<String, Object>() : (Map<String, Object>) t;
    }

    private static int count(MemoryTreeCloud c, String title) {
        int n = 0;
        for (Object v : tasks(c).values()) {
            if (title.equals(((Map<?, ?>) v).get("title"))) {
                n++;
            }
        }
        return n;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> hist(MemoryTreeCloud c, String id) {
        return (Map<String, Object>) ((Map<String, Object>) c.get(TASKS + "/" + id)).get("history");
    }

    // ---- S1: PC off, the phone adds a task ----------------------------------------------------------------------------------

    @Test
    public void s1_aTaskAddedWhileOfflineWaitsInTheFileAndArrivesWhenTheConnectionIsBack() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        File f = queueFile();
        Link link = new Link();
        link.reason = "The phone is offline or Firebase cannot be reached.";
        TaskOps o = phone(cloud, f, link, TestClock.START + 1000);

        OpResult r = o.addTask("Buy milk", 2, 3, "2026-11-05 23:59:59", null, "[MANUAL] Created.", null);
        assertTrue(r.toString(), r.ok && r.state.equals("queued"));
        assertEquals(0, count(cloud, "Buy milk"));
        assertEquals(1, o.pendingCount());
        assertEquals("offline", o.status().state);
        assertEquals(1, new FileQueueStore(f).load().size());      // it is on disk already

        link.reason = "";                                           // the connection is back
        TaskOps.FlushResult fr = o.flush();
        assertEquals(1, fr.sent);
        assertEquals(0, fr.left);
        assertEquals(1, count(cloud, "Buy milk"));
        assertEquals("synced", o.status().state);
        assertTrue(new FileQueueStore(f).load().isEmpty());
        assertTrue(o.status().lastSyncMs > 0);
    }

    // ---- S3: exactly one copy ----------------------------------------------------------------------------------------------------

    @Test
    public void s3_closingTheAppWhileOfflineAndReopeningSendsTheChangeExactlyOnce() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        File f = queueFile();
        Link down = new Link();
        down.reason = "offline";
        TaskOps first = phone(cloud, f, down, TestClock.START + 1000);
        OpResult r = first.addTask("Airplane task", 1, 1, "2026-11-06 10:00:00", null, "[MANUAL] Created.", null);
        assertEquals("queued", r.state);

        // the app is closed and opened again, online this time
        TaskOps second = phone(cloud, f, new Link(), TestClock.START + 500000);
        assertEquals("the waiting change is back", 1, second.pendingCount());
        assertEquals(1, second.flush().sent);
        assertEquals(1, count(cloud, "Airplane task"));
        assertEquals(1, hist(cloud, r.taskId).size());

        // sending it again changes nothing
        second.flush();
        assertEquals(1, count(cloud, "Airplane task"));
        assertEquals(0, second.pendingCount());
    }

    @Test
    public void s3_ifTheSdkAlreadySentTheOriginalAfterOurTimeoutTheReplayAddsNoSecondCopy() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        File f = queueFile();
        Link down = new Link();
        down.reason = "offline";
        TaskOps o = phone(cloud, f, down, TestClock.START + 1000);
        OpResult r = o.addTask("Sent twice?", 2, 2, "2026-11-06 10:00:00", null, "[MANUAL] Created.", null);
        assertEquals("queued", r.state);

        // what the real SDK may do: it delivers the original write by itself (same push key, same history key)
        TaskOps sdk = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 1000), null);
        Map<String, Object> op = o.queuedOps().get(0);
        @SuppressWarnings("unchecked")
        Map<String, Object> task = (Map<String, Object>) op.get("task");
        sdk.addTask((String) task.get("title"), 2, 2, task.get("expected_at"), task.get("created_at"), "[MANUAL] Created.", (String) op.get("id"));
        assertEquals(1, count(cloud, "Sent twice?"));

        down.reason = "";
        TaskOps.FlushResult fr = o.flush();
        assertEquals(0, fr.left);
        assertEquals("still one copy", 1, count(cloud, "Sent twice?"));
        assertEquals("and one history line", 1, hist(cloud, r.taskId).size());
    }

    @Test
    public void s3_changesWaitingBehindEachOtherKeepTheirOrderAcrossARestart() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        File f = queueFile();
        Link down = new Link();
        down.reason = "offline";
        TaskOps a = phone(cloud, f, down, TestClock.START + 1000);
        OpResult added = a.addTask("Ordered", 1, 1, "2026-11-09 10:00:00", null, "[MANUAL] Created.", null);
        a.moveTask(added.taskId, 2, 2, "[MANUAL] Migrated: 1,1 -> 2,2");
        a.moveTask(added.taskId, 2, 3, "[MANUAL] Migrated: 2,2 -> 2,3");
        a.deleteTask(added.taskId);
        assertEquals(4, a.pendingCount());

        TaskOps b = phone(cloud, f, new Link(), TestClock.START + 900000);
        assertEquals(4, b.pendingCount());
        assertEquals(4, b.flush().sent);
        @SuppressWarnings("unchecked")
        Map<String, Object> t = (Map<String, Object>) cloud.get(TASKS + "/" + added.taskId);
        assertEquals(2L, t.get("imp"));
        assertEquals(3L, t.get("urg"));
        assertEquals(Boolean.TRUE, t.get("deleted"));
        assertEquals("created + two moves", 3, hist(cloud, added.taskId).size());
    }

    // ---- S5: a delete made while the PC was off stays deleted -------------------------------------------------------------------

    @Test
    public void s5_aDeleteMadeOfflineIsSentAsAMarkerAndStaysDeleted() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        TaskOps desktop = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 10), null);
        OpResult added = desktop.addTask("Doomed", 2, 2, "2026-11-09 10:00:00", null, "Created.", null);
        File f = queueFile();
        Link down = new Link();
        down.reason = "offline";
        TaskOps phone = phone(cloud, f, down, TestClock.START + 5000);
        assertEquals("queued", phone.deleteTask(added.taskId).state);

        TaskOps restarted = phone(cloud, f, new Link(), TestClock.START + 90000);
        restarted.flush();
        @SuppressWarnings("unchecked")
        Map<String, Object> t = (Map<String, Object>) cloud.get(TASKS + "/" + added.taskId);
        assertNotNull("the node stays", t);
        assertEquals(Boolean.TRUE, t.get("deleted"));

        // the desktop, which was off, moves the task afterwards: a deleted task is never brought back
        OpResult late = desktop.moveTask(added.taskId, 3, 3, "stale");
        assertEquals("deleted", late.state);
        @SuppressWarnings("unchecked")
        Map<String, Object> after = (Map<String, Object>) cloud.get(TASKS + "/" + added.taskId);
        assertEquals(Boolean.TRUE, after.get("deleted"));
        assertEquals(2L, after.get("imp"));
    }

    // ---- no waiting for a time-out ----------------------------------------------------------------------------------------------------

    @Test
    public void whileFirebaseCannotBeUsedNothingIsTriedAndNothingWaits() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        Link link = new Link();
        link.reason = "Not signed in.";
        TaskOps o = phone(cloud, queueFile(), link, TestClock.START + 1000);
        o.addTask("A", 1, 1, null, null, "Created.", null);
        o.addTask("B", 1, 1, null, null, "Created.", null);
        assertEquals(2, o.pendingCount());
        assertTrue("the cloud was never called: " + cloud.calls, cloud.calls.isEmpty());
        TaskOps.FlushResult fr = o.flush();
        assertEquals(0, fr.sent);
        assertEquals(2, fr.left);
        assertTrue(cloud.calls.isEmpty());
        assertEquals("Not signed in.", o.status().lastError);
        assertFalse(o.isReachable());

        link.reason = "";
        assertTrue(o.isReachable());
        assertEquals(2, o.flush().sent);
        assertEquals(2, tasks(cloud).size());
    }

    @Test
    public void forceTriesAnywayForTheCaseWhereTheHintIsWrong() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        Link link = new Link();
        link.reason = "offline";
        TaskOps o = phone(cloud, queueFile(), link, TestClock.START + 1000);
        o.addTask("A", 1, 1, null, null, "Created.", null);
        assertEquals(0, o.flush().sent);
        assertEquals(1, o.flush(true).sent);                 // the hint said offline, but the network was fine
        assertEquals(1, tasks(cloud).size());
    }

    @Test
    public void aBrokenHintNeverBlocksSending() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        TaskOps o = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 1), null);
        o.setUnreachableReason(new Supplier<String>() {
            @Override
            public String get() {
                throw new IllegalStateException("boom");
            }
        });
        assertEquals("sent", o.addTask("A", 1, 1, null, null, "Created.", null).state);
    }

    @Test
    public void aNetworkErrorDuringReplayStopsAtTheFirstChangeAndKeepsTheOrder() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        File f = queueFile();
        Link link = new Link();
        link.reason = "offline";
        TaskOps o = phone(cloud, f, link, TestClock.START + 1000);
        o.addTask("First", 1, 1, null, null, "Created.", null);
        o.addTask("Second", 1, 1, null, null, "Created.", null);
        link.reason = "";
        cloud.online = false;                                // the hint says yes, the network says no
        TaskOps.FlushResult fr = o.flush();
        assertEquals(0, fr.sent);
        assertEquals(2, fr.left);
        assertEquals("offline", o.status().state);
        assertEquals("once when it was queued, once more for the failed replay", 2L, new FileQueueStore(f).load().get(0).get("tries"));
        cloud.online = true;
        assertEquals(2, o.flush().sent);
        assertEquals(1, count(cloud, "First"));
        assertEquals(1, count(cloud, "Second"));
    }

    // ---- a refusal by the rules is final and is shown ----------------------------------------------------------------------------------

    /** A cloud whose rules refuse every multi-path update (like a validation failure on the server). */
    private static final class RefusingCloud extends MemoryTreeCloud {
        volatile boolean refuseUpdates = false;

        RefusingCloud(java.util.function.LongSupplier clock) {
            super(clock);
        }

        @Override
        public synchronized void update(String path, Map<String, Object> mapping) {
            if (refuseUpdates) {
                throw new CloudException(CloudException.Kind.REJECTED, "Firebase refused this change (permission denied).");
            }
            super.update(path, mapping);
        }
    }

    @Test
    public void aWaitingChangeThatTheRulesRefuseIsDroppedCountedShownOnceAndTheNextOneStillGoesOut() throws Exception {
        RefusingCloud cloud = new RefusingCloud(TestClock.ms(TestClock.START));
        TaskOps seed = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 10), null);
        OpResult t1 = seed.addTask("Keep me", 1, 1, null, null, "Created.", null);
        File f = queueFile();
        Link link = new Link();
        link.reason = "offline";
        TaskOps o = phone(cloud, f, link, TestClock.START + 5000);
        o.deleteTask(t1.taskId);                              // an update: the cloud will refuse it
        o.addTask("Goes out", 2, 2, null, null, "Created.", null);   // a transaction: fine
        assertEquals(2, o.pendingCount());

        link.reason = "";
        cloud.refuseUpdates = true;
        TaskOps.FlushResult fr = o.flush();
        assertEquals(2, fr.sent);                              // both left the queue: one refused, one sent
        assertEquals(0, fr.left);
        assertEquals(1, o.status().rejected);
        assertEquals(1, count(cloud, "Goes out"));
        assertNull("the refused delete did not happen", ((Map<?, ?>) cloud.get(TASKS + "/" + t1.taskId)).get("deleted"));

        List<String> notes = o.drainRejectionNotes();
        assertEquals(1, notes.size());
        assertTrue(notes.get(0), notes.get(0).contains("delete task " + t1.taskId) && notes.get(0).contains("dropped"));
        assertTrue("shown only once", o.drainRejectionNotes().isEmpty());

        // the count is kept in the file for the next run
        FileQueueStore reread = new FileQueueStore(f);
        reread.load();
        assertEquals(1, reread.loadRejected());
        assertEquals(1, phone(cloud, f, null, TestClock.START + 99999).status().rejected);
    }

    @Test
    public void aChangeRefusedRightAwayIsAnswerNotANote() throws Exception {
        RefusingCloud cloud = new RefusingCloud(TestClock.ms(TestClock.START));
        TaskOps seed = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 10), null);
        OpResult t1 = seed.addTask("Keep me", 1, 1, null, null, "Created.", null);
        TaskOps o = phone(cloud, queueFile(), new Link(), TestClock.START + 5000);
        cloud.refuseUpdates = true;
        OpResult r = o.deleteTask(t1.taskId);
        assertFalse(r.ok);
        assertEquals("rejected", r.state);
        assertEquals(0, o.pendingCount());
        assertTrue(o.drainRejectionNotes().isEmpty());
        assertEquals(1, o.status().rejected);
    }

    @Test
    public void aLongTitleIsNamedBrieflyInTheNote() throws Exception {
        Map<String, Object> op = new java.util.LinkedHashMap<>();
        op.put("op", "add");
        op.put("id", "p1");
        Map<String, Object> task = new java.util.LinkedHashMap<>();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            b.append('x');
        }
        task.put("title", b.toString());
        op.put("task", task);
        String d = TaskOps.describe(op);
        assertTrue(d, d.startsWith("add \"") && d.length() < 60);
    }

    // ---- the log lines -------------------------------------------------------------------------------------------------------------------

    @Test
    public void theLogHearsAboutQueuingReplayingAndRefusing() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        Link link = new Link();
        link.reason = "offline";
        TaskOps o = phone(cloud, queueFile(), link, TestClock.START + 1000);
        final List<String> log = new ArrayList<>();
        o.setListener(new TaskOps.Listener() {
            @Override
            public void onEvent(String text) {
                log.add(text);
            }
        });
        o.addTask("Logged", 1, 1, null, null, "Created.", null);
        link.reason = "";
        o.flush();
        assertEquals(log.toString(), 2, log.size());
        assertTrue(log.get(0), log.get(0).contains("waiting for the connection") && log.get(0).contains("Logged"));
        assertTrue(log.get(1), log.get(1).startsWith("Sent 1 waiting change "));
    }

    @Test
    public void aBrokenLogListenerNeverBreaksSending() throws Exception {
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        Link link = new Link();
        link.reason = "offline";
        TaskOps o = phone(cloud, queueFile(), link, TestClock.START + 1000);
        o.setListener(new TaskOps.Listener() {
            @Override
            public void onEvent(String text) {
                throw new IllegalStateException("boom");
            }
        });
        assertEquals("queued", o.addTask("A", 1, 1, null, null, "Created.", null).state);
        link.reason = "";
        assertEquals(1, o.flush().sent);
    }

    @Test
    public void aDamagedQueueFileStartsEmptyAndTheAppStillWorks() throws Exception {
        File f = queueFile();
        Files.write(f.toPath(), "garbage {{{".getBytes("UTF-8"));
        MemoryTreeCloud cloud = new MemoryTreeCloud(TestClock.ms(TestClock.START));
        TaskOps o = phone(cloud, f, new Link(), TestClock.START + 1000);
        assertEquals(0, o.pendingCount());
        assertEquals("sent", o.addTask("Fine", 1, 1, null, null, "Created.", null).state);
    }
}
