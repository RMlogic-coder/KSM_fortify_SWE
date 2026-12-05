package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;

/** The testing time warp: same boxes, same texts as the desktop; and the screen's time is real time plus the offset. */
public class WarpTest {
    private static final Instant REAL = Instant.parse("2026-11-04T10:00:00Z");

    @Test
    public void startsSwitchedOff() {
        Warp w = new Warp();
        assertFalse(w.isWarped());
        assertEquals(REAL, w.now(REAL));
        assertEquals("", w.describe());
    }

    @Test
    public void daysAndHoursMoveTheScreensTime() {
        Warp w = new Warp();
        assertNull(w.apply("1", "2"));
        assertTrue(w.isWarped());
        assertEquals(26L * 3600000L, w.offsetMs());
        assertEquals(Instant.parse("2026-11-05T12:00:00Z"), w.now(REAL));
        assertEquals("Warp +1d 2h", w.describe());
    }

    @Test
    public void applyingReplacesTheOffsetItDoesNotAddToIt() {
        Warp w = new Warp();
        w.apply("5", "0");
        w.apply("0", "3");
        assertEquals(3L * 3600000L, w.offsetMs());
        w.apply("0", "0");
        assertFalse(w.isWarped());
        assertEquals(REAL, w.now(REAL));
    }

    @Test
    public void emptyBoxesMeanZeroLikeTheDesktopPage() {
        Warp w = new Warp();
        w.apply("2", "");
        assertEquals(2L * 86400000L, w.offsetMs());
        w.apply("", "");
        assertFalse(w.isWarped());
        w.apply("  ", null);
        assertFalse(w.isWarped());
    }

    @Test
    public void negativeAndDecimalValuesWorkLikePythonFloat() {
        Warp w = new Warp();
        assertNull(w.apply("-1", "0"));
        assertEquals(Instant.parse("2026-11-03T10:00:00Z"), w.now(REAL));
        assertEquals("Warp -1d", w.describe());
        assertNull(w.apply("1.5", "0.25"));
        assertEquals(129600000L + 900000L, w.offsetMs());
        assertNull(w.apply("+2", ".5"));
        assertEquals(2L * 86400000L + 1800000L, w.offsetMs());
        assertNull(w.apply("1e1", "0"));
        assertEquals(10L * 86400000L, w.offsetMs());
        assertNull(w.apply(" 3 ", " 4 "));
        assertEquals(3L * 86400000L + 4L * 3600000L, w.offsetMs());
    }

    @Test
    public void notNumbersGiveTheDesktopsSentenceAndChangeNothing() {
        Warp w = new Warp();
        w.apply("1", "1");
        long before = w.offsetMs();
        for (String bad : new String[]{"abc", "1,5", "1d", "0x10", "nan", "NaN", "inf", "--1", "1 2", "1e", "e5", "."}) {
            assertEquals(bad, Warp.BAD_NUMBERS, w.apply(bad, "0"));
            assertEquals(bad, Warp.BAD_NUMBERS, w.apply("0", bad));
            assertEquals(bad, before, w.offsetMs());
        }
        assertEquals("Warp days/hours must be numbers.", Warp.BAD_NUMBERS);
    }

    @Test
    public void aWarpThatWouldLeaveTheYearsOfADateIsRefused() {
        Warp w = new Warp();
        for (String big : new String[]{"999999999", "1e6", "-1e6", "1e999"}) {
            assertEquals(big, Warp.TOO_LARGE, w.apply(big, "0"));
            assertFalse(w.isWarped());
        }
        assertEquals(Warp.TOO_LARGE, w.apply("0", "1e12"));
        assertNull("a hundred years is fine", w.apply("36500", "0"));
        assertTrue(w.now(REAL).isAfter(REAL));
    }

    @Test
    public void describeIsShortAndReadable() {
        Warp w = new Warp();
        w.apply("0", "-3");
        assertEquals("Warp -3h", w.describe());
        w.apply("0", "0.5");
        assertEquals("Warp +30m", w.describe());
        w.apply("1", "0");
        assertEquals("Warp +1d", w.describe());
        w.apply("0", "0.001");
        assertEquals("Warp +0m", w.describe());
    }
}
