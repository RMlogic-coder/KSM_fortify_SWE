package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Phase A18: versions, history, restore, pruning, the offline queue (several saves = one version), conflicts and their two answers. */
public class PromptQueueTest {
    private static PromptAssembler assembler;
    private static final PromptContext CTX = new PromptContext("Asha", "Bot", "a nurse");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-07T10:00:00Z"), ZoneOffset.UTC);
    private MemoryTreeCloud cloud;
    private TestSupport.MapStore cache;
    private PromptStore ps;
    private boolean on;
    private boolean failHistory;

    @BeforeClass
    public static void load() throws Exception {
        assembler = new PromptAssembler(PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json")));
    }

    /** The in-memory cloud, but history writes can be made to fail. */
    private final class Flaky implements CloudStore {
        @Override
        public Object get(String path) {
            return cloud.get(path);
        }

        @Override
        public java.util.List<String> keys(String path) {
            return cloud.keys(path);
        }

        @Override
        public void update(String path, Map<String, Object> mapping) {
            if (failHistory && path.startsWith(PromptStore.VERSIONS_ROOT)) {
                throw new CloudException("offline");
            }
            cloud.update(path, mapping);
        }

        @Override
        public TxResult transaction(String path, TxFunction fn) {
            return cloud.transaction(path, fn);
        }
    }

    @Before
    public void setUp() {
        long[] now = {1000};
        cloud = new MemoryTreeCloud(() -> now[0] += 10);
        cache = new TestSupport.MapStore();
        ps = new PromptStore(assembler, cache, CLOCK);
        on = true;
        ps.setSwitches(() -> on, () -> true);
        ps.attachCloud(new Flaky(), () -> "android:d-test");
    }

    private static Map<String, Object> extra(String text) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("text", text);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("extra", spec);
        return m;
    }

    private static boolean ok(Map<String, Object> r) {
        return Boolean.TRUE.equals(r.get("ok"));
    }

    private long onlineVersion() {
        Object n = cloud.get(PromptStore.PROMPTS_ROOT + "/chat-default");
        return n == null ? 0 : (Long) ((Map<?, ?>) n).get("version");
    }

    @Test
    public void offlineSavesWaitAndGoUpAsOneVersion() {
        on = false;
        Map<String, Object> r1 = ps.save("chat-default", extra("one"), null, "a");
        Map<String, Object> r2 = ps.save("chat-default", extra("two"), null, "b");
        assertTrue(ok(r1) && ok(r2));
        assertEquals(Boolean.TRUE, r2.get("queued"));
        assertEquals(1L, r2.get("version"));                       // still version 1: both saves are one
        assertEquals("off", ps.status().get("state"));              // the switch is off: the work waits on the phone
        assertEquals(1L, ps.status().get("pending"));
        assertTrue((Boolean) ps.listPrompts().get(0).get("pending"));
        assertTrue(String.valueOf(ps.preview("chat-default", CTX).get("text")).contains("two"));
        // it survives a restart of the app
        PromptStore again = new PromptStore(assembler, cache, CLOCK);
        again.setSwitches(() -> true, () -> true);
        assertTrue((Boolean) again.listPrompts().get(0).get("pending"));
        on = true;
        ps.flush(new Flaky());
        assertEquals(1L, onlineVersion());
        assertNotNull(cloud.get(PromptStore.VERSIONS_ROOT + "/chat-default/1"));
        assertNull(cloud.get(PromptStore.VERSIONS_ROOT + "/chat-default/2"));
        assertFalse((Boolean) ps.listPrompts().get(0).get("pending"));
        assertEquals("synced".equals(ps.status().get("state")) || "starting".equals(ps.status().get("state")), true);
    }

    @Test
    public void aFailedHistoryWriteIsRetriedAndOnlyThenPruned() {
        failHistory = true;
        assertTrue(ok(ps.save("chat-default", extra("one"), null, "")));
        assertEquals(1L, onlineVersion());
        assertNull(cloud.get(PromptStore.VERSIONS_ROOT + "/chat-default/1"));
        assertEquals("offline", ps.status().get("state"));
        assertEquals(1L, ps.status().get("pending"));
        failHistory = false;
        ps.flush(new Flaky());
        assertNotNull(cloud.get(PromptStore.VERSIONS_ROOT + "/chat-default/1"));
        assertEquals(0L, ps.status().get("pending"));
    }

    @Test
    public void oldHistoryIsPrunedToTheKeepCount() {
        ps.setKeepVersions(() -> 2);
        for (int i = 1; i <= 4; i++) {
            assertTrue(ok(ps.save("chat-default", extra("v" + i), null, "")));
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> v = (List<Map<String, Object>>) ps.history("chat-default").get("versions");
        assertEquals(2, v.size());
        assertEquals(4L, v.get(0).get("n"));
        assertEquals(3L, v.get(1).get("n"));
    }

    @Test
    public void restoreMakesANewVersionWithTheOldText() {
        ps.save("chat-default", extra("first text"), null, "");
        ps.save("chat-default", extra("second text"), null, "");
        Map<String, Object> r = ps.restore("chat-default", 1, "");
        assertTrue(String.valueOf(r.get("message")), ok(r));
        assertEquals(3L, r.get("version"));
        String text = String.valueOf(ps.preview("chat-default", CTX).get("text"));
        assertTrue(text.contains("first text"));
        assertFalse(text.contains("second text"));
        assertFalse(ok(ps.restore("chat-default", 99, "")));
        on = false;
        assertFalse(ok(ps.restore("chat-default", 1, "")));
        assertFalse(ok(ps.history("chat-default")));
    }

    @Test
    public void conflictBlocksFurtherSavesAndKeepMineWinsOnTopOfTheirs() {
        on = false;
        ps.save("chat-default", extra("mine"), null, "");
        on = true;
        Map<String, Object> theirs = new LinkedHashMap<>();
        theirs.put("name", "Chat (default)");
        theirs.put("role", "chat");
        theirs.put("builtin", Boolean.TRUE);
        theirs.put("version", 3L);
        theirs.put("blocks", new LinkedHashMap<String, Object>());
        Map<String, Object> up = new LinkedHashMap<>();
        up.put("chat-default", theirs);
        cloud.update(PromptStore.PROMPTS_ROOT, up);
        ps.flush(new Flaky());
        assertEquals("conflict", ps.status().get("state"));
        assertEquals(1L, onlineVersion() - 2);                      // theirs (3) was not overwritten
        assertTrue((Boolean) ps.listPrompts().get(0).get("conflict"));
        assertFalse(ok(ps.save("chat-default", extra("more"), null, "")));
        Map<String, Object> r = ps.resolveConflict("chat-default", "mine");
        assertTrue(String.valueOf(r.get("message")), ok(r));
        assertEquals(4L, onlineVersion());
        assertTrue(String.valueOf(ps.preview("chat-default", CTX).get("text")).contains("mine"));
        assertFalse(ok(ps.resolveConflict("chat-default", "mine")));       // nothing left to settle
    }

    @Test
    public void conflictKeepTheirsDropsMyCopy() {
        on = false;
        ps.save("chat-default", extra("mine"), null, "");
        on = true;
        Map<String, Object> theirs = new LinkedHashMap<>();
        theirs.put("name", "Chat (default)");
        theirs.put("role", "chat");
        theirs.put("builtin", Boolean.TRUE);
        theirs.put("version", 2L);
        Map<String, Object> blk = new LinkedHashMap<>();
        blk.put("text", "their text");
        blk.put("enabled", Boolean.TRUE);
        Map<String, Object> blocks = new LinkedHashMap<>();
        blocks.put("extra", blk);
        theirs.put("blocks", blocks);
        Map<String, Object> up = new LinkedHashMap<>();
        up.put("chat-default", theirs);
        cloud.update(PromptStore.PROMPTS_ROOT, up);
        ps.flush(new Flaky());
        assertTrue(ok(ps.resolveConflict("chat-default", "theirs")));
        assertFalse((Boolean) ps.listPrompts().get(0).get("pending"));
        assertTrue(String.valueOf(ps.preview("chat-default", CTX).get("text")).contains("their text"));
        assertEquals(2L, onlineVersion());
    }
}
