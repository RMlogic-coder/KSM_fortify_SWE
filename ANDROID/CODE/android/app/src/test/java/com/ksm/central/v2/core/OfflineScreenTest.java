package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** What the Matrix shows and allows while changes are still waiting to be sent (the desktop's all_tasks and migrate_task on top of the queue). */
public class OfflineScreenTest {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Instant NOW = Instant.parse("2026-11-03T10:00:00Z");

    private static final class Phone {
        final RulesCloud cloud = new RulesCloud(TestClock.ms(TestClock.START));
        final TaskStoreCore store = new TaskStoreCore(INDIA);
        final TaskOps ops = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START + 1000), null);
        final TaskService service = new TaskService(store, ops, INDIA);
        volatile String reason = "";

        Phone() {
            ops.setUnreachableReason(new Supplier<String>() {
                @Override
                public String get() {
                    return reason;
                }
            });
            store.onSchema(2L);
            store.onTree(null);
        }

        List<MatrixCard> cards() {
            return store.cards(NOW, ops.queuedOps());
        }

        @SuppressWarnings("unchecked")
        void liveSnapshot() {
            Map<String, Object> ksm = (Map<String, Object>) cloud.tree.get("ksm");
            store.onTree(ksm == null ? null : ksm.get("tasks"));
        }
    }

    @Test
    public void aTaskAddedOfflineIsOnTheScreenAtOnce() {
        Phone p = new Phone();
        p.reason = "offline";
        TaskService.Result r = p.service.addTask("Offline task", 2, 3, "2026-11-04", "10:00:00");
        assertTrue(r.toString(), r.ok && r.isQueued());
        assertEquals(0, p.store.cards(NOW).size());                 // the plain snapshot knows nothing
        List<MatrixCard> cards = p.cards();
        assertEquals(1, cards.size());
        assertEquals("Offline task", cards.get(0).title);
        assertEquals("2,3", cards.get(0).cellKey());
        assertTrue(cards.get(0).history.get(0).contains("[MANUAL] Created."));
    }

    @Test
    public void aWaitingTaskCanBeDraggedAndTheRuleIsCheckedAgainstWhatTheScreenShows() {
        Phone p = new Phone();
        p.reason = "offline";
        String id = p.service.addTask("Drag me", 1, 1, "2026-12-30", "10:00:00").taskId;
        TaskService.Result down = p.service.moveTask(id, 1, 1, NOW);        // same cell: accepted, nothing changes
        assertTrue(down.ok);
        TaskService.Result far = p.service.moveTask(id, 3, 2, NOW);         // two importance steps
        assertFalse(far.ok);
        assertEquals(TaskService.NOT_ALLOWED_MESSAGE, far.message);
        TaskService.Result up = p.service.moveTask(id, 2, 3, NOW);
        assertTrue(up.toString(), up.ok && up.isQueued());
        assertEquals("2,3", p.cards().get(0).cellKey());
        TaskService.Result back = p.service.moveTask(id, 1, 3, NOW);        // down in importance: refused
        assertFalse(back.ok);
    }

    @Test
    public void aTaskDeletedOfflineDisappearsAtOnceAndStaysGoneAfterTheSend() {
        Phone p = new Phone();
        String id = p.service.addTask("Delete me", 1, 1, "2026-12-30", "10:00:00").taskId;
        p.liveSnapshot();
        assertEquals(1, p.cards().size());
        p.reason = "offline";
        assertTrue(p.service.deleteTask(id).isQueued());
        assertEquals(0, p.cards().size());
        p.reason = "";
        p.ops.flush();
        p.liveSnapshot();
        assertEquals(0, p.cards().size());
        assertEquals(Boolean.TRUE, ((Map<?, ?>) p.cloud.get("ksm/tasks/" + id)).get("deleted"));
    }

    @Test
    public void afterTheSendTheTaskIsInTheSnapshotAndTheQueueIsEmptyWithNoDoubleShown() {
        Phone p = new Phone();
        p.reason = "offline";
        p.service.addTask("Once", 2, 2, "2026-12-30", "10:00:00");
        p.reason = "";
        p.ops.flush();
        p.liveSnapshot();
        assertEquals(1, p.cards().size());
        assertEquals(0, p.ops.pendingCount());
        // even if the queue still held the (already sent) add, the picture would not double
        assertEquals(1, p.store.cards(NOW, p.ops.queuedOps()).size());
    }

    @Test
    public void theEscalationShownOnScreenSeesTheOverlayToo() {
        Phone p = new Phone();
        p.reason = "offline";
        p.service.addTask("Due soon", 1, 1, "2026-11-03", "20:00:00");        // 10 hours of local time left from NOW? (IST)
        List<MatrixCard> cards = p.cards();
        assertEquals(1, cards.size());
        assertEquals(3, cards.get(0).urg);                                     // the computed urgency, like the desktop
        assertNotNull(cards.get(0).remaining);
    }
}
