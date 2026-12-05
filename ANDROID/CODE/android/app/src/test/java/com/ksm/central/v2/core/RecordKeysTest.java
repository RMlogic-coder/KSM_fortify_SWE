package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class RecordKeysTest {
    private static Instant at(Object iso) {
        return iso == null ? null : TimeUtil.parseUtc(iso);
    }

    @Test
    public void stampsIsoTextAndKeysMatchPython() {
        Map<String, Object> f = MiniJson.map(MiniJson.resource("key_cases.json"));
        for (Object o : MiniJson.list(f.get("record"))) {
            Map<String, Object> c = MiniJson.map(o);
            Instant when = at(c.get("when"));
            String dev = (String) c.get("device");
            assertEquals(c.get("stamp"), RecordKeys.utcStamp(when));
            assertEquals(c.get("iso"), RecordKeys.utcIso(when));
            assertEquals(c.get("key"), RecordKeys.recordKey(when, dev));
            assertTrue(RecordKeys.isRecordKey(RecordKeys.recordKey(when, dev)));
            assertEquals(dev, RecordKeys.deviceOf(RecordKeys.recordKey(when, dev)));
        }
    }

    @Test
    public void sameSecondKeysAreMovedForwardLikePython() {
        Map<String, Object> f = MiniJson.map(MiniJson.resource("key_cases.json"));
        for (Object o : MiniJson.list(f.get("unique"))) {
            Map<String, Object> c = MiniJson.map(o);
            Instant r = RecordKeys.uniqueUtc(at(c.get("last")), at(c.get("now")));
            assertEquals("last=" + c.get("last") + " now=" + c.get("now"), c.get("out"), RecordKeys.utcIso(r));
        }
    }

    @Test
    public void severalKeysInOneSecondAreAllDifferentAndRise() {
        Instant now = Instant.parse("2026-11-02T09:30:00Z");
        Instant last = null;
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            last = RecordKeys.uniqueUtc(last, now);
            keys.add(RecordKeys.recordKey(last, "d-1a2b3c4d"));
        }
        assertEquals("20261102T093000Z-d-1a2b3c4d", keys.get(0));
        assertEquals("20261102T093004Z-d-1a2b3c4d", keys.get(4));
        List<String> sorted = new ArrayList<>(keys);
        Collections.sort(sorted, RecordKeys.SESSION_ORDER);
        assertEquals(keys, sorted);
        assertEquals(5, new java.util.HashSet<>(keys).size());
    }

    @Test
    public void sessionOrderMatchesPythonSessionSortKey() {
        Map<String, Object> s = MiniJson.map(MiniJson.map(MiniJson.resource("key_cases.json")).get("sessions"));
        List<String> input = new ArrayList<>();
        for (Object o : MiniJson.list(s.get("input"))) {
            input.add((String) o);
        }
        Collections.sort(input, RecordKeys.SESSION_ORDER);
        List<Object> want = MiniJson.list(s.get("sorted"));
        assertEquals(want.size(), input.size());
        for (int i = 0; i < want.size(); i++) {
            assertEquals("position " + i, want.get(i), input.get(i));
        }
    }

    @Test
    public void messageKeysHaveSixDigits() {
        assertEquals("m000000", RecordKeys.messageKey(0));
        assertEquals("m000001", RecordKeys.messageKey(1));
        assertEquals("m123456", RecordKeys.messageKey(123456));
        assertEquals("m999999", RecordKeys.messageKey(999999));
        assertTrue(RecordKeys.isMessageKey("m000042"));
        assertFalse(RecordKeys.isMessageKey("m42"));
        assertFalse(RecordKeys.isMessageKey("x000042"));
        assertFalse(RecordKeys.isMessageKey(null));
    }

    @Test(expected = IllegalArgumentException.class)
    public void messageNumberOneMillionIsRefused() {
        RecordKeys.messageKey(1000000);
    }

    @Test
    public void keysAndDeviceIdsAreChecked() {
        assertTrue(RecordKeys.isDeviceId("d-1a2b3c4d"));
        assertFalse(RecordKeys.isDeviceId("d-1A2B3C4D"));
        assertFalse(RecordKeys.isDeviceId("d-1a2b3c4"));
        assertFalse(RecordKeys.isDeviceId(null));
        assertFalse(RecordKeys.isRecordKey("20261102T093000Z"));
        assertFalse(RecordKeys.isRecordKey("20261102T093000Z-d-1a2b3c4d-01"));        // no "-01" suffix is allowed
        assertNull(RecordKeys.deviceOf("2026-10-27_06:13:00"));
        assertNull(RecordKeys.deviceOf(null));
    }
}
