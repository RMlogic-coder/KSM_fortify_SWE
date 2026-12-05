package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;

import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

/** A19: the chip and panel answer (twin of get_sync_status). */
public class SyncSummaryTest {
    private static SyncSummary.Part p(String state, boolean on, int pending, String err) {
        return new SyncSummary.Part("x", state, on, pending, err);
    }

    private static SyncSummary sum(long ms, SyncSummary.Part... parts) {
        return SyncSummary.compute(Arrays.asList(parts), ms, ZoneOffset.UTC);
    }

    @Test
    public void noActivePartIsOff() {
        SyncSummary s = sum(0, p("off", false, 0, ""), p("synced", false, 3, ""));
        assertEquals("off", s.state);
        assertEquals("Off", s.label);
        assertEquals("Last sync: nothing is sent online (every online-copy switch is off)", s.lastSyncLine());
        assertEquals("off", SyncSummary.compute(Collections.<SyncSummary.Part>emptyList(), 0, ZoneOffset.UTC).state);
    }

    @Test
    public void offlineWinsAndShowsFirstError() {
        SyncSummary s = sum(0, p("synced", true, 0, ""), p("offline", true, 2, "No network"), p("pending", true, 1, ""));
        assertEquals("offline", s.state);
        assertEquals("No network", s.error);
        assertEquals(3, s.pending);
        assertEquals("Offline", s.label);
    }

    @Test
    public void pendingCountsOnlyActiveParts() {
        SyncSummary s = sum(0, p("pending", true, 2, ""), p("pending", false, 9, ""));
        assertEquals("pending", s.state);
        assertEquals("Pending 2", s.label);
    }

    @Test
    public void pendingStateWithoutCount() {
        assertEquals("Pending", sum(0, p("pending", true, 0, "")).label);
    }

    @Test
    public void syncedShowsLastTime() {
        SyncSummary s = sum(1794046530000L, p("synced", true, 0, ""));
        assertEquals("synced", s.state);
        assertEquals("Synced", s.label);
        assertEquals("Last sync: " + s.lastSync, s.lastSyncLine());
        assertEquals("Last sync: " + s.lastSync, s.tip());
    }

    @Test
    public void neverSyncedLine() {
        assertEquals("Last sync: not yet in this run", sum(0, p("synced", true, 0, "")).lastSyncLine());
    }

    @Test
    public void migrationCountsAsOffline() {
        assertEquals("offline", sum(0, p("migration", true, 0, "")).state);
    }
}
