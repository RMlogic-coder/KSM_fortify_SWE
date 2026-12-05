package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class EscalationTest {
    @Test
    public void givesTheSameAnswersAsPythonEscalationFor() {
        Map<String, Object> f = MiniJson.map(MiniJson.resource("escalation_cases.json"));
        Instant now = TimeUtil.parseUtc(f.get("now"));
        List<Object> cases = MiniJson.list(f.get("cases"));
        assertTrue(cases.size() > 50);
        for (int i = 0; i < cases.size(); i++) {
            Map<String, Object> c = MiniJson.map(cases.get(i));
            Escalation.Change got = Escalation.forRecord("x", c.get("rec"), now);
            Map<String, Object> want = c.get("out") == null ? null : MiniJson.map(c.get("out"));
            String label = "case " + i + " " + c.get("rec");
            if (want == null) {
                assertNull(label, got);
            } else {
                assertTrue(label + " should escalate", got != null);
                assertEquals(label, ((Number) want.get("urg")).longValue(), got.urgency);
                assertEquals(label, want.get("key"), got.key);
                assertEquals(label, want.get("line"), got.line);
            }
        }
    }

    private static Map<String, Object> rec(String due, int urg) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("title", "t");
        r.put("imp", 2L);
        r.put("urg", (long) urg);
        r.put("expected_at", due);
        return r;
    }

    @Test
    public void theWindowsAreInclusive() {
        Instant now = Instant.parse("2026-11-02T12:00:00Z");
        assertEquals(3, Escalation.forRecord("a", rec("2026-11-03T12:00:00Z", 1), now).urgency);      // exactly 24 hours
        assertEquals(2, Escalation.forRecord("a", rec("2026-11-03T12:00:01Z", 1), now).urgency);      // one second more
        assertEquals(2, Escalation.forRecord("a", rec("2026-11-09T12:00:00Z", 1), now).urgency);      // exactly 7 days
        assertNull(Escalation.forRecord("a", rec("2026-11-09T12:00:01Z", 1), now));
        assertEquals(3, Escalation.forRecord("a", rec("2026-09-01T00:00:00Z", 2), now).urgency);      // overdue
        assertNull(Escalation.forRecord("a", rec("2026-11-02T13:00:00Z", 3), now));                   // never lowered
    }

    @Test
    public void pendingSkipsWhatWasAlreadyHandledInThisRun() {
        Instant now = Instant.parse("2026-11-02T12:00:00Z");
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("a", rec("2026-11-02T20:00:00Z", 1));
        snap.put("b", rec("2026-11-05T12:00:00Z", 1));
        snap.put("c", rec("2027-01-01T12:00:00Z", 1));
        Set<String> handled = new HashSet<>();
        List<Escalation.Change> first = Escalation.pending(snap, now, handled);
        assertEquals(2, first.size());
        assertEquals("a", first.get(0).taskId);
        assertEquals("auto-24h", first.get(0).key);
        assertEquals("b", first.get(1).taskId);
        assertEquals("auto-1w", first.get(1).key);
        handled.add(Escalation.handledKey("a", "auto-24h"));
        List<Escalation.Change> second = Escalation.pending(snap, now, handled);
        assertEquals(1, second.size());
        assertEquals("b", second.get(0).taskId);
        // when the clock moves into the 24 hour window, the week-level task needs the OTHER key, so it is not skipped
        List<Escalation.Change> later = Escalation.pending(snap, Instant.parse("2026-11-04T13:00:00Z"), handled);
        assertEquals("b", later.get(0).taskId);
        assertEquals("auto-24h", later.get(0).key);
    }
}
