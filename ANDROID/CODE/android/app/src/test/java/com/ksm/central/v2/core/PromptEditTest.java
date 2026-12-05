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

/** Phase A17: edit, validate, save, save as new, reset, delete (every guard rule), on an in-memory Firebase. */
public class PromptEditTest {
    private static PromptAssembler assembler;
    private static final PromptContext CTX = new PromptContext("Asha", "Bot", "a nurse");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-07T10:00:00Z"), ZoneOffset.UTC);
    private MemoryTreeCloud cloud;
    private PromptStore ps;
    private boolean on;
    private String editable;

    @BeforeClass
    public static void load() throws Exception {
        assembler = new PromptAssembler(PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json")));
    }

    @Before
    public void setUp() {
        long[] now = {1000};
        cloud = new MemoryTreeCloud(() -> now[0] += 10);
        ps = new PromptStore(assembler, new TestSupport.MapStore(), CLOCK);
        on = true;
        ps.setSwitches(() -> on, () -> true);
        ps.attachCloud(cloud, () -> "android:d-test");
        editable = assembler.editableLayoutIds("chat").get(0);
    }

    private static Map<String, Object> change(String id, Object text) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("text", text);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(id, spec);
        return m;
    }

    private static boolean ok(Map<String, Object> r) {
        return Boolean.TRUE.equals(r.get("ok"));
    }

    @Test
    public void saveWritesTheNextVersionAndAHistoryEntry() {
        Map<String, Object> r = ps.save("chat-default", change("extra", "Be brief."), null, "first");
        assertTrue(String.valueOf(r.get("message")), ok(r));
        assertEquals(1L, r.get("version"));
        @SuppressWarnings("unchecked")
        Map<String, Object> node = (Map<String, Object>) cloud.get(PromptStore.PROMPTS_ROOT + "/chat-default");
        assertEquals(1L, node.get("version"));
        assertNotNull(cloud.get(PromptStore.VERSIONS_ROOT + "/chat-default/1"));
        assertTrue((Boolean) ps.listPrompts().get(0).get("modified"));
        assertTrue(String.valueOf(ps.preview("chat-default", CTX).get("text")).contains("Be brief."));
        assertEquals(2L, ps.save("chat-default", change("extra", "Be brief and kind."), 1L, "").get("version"));
    }

    @Test
    public void guardRulesRefuseAndSaveNothing() {
        Map<String, Object> locked = ps.save("chat-default", change("identity_lock_does_not_exist", "x"), null, "");
        assertFalse(ok(locked));
        String lockedId = assembler.lockedLayoutIds("chat").iterator().next();
        Map<String, Object> r = ps.save("chat-default", change(lockedId, "x"), null, "");
        assertFalse(ok(r));
        assertTrue(String.valueOf(r.get("message")).contains("locked"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 4001; i++) {
            big.append('a');
        }
        assertFalse(ok(ps.save("chat-default", change("extra", big.toString()), null, "")));
        assertFalse(ok(ps.save("chat-default", change("extra", "key gsk_abcdefghijklmnopqrstuvwx"), null, "")));
        assertFalse(ok(ps.save("chat-default", change("extra", 5L), null, "")));
        assertNull(cloud.get(PromptStore.PROMPTS_ROOT + "/chat-default"));
        assertFalse(ok(ps.validate("chat-default", change(lockedId, "x"))));
        assertTrue(ok(ps.validate("chat-default", change("extra", "fine"))));
    }

    @Test
    public void totalLimitIsEnforced() {
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < 3900; i++) {
            t.append('a');
        }
        Map<String, Object> ch = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            ch.put("x-b" + i, new LinkedHashMap<String, Object>(change("x", t.toString()).get("x") instanceof Map
                    ? (Map<String, Object>) change("x", t.toString()).get("x") : null));
        }
        assertFalse(ok(ps.validate("chat-default", ch)));
    }

    @Test
    public void staleBaseVersionAndConcurrentSaveAreRefused() {
        assertTrue(ok(ps.save("chat-default", change("extra", "one"), null, "")));
        Map<String, Object> stale = ps.save("chat-default", change("extra", "two"), 0L, "");
        assertFalse(ok(stale));
        assertEquals(Boolean.TRUE, stale.get("conflict"));
        // somebody else saved version 2 online; the phone still thinks 1
        @SuppressWarnings("unchecked")
        Map<String, Object> node = (Map<String, Object>) cloud.get(PromptStore.PROMPTS_ROOT + "/chat-default");
        Map<String, Object> other = new LinkedHashMap<>(node);
        other.put("version", 2L);
        Map<String, Object> up = new LinkedHashMap<>();
        up.put("chat-default", other);
        cloud.update(PromptStore.PROMPTS_ROOT, up);
        Map<String, Object> r = ps.save("chat-default", change("extra", "three"), null, "");
        assertFalse(ok(r));
        assertEquals(Boolean.TRUE, r.get("conflict"));
        assertEquals(2L, ((Map<?, ?>) cloud.get(PromptStore.PROMPTS_ROOT + "/chat-default")).get("version"));
    }

    @Test
    public void saveAsNewOwnBlockAndDelete() {
        Map<String, Object> ch = change("extra", "Mine");
        String bid = ps.newBlockId();
        assertTrue(bid.startsWith("x-"));
        Map<String, Object> custom = new LinkedHashMap<>();
        custom.put("text", "Custom text");
        custom.put("title", "My block");
        custom.put("order", 5L);
        ch.put(bid, custom);
        assertFalse(ok(ps.saveAsNew("chat", "  ", ch, "", null, "")));
        Map<String, Object> r = ps.saveAsNew("chat", "My chat", ch, "desc", null, "");
        assertTrue(String.valueOf(r.get("message")), ok(r));
        String id = (String) r.get("prompt_id");
        assertEquals("My chat", ps.getPrompt(id).get("name"));
        assertEquals(Boolean.FALSE, ps.getPrompt(id).get("builtin"));
        assertTrue(String.valueOf(ps.preview(id, CTX).get("text")).contains("Custom text"));
        ps.setActive("chat", id);
        assertFalse(ok(ps.delete(id)));                       // in use
        ps.setActive("chat", "chat-default");
        assertFalse(ok(ps.delete("chat-default")));           // built-in
        assertTrue(ok(ps.delete(id)));
        assertNull(cloud.get(PromptStore.PROMPTS_ROOT + "/" + id));
        assertEquals(Boolean.FALSE, ps.getPrompt(id).get("ok"));
    }

    @Test
    public void resetBlockAndResetPromptGiveTheShippedGoldenTextBack() {
        Map<String, Object> ch = change(editable, "Changed text.");
        ch.put("extra", change("extra", "More").get("extra"));
        Map<String, Object> r = ps.save("chat-default", ch, null, "");
        if (!ok(r)) {
            ch.remove(editable);
            r = ps.save("chat-default", ch, null, "");
        }
        assertTrue(String.valueOf(r.get("message")), ok(r));
        assertTrue(ok(ps.resetBlock("chat-default", "extra")));
        assertTrue(ok(ps.resetPrompt("chat-default")));
        assertEquals(assembler.shippedBuilt("chat", CTX).text, ps.preview("chat-default", CTX).get("text"));
        assertFalse((Boolean) ps.listPrompts().get(0).get("modified"));
        assertFalse(ok(ps.resetBlock("chat-default", assembler.lockedLayoutIds("chat").iterator().next())));
    }
}
