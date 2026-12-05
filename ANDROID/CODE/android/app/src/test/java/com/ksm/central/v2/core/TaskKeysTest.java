package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleSupplier;

public class TaskKeysTest {
    private static DoubleSupplier from(final List<Object> values) {
        return new DoubleSupplier() {
            int i = 0;

            @Override
            public double getAsDouble() {
                return ((Number) values.get(i++)).doubleValue();
            }
        };
    }

    @Test
    public void pushIdsMatchPython() {
        Map<String, Object> f = MiniJson.map(MiniJson.resource("key_cases.json"));
        for (Object o : MiniJson.list(f.get("push"))) {
            Map<String, Object> c = MiniJson.map(o);
            long ms = ((Number) c.get("now_ms")).longValue();
            assertEquals("push id at " + ms, c.get("out"), TaskKeys.pushId(ms, from(MiniJson.list(c.get("rands")))));
        }
    }

    @Test
    public void historyKeysWithRandomMatchPython() {
        Map<String, Object> f = MiniJson.map(MiniJson.resource("key_cases.json"));
        for (Object o : MiniJson.list(f.get("history"))) {
            Map<String, Object> c = MiniJson.map(o);
            long ms = ((Number) c.get("at_ms")).longValue();
            assertEquals("history key at " + ms, c.get("out"), TaskKeys.historyKey(ms, from(MiniJson.list(c.get("rands")))));
        }
    }

    @Test
    public void pushIdsAreValidUniqueAndSortedByTime() {
        Set<String> seen = new HashSet<>();
        String last = "";
        for (int i = 0; i < 300; i++) {
            String id = TaskKeys.pushId(1793600000000L + i * 1000L, null);
            assertEquals(20, id.length());
            assertTrue(id, TaskKeys.isValidId(id));
            assertTrue("unique", seen.add(id));
            assertTrue("time part sorts in creation order", id.substring(0, 8).compareTo(last) >= 0);
            last = id.substring(0, 8);
        }
    }

    @Test
    public void historyKeysHaveTheShapeTheRulesAccept() {
        for (int i = 0; i < 50; i++) {
            assertTrue(TaskKeys.HISTORY_KEY.matcher(TaskKeys.historyKey(1793600000000L, null)).matches());
        }
        assertTrue(TaskKeys.HISTORY_KEY.matcher(TaskKeys.historyKey(5L, null)).matches());      // small times are zero padded
    }

    @Test
    public void historyKeysCountUpWithinOneMillisecondSoTheyKeepTheirOrder() {
        TaskKeys.setSequenceForTest(36 * 36 * 36 * 36 - 3);     // runs across the wrap-around too
        String previousSuffix = null;
        int inOrder = 0;
        for (int i = 0; i < 5; i++) {
            String k = TaskKeys.historyKey(1793600000000L, null);
            String suffix = k.substring(k.length() - 4);
            if (previousSuffix != null && suffix.compareTo(previousSuffix) > 0) {
                inOrder++;
            }
            previousSuffix = suffix;
        }
        assertEquals("three of four steps rise; the wrap-around is the one that restarts", 3, inOrder);
        TaskKeys.setSequenceForTest(0);
        String a = TaskKeys.historyKey(1793600000000L, null);
        String b = TaskKeys.historyKey(1793600000000L, null);
        assertEquals("0001", a.substring(a.length() - 4));
        assertEquals("0002", b.substring(b.length() - 4));
        assertTrue(a.compareTo(b) < 0);
        assertEquals("zzzz", TaskKeys.base36(36 * 36 * 36 * 36 - 1));
    }

    @Test
    public void idsAndAutoKeysAreChecked() {
        assertTrue(TaskKeys.isValidId("101"));
        assertTrue(TaskKeys.isValidId("-P5Pt0Ec-6MWizFbs2Ql"));
        assertTrue(TaskKeys.isValidId("a_b-C"));
        assertTrue(TaskKeys.isValidId("a1234567890123456789012345678901234567890".substring(0, 40)));
        assertFalse(TaskKeys.isValidId("a1234567890123456789012345678901234567890"));     // 41 characters
        assertFalse(TaskKeys.isValidId(""));
        assertFalse(TaskKeys.isValidId(null));
        assertFalse(TaskKeys.isValidId("a/b"));
        assertFalse(TaskKeys.isValidId("a.b"));
        assertFalse(TaskKeys.isValidId("a b"));
        assertTrue(TaskKeys.isAutoKey("auto-24h"));
        assertTrue(TaskKeys.isAutoKey("auto-1w"));
        assertFalse(TaskKeys.isAutoKey("auto-2w"));
        assertFalse(TaskKeys.isAutoKey(null));
    }
}
