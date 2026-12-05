package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The reading side of the desktop TaskStore, in Java: golden comparison with Python and JavaScript, then the rules around it. */
public class TaskStoreCoreTest {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private static Map<String, Object> rec(String title, long imp, long urg, String due) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("title", title);
        r.put("imp", imp);
        r.put("urg", urg);
        r.put("created_at", "2026-11-01T00:00:00Z");
        r.put("updated_at", 1793700000000L);
        if (due != null) {
            r.put("expected_at", due);
        }
        return r;
    }

    private static TaskStoreCore ready(Map<String, Object> tasks) {
        TaskStoreCore s = new TaskStoreCore(INDIA);
        s.onSchema(2L);
        s.onTree(tasks);
        return s;
    }

    @Test
    public void everyScenarioGivesTheSameTasksAsPythonAndTheSameChipsAsTheJavaScript() {
        Map<String, Object> f = MiniJson.map(MiniJson.resource("matrix_cases.json"));
        assertEquals("Asia/Kolkata", f.get("zone"));
        TaskStoreCore store = ready(MiniJson.map(f.get("records")));
        List<Object> scenarios = MiniJson.list(f.get("scenarios"));
        int checked = 0;
        for (Object so : scenarios) {
            Map<String, Object> sc = MiniJson.map(so);
            Instant now = TimeUtil.parseUtc(sc.get("now_utc"));
            List<MatrixCard> got = store.cards(now);
            List<Object> want = MiniJson.list(sc.get("tasks"));
            String label = String.valueOf(sc.get("label"));
            StringBuilder ids = new StringBuilder();
            for (MatrixCard c : got) {
                ids.append(c.id).append(' ');
            }
            StringBuilder wantIds = new StringBuilder();
            for (Object w : want) {
                wantIds.append(MiniJson.map(w).get("id")).append(' ');
            }
            assertEquals(label + ": the same tasks in the same order", wantIds.toString(), ids.toString());
            for (int i = 0; i < want.size(); i++) {
                Map<String, Object> w = MiniJson.map(want.get(i));
                MatrixCard c = got.get(i);
                String at = label + " / " + c.id;
                assertEquals(at, w.get("title"), c.title);
                assertEquals(at + " importance", ((Number) w.get("imp")).intValue(), c.imp);
                assertEquals(at + " urgency shown", ((Number) w.get("urg")).intValue(), c.urg);
                assertEquals(at + " created", w.get("created_at"), TimeUtil.localText(c.createdUtc, INDIA));
                assertEquals(at + " due", w.get("expected_at"), c.dueLocal);
                assertEquals(at + " history", w.get("history"), c.history);
                assertEquals(at + " remaining", w.get("remaining"), c.remaining);
                assertEquals(at + " overdue", w.get("overdue"), c.overdue);
                assertEquals(at + " auto look", w.get("auto"), c.auto);
                assertEquals(at + " urgent now", w.get("urgent_now"), c.urgentNow);
                checked++;
            }
        }
        assertTrue("many tasks were compared: " + checked, checked >= 70);
    }

    @Test
    public void deletedDoneAndBrokenRecordsAreNotShown() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("ok", rec("Shown", 2, 2, null));
        Map<String, Object> d = rec("Deleted", 2, 2, null);
        d.put("deleted", Boolean.TRUE);
        t.put("del", d);
        Map<String, Object> done = rec("Done", 2, 2, null);
        done.put("done", Boolean.TRUE);
        t.put("done", done);
        Map<String, Object> reopened = rec("Reopened", 2, 2, null);
        reopened.put("done", Boolean.FALSE);
        t.put("reopened", reopened);
        t.put("junk", "text");
        Map<String, Object> bad = rec("Bad", 2, 2, null);
        bad.put("imp", "high");
        t.put("bad", bad);
        TaskStoreCore s = ready(t);
        List<String> ids = new ArrayList<>();
        for (MatrixCard c : s.cards(Instant.parse("2026-11-03T10:00:00Z"))) {
            ids.add(c.id);
        }
        assertEquals("[ok, reopened]", ids.toString());
    }

    @Test
    public void theUrgentNowRuleIsTheDesktopsRule() {
        assertTrue(MatrixCard.isUrgentNow(2, 3));
        assertTrue(MatrixCard.isUrgentNow(3, 3));
        assertTrue(MatrixCard.isUrgentNow(3, 2));
        assertFalse(MatrixCard.isUrgentNow(1, 3));
        assertFalse(MatrixCard.isUrgentNow(2, 2));
        assertFalse(MatrixCard.isUrgentNow(3, 1));
        assertFalse(MatrixCard.isUrgentNow(1, 1));
    }

    @Test
    public void remainingTextUsesDaysHoursMinutesAndSaysOverdueAtZero() {
        assertEquals("OVERDUE", MatrixCard.remainingText(100, 100));
        assertEquals("OVERDUE", MatrixCard.remainingText(99, 100));
        assertEquals("0h 0m", MatrixCard.remainingText(101, 100));
        assertEquals("0h 1m", MatrixCard.remainingText(160, 100));
        assertEquals("1h 0m", MatrixCard.remainingText(3700, 100));
        assertEquals("1d 0h 0m", MatrixCard.remainingText(86500, 100));
        assertEquals("2d 3h 5m", MatrixCard.remainingText(100 + 2 * 86400 + 3 * 3600 + 5 * 60 + 59, 100));
    }

    @Test
    public void theCardsCarryTheComputedUrgencyButTheRecordIsNotChanged() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("soon", rec("Soon", 2, 1, "2026-11-03T20:00:00Z"));
        TaskStoreCore s = ready(t);
        MatrixCard c = s.cards(Instant.parse("2026-11-03T10:00:00Z")).get(0);
        assertEquals(3, c.urg);
        assertTrue(c.urgentNow);
        assertEquals("2,3", c.cellKey());
        assertTrue(s.cacheJson().contains("\"urg\":1"));          // what is kept is the stored value
    }

    // ---- layout version and banner ---------------------------------------------------------------------------------------------

    @Test
    public void nothingIsShownBeforeTheLayoutVersionIsKnownToBeTwoOrMore() {
        TaskStoreCore s = new TaskStoreCore(INDIA);
        assertFalse(s.isReady());
        assertTrue(s.cards(Instant.now()).isEmpty());
        assertEquals("Waiting for Firebase to open the task list.", s.loadWarning());
        assertEquals("pending", s.status().state);
        s.onError("Could not reach Firebase.");
        assertEquals("Waiting for Firebase to open the task list (Could not reach Firebase.).", s.loadWarning());
        assertEquals("offline", s.status().state);
    }

    @Test
    public void layoutOneEmptiesTheListAndShowsTheMigrationText() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("a", rec("A", 1, 1, null));
        TaskStoreCore s = ready(t);
        assertEquals(1, s.cards(Instant.now()).size());
        assertTrue(s.onSchema(1L));
        assertTrue(s.cards(Instant.now()).isEmpty());
        assertEquals(TaskStoreCore.MIGRATION_TEXT, s.loadWarning());
        assertEquals("migration", s.status().state);
        assertTrue(s.status().migrationNeeded);
        assertEquals(0, s.recordCount());
        s.onSchema(null);                                         // a missing version counts as 0
        assertEquals("migration", s.status().state);
        s.onSchema("2");                                          // text is not a number
        assertFalse(s.isReady());
        s.onSchema(2.0);
        assertTrue(s.isReady());
    }

    @Test
    public void theChipStatesAreSyncedPendingOfflineAndMigration() {
        TaskStoreCore s = new TaskStoreCore(INDIA);
        s.onSchema(2L);
        assertEquals("pending", s.status().state);                // layout known, no snapshot yet
        s.setListening(true);
        assertEquals("pending", s.status().state);
        s.onTree(new LinkedHashMap<String, Object>());
        assertEquals("synced", s.status().state);
        s.setListening(false);
        assertEquals("pending", s.status().state);
        s.onError("lost");
        assertEquals("offline", s.status().state);
        s.setListening(true);
        s.onTree(null);
        assertEquals("synced", s.status().state);
        assertEquals("", s.status().lastError);
    }

    // ---- the saved copy ---------------------------------------------------------------------------------------------------------

    @Test
    public void theSavedCopyShowsTasksAtOnceAndTheFirstLiveSnapshotReplacesIt() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("a", rec("Still there", 1, 1, null));
        t.put("b", rec("Deleted on another device", 1, 1, null));
        TaskStoreCore first = ready(t);
        String saved = first.cacheJson();

        TaskStoreCore s = new TaskStoreCore(INDIA);
        assertEquals("", s.loadCache(saved));
        assertTrue("the copy alone is enough to show tasks (airplane mode)", s.isReady());
        assertEquals(2, s.cards(Instant.parse("2026-11-03T10:00:00Z")).size());
        assertEquals("pending", s.status().state);                // not live yet

        Map<String, Object> live = new LinkedHashMap<>();
        live.put("a", rec("Still there", 1, 1, null));          // b is not in Firebase any more
        s.onSchema(2L);
        s.setListening(true);
        s.onTree(live);
        List<MatrixCard> now = s.cards(Instant.parse("2026-11-03T10:00:00Z"));
        assertEquals(1, now.size());
        assertEquals("a", now.get(0).id);
        assertFalse("the saved text is rewritten without b", s.cacheJson().contains("Deleted on another device"));
        assertEquals("synced", s.status().state);
    }

    @Test
    public void aDamagedCopyIsIgnoredWithAWarningAndNothingIsShown() {
        String[] bad = {"{not json", "[]", "{\"tasks\":5}", "{\"version\":1}", ""};
        for (String b : bad) {
            TaskStoreCore s = new TaskStoreCore(INDIA);
            String w = s.loadCache(b);
            assertTrue(b, w.startsWith("The saved copy of the tasks could not be read"));
            assertFalse(s.isReady());
            assertTrue(s.cards(Instant.now()).isEmpty());
        }
        TaskStoreCore none = new TaskStoreCore(INDIA);
        assertEquals("no file is not a problem", "", none.loadCache(null));
    }

    @Test
    public void aCopyWithLayoutOneStaysEmptyAndShowsNoWarningUntilFirebaseAnswers() {
        TaskStoreCore s = new TaskStoreCore(INDIA);
        s.loadCache("{\"version\":1,\"schema\":1,\"tasks\":{\"a\":{\"title\":\"x\",\"imp\":1,\"urg\":1}}}");
        assertFalse(s.isReady());
        assertTrue(s.cards(Instant.now()).isEmpty());
    }

    @Test
    public void theWarningAboutADamagedCopyShowsOnlyOnceTheLayoutIsKnown() {
        TaskStoreCore s = new TaskStoreCore(INDIA);
        s.loadCache("{broken");
        s.onSchema(2L);
        assertTrue(s.loadWarning().startsWith("The saved copy"));
        s.onTree(new LinkedHashMap<String, Object>());
        assertTrue(s.isReady());
    }

    @Test
    public void unreadableRecordsInTheTreeAreSkippedAndAListTreeIsRead() {
        List<Object> list = new ArrayList<>();
        list.add(null);
        list.add(rec("From a list", 2, 2, null));
        TaskStoreCore s = ready(new LinkedHashMap<String, Object>());
        s.onTree(list);
        List<MatrixCard> c = s.cards(Instant.parse("2026-11-03T10:00:00Z"));
        assertEquals(1, c.size());
        assertEquals("1", c.get(0).id);
        s.onTree(null);
        assertTrue(s.cards(Instant.now()).isEmpty());
    }

    @Test
    public void theCopyNeverContainsAnythingButTaskRecordsAndTheVersion() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("a", rec("A", 1, 1, "2026-11-03T10:00:00Z"));
        Map<String, Object> saved = MiniJson.map(Json.parse(ready(t).cacheJson()));
        assertEquals("[version, schema, tasks]", saved.keySet().toString());
        assertEquals(1L, saved.get("version"));
        assertEquals(2L, saved.get("schema"));
    }

    @Test
    public void localTextFollowsTheGivenZone() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("a", rec("A", 1, 1, "2026-11-03T18:29:59Z"));
        TaskStoreCore india = ready(t);
        assertEquals("2026-11-03 23:59:59", india.cards(Instant.parse("2026-11-03T10:00:00Z")).get(0).dueLocal);
        TaskStoreCore utc = new TaskStoreCore(java.time.ZoneOffset.UTC);
        utc.onSchema(2L);
        utc.onTree(t);
        assertEquals("2026-11-03 18:29:59", utc.cards(Instant.parse("2026-11-03T10:00:00Z")).get(0).dueLocal);
    }
}
