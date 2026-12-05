package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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

/** Phase A16: what the PROMPTS screen reads (list, blocks, preview, status) and the "Set in use" choice that waits and is sent. */
public class PromptsScreenTest {
    private static PromptAssembler assembler;
    private static final PromptContext CTX = new PromptContext("Asha", "Bot", "a nurse");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-07T10:00:00Z"), ZoneOffset.UTC);
    private TestSupport.MapStore cache;
    private PromptStore ps;
    private boolean on;

    @BeforeClass
    public static void load() throws Exception {
        assembler = new PromptAssembler(PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json")));
    }

    @Before
    public void setUp() {
        cache = new TestSupport.MapStore();
        ps = new PromptStore(assembler, cache, CLOCK);
        on = true;
        ps.setSwitches(() -> on, () -> true);
    }

    private static Map<String, Object> node(String role, String name, String extra) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("name", name);
        n.put("role", role);
        n.put("version", 2L);
        Map<String, Object> blocks = new LinkedHashMap<>();
        Map<String, Object> ex = new LinkedHashMap<>();
        ex.put("text", extra);
        ex.put("enabled", Boolean.TRUE);
        blocks.put("extra", ex);
        n.put("blocks", blocks);
        return n;
    }

    @Test
    public void previewOfEveryBuiltInEqualsTheShippedGoldenText() {
        for (String role : PromptStore.roles()) {
            Map<String, Object> r = ps.preview(PromptStore.builtinId(role), CTX);
            assertTrue(role, Boolean.TRUE.equals(r.get("ok")));
            assertEquals(role, assembler.shippedBuilt(role, CTX).text, r.get("text"));
            assertTrue(((Long) r.get("tokens")) > 0);
        }
    }

    @Test
    public void listHasBuiltInsFirstAndMarkers() {
        Map<String, Object> prompts = new LinkedHashMap<>();
        prompts.put("my-chat", node("chat", "My chat", "Be brief."));
        ps.applySnapshot(prompts, null);
        List<Map<String, Object>> list = ps.listPrompts();
        assertEquals(5, list.size());
        assertEquals("chat-default", list.get(0).get("id"));
        assertEquals("my-chat", list.get(4).get("id"));
        assertEquals(Boolean.TRUE, list.get(0).get("active"));
        assertEquals(Boolean.FALSE, list.get(0).get("modified"));
        assertEquals(Boolean.TRUE, list.get(4).get("modified"));
        assertEquals(Boolean.FALSE, list.get(4).get("builtin"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void blocksShowLockedAndTheExtraText() {
        Map<String, Object> prompts = new LinkedHashMap<>();
        prompts.put("my-chat", node("chat", "My chat", "Be brief."));
        ps.applySnapshot(prompts, null);
        Map<String, Object> d = ps.getPrompt("my-chat");
        assertEquals(Boolean.TRUE, d.get("ok"));
        boolean locked = false;
        boolean extra = false;
        for (Map<String, Object> b : (List<Map<String, Object>>) d.get("blocks")) {
            locked |= Boolean.TRUE.equals(b.get("locked"));
            if ("extra".equals(b.get("id"))) {
                extra = true;
                assertEquals("Be brief.", b.get("text"));
            }
        }
        assertTrue(locked);
        assertTrue(extra);
        assertEquals(Boolean.FALSE, ps.getPrompt("nope").get("ok"));
    }

    @Test
    public void setInUseChangesTheActivePromptAndWaitsUntilSent() {
        Map<String, Object> prompts = new LinkedHashMap<>();
        prompts.put("my-chat", node("chat", "My chat", "Be brief."));
        ps.applySnapshot(prompts, null);
        assertEquals("true", ps.setActive("chat", "my-chat")[0]);
        assertEquals("my-chat", ps.activeId("chat"));
        assertEquals("pending", ps.status().get("state"));
        // a snapshot that does not know the choice yet must not undo it
        ps.applySnapshot(prompts, null);
        assertEquals("my-chat", ps.activeId("chat"));
        MemoryTreeCloud cloud = new MemoryTreeCloud(() -> 1L);
        ps.flushActive(cloud);
        assertEquals("my-chat", cloud.get(PromptStore.ACTIVE_ROOT + "/chat"));
        assertEquals(0, ps.pendingActiveCount());
        assertEquals("synced", ps.status().get("state"));
    }

    @Test
    public void wrongRoleIsRefusedAndTheChoiceSurvivesARestart() {
        assertEquals("false", ps.setActive("audit", "chat-default")[0]);
        Map<String, Object> prompts = new LinkedHashMap<>();
        prompts.put("my-audit", node("audit", "My audit", ""));
        ps.applySnapshot(prompts, null);
        ps.setActive("audit", "my-audit");
        PromptStore again = new PromptStore(assembler, cache, CLOCK);
        assertEquals("my-audit", again.activeId("audit"));
        assertEquals(1, again.pendingActiveCount());
    }

    @Test
    public void switchOffKeepsTheChoiceWaitingAndStatusSaysOff() {
        on = false;
        ps.setActive("chat", "chat-default");
        MemoryTreeCloud cloud = new MemoryTreeCloud(() -> 1L);
        ps.flushActive(cloud);
        assertNull(cloud.get(PromptStore.ACTIVE_ROOT + "/chat"));
        assertEquals("off", ps.status().get("state"));
        assertFalse(ps.pendingActiveCount() == 0);
    }
}
