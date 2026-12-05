package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.ZoneId;

/** The online-copy chip: Synced / Pending N / Offline / Off, with the desktop's rules (data_store.status, web_api.get_sync_status). */
public class SyncChipTest {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private static TaskStoreCore.Status core(String state, boolean ready, boolean migration, boolean listening, boolean seen, String err) {
        return new TaskStoreCore.Status(state, ready, migration, listening, seen, err);
    }

    private static TaskOps.Status queue(int pending, String err, int rejected, long lastSync) {
        return new TaskOps.Status(pending == 0 ? "synced" : "pending", pending, err, rejected, lastSync);
    }

    private static final TaskStoreCore.Status LIVE = core("synced", true, false, true, true, "");

    @Test
    public void notSetUpOrNotSignedInIsOff() {
        SyncChip c = SyncChip.compute(LIVE, queue(0, "", 0, 0), true, false, INDIA);
        assertEquals("off", c.state);
        assertEquals("Off", c.label);
        assertEquals(SyncChip.OFF_TIP, c.tip);
    }

    @Test
    public void nothingWaitingAndLiveIsSynced() {
        SyncChip c = SyncChip.compute(LIVE, queue(0, "", 0, 0), true, true, INDIA);
        assertEquals("synced", c.state);
        assertEquals("Synced", c.label);
        assertEquals("Not synced yet in this run.", c.tip);
    }

    @Test
    public void waitingChangesShowTheirNumber() {
        SyncChip c = SyncChip.compute(LIVE, queue(3, "", 0, 0), true, true, INDIA);
        assertEquals("pending", c.state);
        assertEquals("Pending 3", c.label);
    }

    @Test
    public void waitingChangesWhileTheConnectionIsDownIsOffline() {
        SyncChip c = SyncChip.compute(LIVE, queue(2, "", 0, 0), false, true, INDIA);
        assertEquals("offline", c.state);
        assertEquals("Offline", c.label);
        assertTrue(c.tip, c.tip.contains(SyncChip.OFFLINE_TEXT));
    }

    @Test
    public void aDownConnectionIsOfflineEvenWithNothingWaiting() {
        SyncChip c = SyncChip.compute(LIVE, queue(0, "", 0, 0), false, true, INDIA);
        assertEquals("offline", c.state);
    }

    @Test
    public void aFailedTryWithWaitingChangesIsOfflineAndSaysWhy() {
        SyncChip c = SyncChip.compute(LIVE, queue(1, "Could not reach Firebase.", 0, 0), true, true, INDIA);
        assertEquals("offline", c.state);
        assertTrue(c.tip, c.tip.endsWith("Could not reach Firebase."));
    }

    @Test
    public void beforeTheFirstSnapshotItIsPendingWithoutNumber() {
        SyncChip c = SyncChip.compute(core("pending", true, false, true, false, ""), queue(0, "", 0, 0), true, true, INDIA);
        assertEquals("pending", c.state);
        assertEquals("Pending", c.label);
    }

    @Test
    public void aListenerErrorIsOffline() {
        SyncChip c = SyncChip.compute(core("offline", true, false, false, true, "Firebase refused the read."), queue(0, "", 0, 0), true, true, INDIA);
        assertEquals("offline", c.state);
        assertTrue(c.tip.contains("Firebase refused the read."));
    }

    @Test
    public void theMigrationCaseIsOfflineLikeOnTheDesktopAndSaysWhy() {
        SyncChip c = SyncChip.compute(core("migration", false, true, false, false, ""), queue(0, "", 0, 0), true, true, INDIA);
        assertEquals("offline", c.state);
        assertEquals("Offline", c.label);
        assertTrue(c.tip.contains("migration needed"));
    }

    @Test
    public void theLastSyncTimeIsShownInLocalTime() {
        SyncChip c = SyncChip.compute(LIVE, queue(0, "", 0, 1793600000000L), true, true, INDIA);
        assertTrue(c.tip, c.tip.startsWith("Last sync: 2026-11-0"));
    }
}
