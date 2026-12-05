package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * The buttons of the Matrix against a fake cloud that applies the database rules, using the scenarios of the Python tests
 * ({@code test_data_store.py}: migrate rules, S4 stale view, move of a just-deleted task, migration state).
 */
public class TaskServiceTest {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Instant NOW = Instant.parse("2026-11-03T10:00:00Z");

    /** One phone: a cloud with the rules, the screen's store, the operation layer and the service. */
    private static final class Phone {
        final RulesCloud cloud;
        final TaskStoreCore store = new TaskStoreCore(INDIA);
        final TaskOps ops;
        final TaskService service;

        Phone(RulesCloud cloud, long clockStart) {
            this.cloud = cloud;
            this.ops = new TaskOps(cloud, null, null, TestClock.ms(clockStart), null);
            this.service = new TaskService(store, ops, INDIA);
        }

        /** What the live listener does: the screen's picture follows the cloud. */
        @SuppressWarnings("unchecked")
        void refresh() {
            store.onSchema(2L);
            store.onTree(cloud.tree.get("ksm") == null ? null : ((Map<String, Object>) cloud.tree.get("ksm")).get("tasks"));
        }
    }

    private static RulesCloud cloud() {
        return new RulesCloud(TestClock.ms(TestClock.START));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> task(RulesCloud c, String id) {
        return (Map<String, Object>) c.get("ksm/tasks/" + id);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> history(RulesCloud c, String id) {
        return (Map<String, Object>) task(c, id).get("history");
    }

    private static String lastLine(RulesCloud c, String id) {
        String best = null;
        long bestAt = -1;
        for (Object o : history(c, id).values()) {
            Map<?, ?> h = (Map<?, ?>) o;
            long at = ((Number) h.get("at_ms")).longValue();
            if (at >= bestAt) {
                bestAt = at;
                best = (String) h.get("line");
            }
        }
        return best;
    }

    private static String addAt(Phone p, String title, int imp, int urg) {
        TaskService.Result r = p.service.addTask(title, imp, urg, "2030-01-01", "10:00:00");
        assertTrue(r.toString(), r.ok);
        p.refresh();
        return r.taskId;
    }

    // ---- ADD TASK -------------------------------------------------------------------------------------------------------------

    @Test
    public void theFormStoresTheDeadlineAsUtcWithTheManualHistoryLine() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        TaskService.Result r = p.service.addTask("  Submit lab report ", 2, 3, "2030-01-01", "10:00:00");
        assertTrue(r.toString(), r.ok);
        assertEquals("sent", r.state);
        Map<String, Object> t = task(c, r.taskId);
        assertEquals("Submit lab report", t.get("title"));
        assertEquals(2L, t.get("imp"));
        assertEquals(3L, t.get("urg"));
        assertEquals("2030-01-01T04:30:00Z", t.get("expected_at"));          // 10:00 India time
        assertEquals("[MANUAL] Created.", lastLine(c, r.taskId));
        assertTrue("the rules accepted every write: " + c.denied, c.denied.isEmpty());
        assertTrue(c.checked >= 1);
    }

    @Test
    public void anEmptyTimeMeansEndOfDayAndHhMmGetsSeconds() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String a = p.service.addTask("A", 1, 1, "2030-01-01", "").taskId;
        String b = p.service.addTask("B", 1, 1, "2030-01-01", null).taskId;
        String d = p.service.addTask("C", 1, 1, "2030-01-01", "10:30").taskId;
        assertEquals("2030-01-01T18:29:59Z", task(c, a).get("expected_at"));          // 23:59:59 India time
        assertEquals("2030-01-01T18:29:59Z", task(c, b).get("expected_at"));
        assertEquals("2030-01-01T05:00:00Z", task(c, d).get("expected_at"));
    }

    @Test
    public void theLocalDateIsReadInThePhonesZone() {
        RulesCloud c = cloud();
        TaskStoreCore store = new TaskStoreCore(java.time.ZoneOffset.UTC);
        TaskOps ops = new TaskOps(c, null, null, TestClock.ms(TestClock.START), null);
        TaskService s = new TaskService(store, ops, java.time.ZoneOffset.UTC);
        store.onSchema(2L);
        TaskService.Result r = s.addTask("UTC phone", 1, 1, "2030-01-01", "10:00:00");
        assertEquals("2030-01-01T10:00:00Z", task(c, r.taskId).get("expected_at"));
    }

    @Test
    public void titleAndDateAreRequiredAndBadDatesAreRefusedWithoutWriting() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        assertEquals(TaskService.TITLE_AND_DATE_MESSAGE, p.service.addTask("", 1, 1, "2030-01-01", "10:00:00").message);
        assertEquals(TaskService.TITLE_AND_DATE_MESSAGE, p.service.addTask("   ", 1, 1, "2030-01-01", "10:00:00").message);
        assertEquals(TaskService.TITLE_AND_DATE_MESSAGE, p.service.addTask("x", 1, 1, "", "10:00:00").message);
        assertEquals(TaskService.TITLE_AND_DATE_MESSAGE, p.service.addTask(null, 1, 1, null, null).message);
        String[][] bad = {{"2030-02-30", "10:00:00"}, {"2030-13-01", "10:00:00"}, {"tomorrow", "10:00:00"}, {"2030-01-01", "25:00:00"},
                {"2030-01-01", "10:61:00"}, {"2030-01-01", "noon"}, {"2030/01/01", "10:00:00"}};
        for (String[] b : bad) {
            TaskService.Result r = p.service.addTask("x", 1, 1, b[0], b[1]);
            assertFalse(b[0] + " " + b[1], r.ok);
            assertEquals(TaskService.BAD_DEADLINE_MESSAGE, r.message);
        }
        assertEquals(0, c.writeCount());
    }

    @Test
    public void levelsOutsideOneToThreeAreRefusedInWords() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        TaskService.Result r = p.service.addTask("x", 4, 1, "2030-01-01", "10:00:00");
        assertFalse(r.ok);
        assertEquals("Importance and urgency must be whole numbers from 1 to 3.", r.message);
        assertFalse(p.service.addTask("x", 1, 0, "2030-01-01", "10:00:00").ok);
        assertEquals(0, c.writeCount());
    }

    @Test
    public void nothingChangesBeforeTheLayoutIsKnownAndOnLayoutOneItSaysMigration() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);                   // the screen has not read the layout yet
        TaskService.Result r = p.service.addTask("x", 1, 1, "2030-01-01", "10:00:00");
        assertFalse(r.ok);
        assertEquals(TaskService.NOT_CONNECTED_MESSAGE, r.message);
        assertEquals(TaskService.NOT_CONNECTED_MESSAGE, p.service.deleteTask("101").message);
        assertEquals(TaskService.NOT_CONNECTED_MESSAGE, p.service.moveTask("101", 2, 1, NOW).message);
        p.store.onSchema(1L);
        r = p.service.addTask("x", 1, 1, "2030-01-01", "10:00:00");
        assertEquals(TaskStoreCore.MIGRATION_TEXT, r.message);
        assertTrue(p.service.deleteTask("101").message.toLowerCase().contains("migration"));
        assertTrue(p.service.moveTask("101", 2, 1, NOW).message.toLowerCase().contains("migration"));
        assertEquals("nothing was written", 0, c.writeCount());
    }

    // ---- drag and drop ---------------------------------------------------------------------------------------------------------

    @Test
    public void aMoveNeverGoesDownOrTwoImportanceStepsUp() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String a = addAt(p, "a", 2, 2);
        assertEquals(TaskService.NOT_ALLOWED_MESSAGE, p.service.moveTask(a, 1, 2, NOW).message);        // not down in importance
        assertEquals(TaskService.NOT_ALLOWED_MESSAGE, p.service.moveTask(a, 2, 1, NOW).message);        // not down in urgency
        String b = addAt(p, "b", 1, 1);
        assertEquals(TaskService.NOT_ALLOWED_MESSAGE, p.service.moveTask(b, 3, 1, NOW).message);        // not two importance steps
        TaskService.Result moved = p.service.moveTask(b, 2, 3, NOW);                                      // urgency may jump
        assertTrue(moved.toString(), moved.ok);
        p.refresh();
        assertEquals(2L, task(c, b).get("imp"));
        assertEquals(3L, task(c, b).get("urg"));
        assertEquals("[MANUAL] Migrated: 1,1 -> 2,3", lastLine(c, b));
        assertEquals(TaskService.NOT_ALLOWED_MESSAGE, p.service.moveTask("missing-id", 3, 3, NOW).message);
        assertEquals("nothing else was lowered", 2L, task(c, a).get("imp"));
        assertTrue(c.denied.isEmpty());
    }

    @Test
    public void droppingOnTheSameCellIsAcceptedAndChangesNothing() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String a = addAt(p, "a", 2, 2);
        int entries = history(c, a).size();
        TaskService.Result r = p.service.moveTask(a, 2, 2, NOW);
        assertTrue(r.toString(), r.ok);
        assertEquals("noop", r.state);
        assertEquals(entries, history(c, a).size());
    }

    @Test
    public void s4AMoveFromAStaleViewNeverLowersWhatAnotherDeviceRaised() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String t = addAt(p, "race", 1, 1);                                                // this phone's view now shows (1,1)
        TaskOps other = new TaskOps(c, null, null, TestClock.ms(TestClock.START + 50000), null);
        assertTrue(other.moveTask(t, 1, 3, "").ok);                                       // the other device raised urgency meanwhile
        TaskService.Result r = p.service.moveTask(t, 2, 1, NOW);                          // this phone asks for (2,1) from its stale view
        assertTrue(r.toString(), r.ok);
        assertEquals(2L, task(c, t).get("imp"));
        assertEquals(3L, task(c, t).get("urg"));                                          // both wins: nothing was lowered
        assertEquals(3, history(c, t).size());
    }

    @Test
    public void aMoveOfATaskAnotherDeviceJustDeletedIsRefusedAndWritesNothing() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String t = addAt(p, "x", 1, 1);
        TaskOps other = new TaskOps(c, null, null, TestClock.ms(TestClock.START + 50000), null);
        assertTrue(other.deleteTask(t).ok);
        assertEquals("this phone still shows it", 1, p.store.cards(NOW).size());
        TaskService.Result r = p.service.moveTask(t, 2, 1, NOW);
        assertFalse(r.ok);
        assertEquals(TaskService.NOT_ALLOWED_MESSAGE, r.message);
        assertEquals(1L, task(c, t).get("imp"));
    }

    @Test
    public void theMoveRuleUsesTheUrgencyTheScreenShowsNotTheStoredOne() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        Instant due = Instant.parse("2026-11-03T15:00:00Z");                              // 5 hours after NOW: shown as urgency 3
        TaskService.Result add = p.service.addTask("Soon", 2, 1, "2026-11-03", "20:30:00");
        assertEquals(TimeUtil.format(due), task(c, add.taskId).get("expected_at"));
        p.refresh();
        assertEquals(3, p.store.cards(NOW).get(0).urg);
        assertEquals(TaskService.NOT_ALLOWED_MESSAGE, p.service.moveTask(add.taskId, 3, 2, NOW).message);   // 2 is below the shown 3
        TaskService.Result r = p.service.moveTask(add.taskId, 3, 3, NOW);
        assertTrue(r.toString(), r.ok);
        assertEquals("[MANUAL] Migrated: 2,3 -> 3,3", lastLine(c, add.taskId));
        assertEquals("the stored urgency is raised by the move", 3L, task(c, add.taskId).get("urg"));
    }

    @Test
    public void theDragRuleTable() {
        assertTrue(TaskService.isMoveAllowed(1, 1, 1, 1));
        assertTrue(TaskService.isMoveAllowed(1, 1, 2, 3));
        assertTrue(TaskService.isMoveAllowed(2, 1, 3, 1));
        assertTrue(TaskService.isMoveAllowed(2, 2, 2, 3));
        assertFalse(TaskService.isMoveAllowed(1, 1, 3, 1));
        assertFalse(TaskService.isMoveAllowed(1, 1, 3, 3));
        assertFalse(TaskService.isMoveAllowed(2, 2, 1, 2));
        assertFalse(TaskService.isMoveAllowed(2, 2, 2, 1));
        assertFalse(TaskService.isMoveAllowed(3, 3, 2, 3));
    }

    // ---- delete -----------------------------------------------------------------------------------------------------------------

    @Test
    public void deleteMarksTheTaskAndTheMatrixDropsIt() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String t = addAt(p, "bye", 1, 1);
        TaskService.Result r = p.service.deleteTask(t);
        assertTrue(r.toString(), r.ok);
        assertEquals(Boolean.TRUE, task(c, t).get("deleted"));
        assertEquals("the node and its history stay", 1, history(c, t).size());
        p.refresh();
        assertTrue(p.store.cards(NOW).isEmpty());
        assertTrue(c.denied.isEmpty());
    }

    @Test
    public void deletingATaskThatIsAlreadyGoneIsNotAnError() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        TaskService.Result r = p.service.deleteTask("never-existed");
        assertTrue(r.toString(), r.ok);
        assertNull(c.get("ksm/tasks"));
    }

    // ---- the cloud misbehaving ---------------------------------------------------------------------------------------------------

    @Test
    public void withTheCloudDownTheChangeIsKeptAndTheAnswerSaysQueued() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String t = addAt(p, "kept", 1, 1);
        c.online = false;
        TaskService.Result add = p.service.addTask("later", 1, 1, "2030-01-01", "10:00:00");
        assertTrue(add.toString(), add.ok);
        assertTrue(add.isQueued());
        TaskService.Result del = p.service.deleteTask(t);
        assertTrue(del.ok && del.isQueued());
        assertEquals(2, p.ops.pendingCount());
        c.online = true;
        assertEquals(2, p.ops.flush().sent);
        assertEquals(Boolean.TRUE, task(c, t).get("deleted"));
    }

    @Test
    public void aWriteTheRulesRefuseGivesAnErrorTextAndIsNotKept() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        String t = addAt(p, "stuck", 1, 1);
        c.put("ksm/tasks/" + t + "/stray", 1L);                                          // now every write to this task is refused
        TaskService.Result r = p.service.deleteTask(t);
        assertFalse(r.ok);
        assertFalse(r.message.isEmpty());
        assertEquals(0, p.ops.pendingCount());
    }

    @Test
    public void stateAndIdsOfAcceptedAnswersAreFilled() {
        RulesCloud c = cloud();
        Phone p = new Phone(c, TestClock.START + 1000);
        p.refresh();
        TaskService.Result r = p.service.addTask("id", 1, 1, "2030-01-01", "10:00:00");
        assertEquals(20, r.taskId.length());
        assertEquals("sent", r.state);
        List<MatrixCard> none = p.store.cards(NOW);
        assertTrue(none.isEmpty());                                                       // not refreshed yet
    }
}
