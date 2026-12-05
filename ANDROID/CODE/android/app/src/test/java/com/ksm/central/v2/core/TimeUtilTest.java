package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

public class TimeUtilTest {
    @Test
    public void givesTheSameAnswersAsPythonUtcText() {
        List<Object> cases = MiniJson.list(MiniJson.resource("time_cases.json"));
        assertTrue("fixture has cases", cases.size() >= 30);
        for (Object c : cases) {
            Map<String, Object> m = MiniJson.map(c);
            assertEquals("input <" + m.get("in") + ">", m.get("out"), TimeUtil.utcText(m.get("in")));
        }
    }

    @Test
    public void textWithoutZIsReadAsIndiaTime() {
        assertEquals("2026-11-03T18:29:59Z", TimeUtil.utcText("2026-11-03 23:59:59"));
        assertEquals("2026-11-03T18:29:59Z", TimeUtil.utcText("2026-11-03T23:59:59"));
        assertEquals("2026-11-03T18:30:00Z", TimeUtil.utcText("2026-11-04 00:00:00"));   // midnight India is the evening before in UTC
    }

    @Test
    public void textWithZIsKeptAfterACalendarCheck() {
        assertEquals("2026-11-03T18:29:59Z", TimeUtil.utcText("2026-11-03T18:29:59Z"));
        assertNull(TimeUtil.utcText("2026-13-45T10:00:00Z"));
        assertNull(TimeUtil.utcText("2027-02-29T10:00:00Z"));
        assertEquals("2028-02-29T12:00:00Z", TimeUtil.utcText("2028-02-29T12:00:00Z"));
    }

    @Test
    public void unreadableValuesGiveNullNeverAnException() {
        assertNull(TimeUtil.utcText(null));
        assertNull(TimeUtil.utcText(""));
        assertNull(TimeUtil.utcText("tomorrow"));
        assertNull(TimeUtil.utcText(12345));
        assertNull(TimeUtil.utcText(new Object()));
    }

    @Test
    public void instantsAndZonedTimesBecomeUtc() {
        assertEquals("2026-11-03T18:29:59Z", TimeUtil.utcText(Instant.parse("2026-11-03T18:29:59.900Z")));
        ZonedDateTime india = ZonedDateTime.of(2026, 11, 3, 23, 59, 59, 0, ZoneOffset.ofHoursMinutes(5, 30));
        assertEquals("2026-11-03T18:29:59Z", TimeUtil.utcText(india));
    }

    @Test
    public void aTimeWithoutAZoneUsesThePhonesZone() {
        LocalDateTime local = LocalDateTime.of(2026, 11, 3, 23, 59, 59);
        assertEquals("2026-11-03T18:29:59Z", TimeUtil.utcText(local, ZoneId.of("Asia/Kolkata")));
        assertEquals("2026-11-03T23:59:59Z", TimeUtil.utcText(local, ZoneOffset.UTC));
    }

    @Test
    public void formatMsCutsFractions() {
        assertEquals("2026-11-02T06:13:20Z", TimeUtil.formatMs(1793600000999L));
        assertEquals("1970-01-01T00:00:00Z", TimeUtil.formatMs(0));
    }

    @Test
    public void parseUtcIsStrict() {
        assertEquals(Instant.parse("2026-11-03T18:29:59Z"), TimeUtil.parseUtc("2026-11-03T18:29:59Z"));
        assertNull(TimeUtil.parseUtc("2026-11-03 23:59:59"));          // old format is NOT accepted for stored values
        assertNull(TimeUtil.parseUtc("2026-11-03T18:29:59"));
        assertNull(TimeUtil.parseUtc(null));
        assertNull(TimeUtil.parseUtc(7L));
    }

    @Test
    public void localDisplayTextUsesTheGivenZone() {
        ZoneId india = ZoneId.of("Asia/Kolkata");
        assertEquals("2026-11-03 23:59:59", TimeUtil.localText("2026-11-03T18:29:59Z", india));
        assertEquals("", TimeUtil.localText("garbage", india));
        assertEquals("", TimeUtil.localText(null, india));
        assertEquals("2026-11-02 11:43:20", TimeUtil.localTextFromMs(1793600000000L, india));
        assertEquals("2026-11-02 11:43:20", TimeUtil.localTextFromMs("1793600000000", india));
        assertEquals("", TimeUtil.localTextFromMs("x", india));
        assertEquals("", TimeUtil.localTextFromMs(null, india));
    }
}
