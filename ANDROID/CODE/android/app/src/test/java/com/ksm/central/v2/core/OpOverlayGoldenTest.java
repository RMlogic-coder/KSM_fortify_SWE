package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The overlay of waiting operations on a snapshot against the REAL Python function: {@code overlay_cases.json} is made by
 * {@code tools/make_overlay_fixtures.py} from {@code data_store.apply_op} (33 cases: add, move, delete, done, history, set, order,
 * idempotence, odd input). Every expected snapshot comes from Python.
 */
public class OpOverlayGoldenTest {
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> cases() throws Exception {
        return (List<Map<String, Object>>) (Object) MiniJson.parse(TestSupport.resource("overlay_cases.json"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void everyCaseGivesWhatPythonGives() throws Exception {
        List<Map<String, Object>> cases = cases();
        assertTrue("the golden file has cases", cases.size() >= 30);
        for (Map<String, Object> c : cases) {
            Map<String, Object> got = OpOverlay.view((Map<String, Object>) c.get("snap"), (List<Map<String, Object>>) c.get("ops"));
            assertEquals(String.valueOf(c.get("name")), c.get("expected"), got);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void applyingTheWholeListAgainChangesNothing() throws Exception {
        // an operation that was sent is in the snapshot AND still in the queue for a moment: showing both must not change the picture
        for (Map<String, Object> c : cases()) {
            List<Map<String, Object>> ops = (List<Map<String, Object>>) c.get("ops");
            Map<String, Object> once = OpOverlay.view((Map<String, Object>) c.get("snap"), ops);
            Map<String, Object> twice = OpOverlay.view(once, ops);
            assertEquals(String.valueOf(c.get("name")), once, twice);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theSnapshotThatWasPassedInIsNeverChanged() throws Exception {
        for (Map<String, Object> c : cases()) {
            Map<String, Object> snap = (Map<String, Object>) c.get("snap");
            Object before = PyValue.copy(snap);
            OpOverlay.view(snap, (List<Map<String, Object>>) c.get("ops"));
            assertEquals(String.valueOf(c.get("name")), before, snap);
        }
    }

    @Test
    public void aBrokenOperationIsSkippedAndTheOthersStillShow() {
        Map<String, Object> bad = new java.util.LinkedHashMap<>();
        bad.put("op", "move");
        bad.put("id", "a");
        bad.put("imp", new Object());                        // not a number: must not stop the next one
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(bad);
        Map<String, Object> del = new java.util.LinkedHashMap<>();
        del.put("op", "delete");
        del.put("id", "a");
        ops.add(del);
        Map<String, Object> snap = new java.util.LinkedHashMap<>();
        Map<String, Object> rec = new java.util.LinkedHashMap<>();
        rec.put("title", "T");
        rec.put("imp", 1L);
        rec.put("urg", 1L);
        snap.put("a", rec);
        Map<String, Object> got = OpOverlay.view(snap, ops);
        assertEquals(Boolean.TRUE, ((Map<?, ?>) got.get("a")).get("deleted"));
    }
}
