package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class TaskModelTest {
    private static Map<String, Object> hist(long at, String line) {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("at_ms", at);
        h.put("line", line);
        return h;
    }

    private static Map<String, Object> rec() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("title", "Submit lab report");
        r.put("imp", 2L);
        r.put("urg", 3L);
        r.put("created_at", "2026-11-01T08:00:00Z");
        r.put("expected_at", "2026-11-03T18:29:59Z");
        r.put("updated_at", 1793600000000L);
        return r;
    }

    @Test
    public void readsTheStoredFields() {
        TaskModel t = TaskModel.from("abc", rec());
        assertEquals("abc", t.id);
        assertEquals("Submit lab report", t.title);
        assertEquals(2, t.imp);
        assertEquals(3, t.urg);
        assertEquals("2026-11-01T08:00:00Z", t.createdAt);
        assertEquals("2026-11-03T18:29:59Z", t.expectedAt);
        assertFalse(t.done);
        assertFalse(t.deleted);
        assertTrue(t.isVisible());
        assertEquals(1793600000000L, t.updatedAt);
        assertEquals(java.time.Instant.parse("2026-11-03T18:29:59Z"), t.dueInstant());
        assertTrue(t.history.isEmpty());
    }

    @Test
    public void flagsAndMissingDeadline() {
        Map<String, Object> r = rec();
        r.remove("expected_at");
        r.put("done", Boolean.TRUE);
        r.put("done_at", 1793600005000L);
        r.put("deleted", Boolean.TRUE);
        TaskModel t = TaskModel.from("1", r);
        assertTrue(t.done);
        assertEquals(1793600005000L, t.doneAt);
        assertTrue(t.deleted);
        assertFalse(t.isVisible());
        assertEquals("", t.expectedAt);
        assertNull(t.dueInstant());
    }

    @Test
    public void historyIsSortedByTimeThenKey() {
        Map<String, Object> r = rec();
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("h1793600000020-bbbb", hist(20, "third"));
        h.put("auto-24h", hist(10, "second"));
        h.put("h1793600000010-aaaa", hist(10, "first? no, same time as auto: key order"));
        h.put("L001", hist(5, "very old"));
        r.put("history", h);
        List<String> keys = new ArrayList<>();
        for (TaskModel.HistoryEntry e : TaskModel.from("x", r).history) {
            keys.add(e.key);
        }
        assertEquals("[L001, auto-24h, h1793600000010-aaaa, h1793600000020-bbbb]", keys.toString());
    }

    @Test
    public void unusableRecordsGiveNull() {
        assertNull(TaskModel.from("x", null));
        assertNull(TaskModel.from("x", "text"));
        assertNull(TaskModel.from("x", new LinkedHashMap<String, Object>()));
        Map<String, Object> r = rec();
        r.remove("urg");
        assertNull(TaskModel.from("x", r));
        r = rec();
        r.put("imp", "high");
        assertNull(TaskModel.from("x", r));
    }

    @Test
    public void numbersSavedAsTextOrDecimalsAreStillRead() {
        Map<String, Object> r = rec();
        r.put("imp", "2");
        r.put("urg", 3.0);
        TaskModel t = TaskModel.from("x", r);
        assertEquals(2, t.imp);
        assertEquals(3, t.urg);
    }

    @Test
    public void aTreeAsMapOrDenseListGivesTheUsableTasksOnly() {
        Map<String, Object> tree = new LinkedHashMap<>();
        tree.put("a", rec());
        tree.put("b", "junk");
        tree.put("c", new LinkedHashMap<String, Object>());
        Map<String, Object> d = rec();
        d.put("deleted", Boolean.TRUE);
        tree.put("d", d);
        List<TaskModel> got = TaskModel.fromTree(tree);
        assertEquals(2, got.size());
        assertEquals("a", got.get(0).id);
        assertEquals("d", got.get(1).id);
        assertTrue(got.get(1).deleted);

        List<Object> list = new ArrayList<>();
        list.add(null);
        list.add(rec());
        list.add(null);
        list.add(rec());
        List<TaskModel> fromList = TaskModel.fromTree(list);
        assertEquals(2, fromList.size());
        assertEquals("1", fromList.get(0).id);
        assertEquals("3", fromList.get(1).id);
        assertTrue(TaskModel.fromTree(null).isEmpty());
    }
}
