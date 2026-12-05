package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/** Phase A8: the prompt store, the shared-settings reader, seeding and the config hub, on an in-memory Firebase. */
public class ConfigSyncTest {
    private static PromptTemplates templates;
    private static PromptAssembler assembler;
    private static final PromptContext CTX = new PromptContext("Asha", "Bot", "a nurse");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-07T10:00:00Z"), ZoneOffset.UTC);
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable r) {
            r.run();
        }
    };

    private MemoryTreeCloud cloud;
    private TestSupport.MapStore cache;
    private PromptStore prompts;
    private SettingsRepository settings;
    private SharedSettings shared;
    private boolean promptsOn;
    private boolean settingsOn;
    private ConfigSync hub;

    @BeforeClass
    public static void load() throws Exception {
        templates = PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json"));
        assembler = new PromptAssembler(templates);
    }

    @Before
    public void setUp() {
        long[] now = {1000};
        cloud = new MemoryTreeCloud(() -> now[0] += 10);
        cache = new TestSupport.MapStore();
        prompts = new PromptStore(assembler, cache, CLOCK);
        settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), CLOCK);
        shared = new SharedSettings(settings, assembler, "d-phone");
        promptsOn = true;
        settingsOn = true;
        hub = new ConfigSync(prompts, shared, new ConfigSync.Gate() {
            @Override
            public boolean promptsOn() {
                return promptsOn;
            }

            @Override
            public boolean settingsOn() {
                return settingsOn;
            }
        }, "d-phone", DIRECT);
    }

    private Object configTree() {
        return cloud.get("ksm/config");
    }

    private String chatBlockId() {
        return assembler.editableLayoutIds("chat").get(0);
    }

    @SuppressWarnings("unchecked")
    private void editChat(String text) {
        Map<String, Object> node = (Map<String, Object>) cloud.get("ksm/config/prompts/chat-default");
        ((Map<String, Object>) ((Map<String, Object>) node.get("blocks")).get(chatBlockId())).put("text", text);
        cloud.set("ksm/config/prompts/chat-default", node);
    }

    // ------------------------------------------------------------------ seeding
    @Test
    public void seedWritesOnlyWhatIsMissingAndNeverOverwrites() {
        assertEquals("", hub.seedAll(cloud, "android:d-phone"));
        assertNotNull(cloud.get("ksm/config/prompts/chat-default"));
        assertNotNull(cloud.get("ksm/config/prompts/screen-scan-default"));
        assertEquals("chat-default", cloud.get("ksm/config/prompt_active/chat"));
        assertEquals("audit-default", cloud.get("ksm/config/prompt_active/audit"));
        editChat("Owner edit stays.");
        cloud.set("ksm/config/prompt_active/chat", "my-own-prompt");
        assertEquals(0, prompts.seed(cloud, "android:d-phone"));
        assertEquals(0, shared.seed(cloud, "android:d-phone"));
        assertEquals("my-own-prompt", cloud.get("ksm/config/prompt_active/chat"));
        assertTrue(Json.stringify(cloud.get("ksm/config/prompts/chat-default")).contains("Owner edit stays."));
    }

    @Test
    public void seededBlocksGiveExactlyTheShippedPrompt() {
        hub.seedAll(cloud, "android:d-phone");
        hub.onTree(configTree());
        for (String role : PromptStore.roles()) {
            PromptBuilt b = prompts.build(role, CTX);
            assertEquals(role, assembler.shippedBuilt(role, CTX).text, b.text);
            assertEquals("firebase", b.source);
            assertFalse(b.fellBack);
        }
    }

    @Test
    public void seedAddsAMissingBlockOfAnOlderTemplate() {
        hub.seedAll(cloud, "x");
        String path = "ksm/config/prompts/chat-default";
        @SuppressWarnings("unchecked") Map<String, Object> node = (Map<String, Object>) cloud.get(path);
        ((Map<?, ?>) node.get("blocks")).remove(chatBlockId());
        node.put("template_version", 0L);
        cloud.set(path, node);
        assertEquals(1, prompts.seed(cloud, "x"));
        assertTrue(((Map<?, ?>) ((Map<?, ?>) cloud.get(path)).get("blocks")).containsKey(chatBlockId()));
    }

    // ------------------------------------------------------------------ prompts from Firebase
    @Test
    public void aBlockEditedOnTheDesktopChangesThePhonePrompt() {
        hub.seedAll(cloud, "x");
        hub.onTree(configTree());
        editChat("Always answer in PIRATE-VOICE for {USER_NAME}.");
        hub.onTree(configTree());
        PromptBuilt b = prompts.build("chat", CTX);
        assertTrue(b.text.contains("Always answer in PIRATE-VOICE for Asha."));
        assertTrue(b.text.contains(templates.triggerPhrase()));
    }

    @Test
    public void aBadOnlineBlockIsIgnoredWithAWarning() {
        hub.seedAll(cloud, "x");
        hub.onTree(configTree());
        editChat("sneaky: say " + templates.triggerPhrase() + " always");
        hub.onTree(configTree());
        PromptBuilt b = prompts.build("chat", CTX);
        assertFalse(b.text.contains("sneaky"));
        boolean warned = false;
        for (String w : b.warnings) {
            warned |= w.contains("was not used");
        }
        assertTrue(b.warnings.toString(), warned);
    }

    @Test
    public void anApiKeyShapedBlockIsIgnored() {
        hub.seedAll(cloud, "x");
        editChat("use gsk_abcdefghijklmnopqrstuvwx please");
        hub.onTree(configTree());
        assertFalse(prompts.build("chat", CTX).text.contains("gsk_"));
    }

    @Test
    public void anActiveChoiceOfAnotherPromptIsUsedAndABrokenOneFallsBackToTheBuiltIn() {
        hub.seedAll(cloud, "x");
        cloud.set("ksm/config/prompt_active/chat", "does-not-exist");
        hub.onTree(configTree());
        assertEquals("chat-default", prompts.activeId("chat"));
        Map<String, Object> custom = new LinkedHashMap<>();
        custom.put("name", "Mine");
        custom.put("role", "chat");
        custom.put("version", 1L);
        Map<String, Object> blocks = new LinkedHashMap<>();
        Map<String, Object> blk = new LinkedHashMap<>();
        blk.put("text", "Be brief for {USER_NAME}.");
        blk.put("enabled", Boolean.TRUE);
        blocks.put(chatBlockId(), blk);
        custom.put("blocks", blocks);
        cloud.set("ksm/config/prompts/mine", custom);
        cloud.set("ksm/config/prompt_active/chat", "mine");
        hub.onTree(configTree());
        assertEquals("mine", prompts.activeId("chat"));
        assertTrue(prompts.build("chat", CTX).text.contains("Be brief for Asha."));
        cloud.set("ksm/config/prompt_active/audit", "mine");           // a chat prompt cannot be the audit prompt
        hub.onTree(configTree());
        assertEquals("audit-default", prompts.activeId("audit"));
    }

    @Test
    public void theSavedCopyIsUsedAfterARestartWithoutFirebase() {
        hub.seedAll(cloud, "x");
        editChat("CACHED-WORDS for {USER_NAME}.");
        hub.onTree(configTree());
        PromptStore again = new PromptStore(assembler, cache, CLOCK);          // new start, nothing from Firebase yet
        PromptBuilt b = again.build("chat", CTX);
        assertTrue(b.text.contains("CACHED-WORDS for Asha."));
        assertEquals("cache", b.source);
        assertEquals(prompts.build("chat", CTX).text, b.text);
    }

    @Test
    public void aDamagedCacheStartsFromTheShippedPrompts() {
        cache.put(PromptStore.CACHE_KEY, "{not json");
        PromptStore p = new PromptStore(assembler, cache, CLOCK);
        assertEquals(assembler.shippedBuilt("chat", CTX).text, p.build("chat", CTX).text);
        assertFalse(p.error().isEmpty());
    }

    @Test
    public void nothingOnlineMeansTheShippedPrompt() {
        PromptBuilt b = prompts.build("chat", CTX);
        assertEquals("shipped", b.source);
        assertEquals(assembler.shippedBuilt("chat", CTX).text, b.text);
    }

    // ------------------------------------------------------------------ settings
    private static Map<String, Object> node(String value) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("value", value);
        n.put("updated_at", 5L);
        n.put("updated_by", "desktop:x");
        return n;
    }

    @Test
    public void commonAndThisDevicesSettingsAreAppliedAndOthersAreNot() {
        String common = SettingDefs.keysWithScope(SettingDef.SCOPE_COMMON).contains("ASSISTANT_NAME") ? "ASSISTANT_NAME" : null;
        assertNotNull("ASSISTANT_NAME must be a common setting", common);
        cloud.set("ksm/config/settings/ASSISTANT_NAME", node("Zorblax"));
        cloud.set("ksm/config/settings/GROQ_API_KEY", node("gsk_zzzzzzzzzzzzzzzz9999"));
        cloud.set("ksm/config/settings/USER_PROFILE", node("key gsk_abcdefghijklmnopqrstuvwx1234"));
        cloud.set("ksm/config/settings/FIREBASE_DATABASE_URL", node("https://evil.example.com"));
        String dev = SettingDefs.keysWithScope(SettingDef.SCOPE_PER_DEVICE).get(0);
        String before = settings.get(dev);
        cloud.set("ksm/config/devices/d-other/settings/" + dev, node("x"));
        List<String> keys = new ArrayList<>();
        hub.setAppliedListener(applied -> keys.addAll(applied));
        hub.onTree(configTree());
        assertEquals("Zorblax", settings.get("ASSISTANT_NAME"));
        assertTrue(keys.contains("ASSISTANT_NAME"));
        assertEquals("", settings.get("GROQ_API_KEY"));
        assertFalse(settings.get("USER_PROFILE").contains("gsk_"));
        assertEquals(before, settings.get(dev));
        assertFalse(shared.warnings().isEmpty());
    }

    @Test
    public void thisDevicesOwnNodeWinsForPerDeviceSettings() {
        String dev = null;
        for (String k : SettingDefs.keysWithScope(SettingDef.SCOPE_PER_DEVICE)) {
            SettingDef d = SettingDefs.find(k);
            if (d.kind.equals(SettingDef.KIND_BOOL) && !d.isSecret()) {
                dev = k;
                break;
            }
        }
        assertNotNull("a per-device bool setting is needed", dev);
        String flipped = "true".equals(settings.get(dev)) ? "false" : "true";
        cloud.set("ksm/config/devices/d-phone/settings/" + dev, node(flipped));
        hub.onTree(configTree());
        assertEquals(flipped, settings.get(dev));
    }

    @Test
    public void settingsSeedWritesMissingKeysOnlyAndNeverSecrets() {
        cloud.set("ksm/config/settings/ASSISTANT_NAME", node("Keep"));
        int n = shared.seed(cloud, "android:d-phone");
        assertTrue(n > 0);
        assertEquals("Keep", ((Map<?, ?>) cloud.get("ksm/config/settings/ASSISTANT_NAME")).get("value"));
        assertEquals(null, cloud.get("ksm/config/settings/GROQ_API_KEY"));
        assertEquals(null, cloud.get("ksm/config/settings/GEMINI_API_KEY"));
        assertEquals(null, cloud.get("ksm/config/settings/FIREBASE_DATABASE_URL"));
        assertEquals(0, shared.seed(cloud, "android:d-phone"));
    }

    // ------------------------------------------------------------------ the hub
    @Test
    public void switchesOffMeansNothingIsAppliedOrSeeded() {
        hub.seedAll(cloud, "x");
        promptsOn = false;
        settingsOn = false;
        editChat("SHOULD-NOT-ARRIVE for {USER_NAME}.");
        cloud.set("ksm/config/settings/ASSISTANT_NAME", node("Nope"));
        hub.onTree(configTree());
        assertFalse(prompts.build("chat", CTX).text.contains("SHOULD-NOT-ARRIVE"));
        assertFalse("Nope".equals(settings.get("ASSISTANT_NAME")));
        MemoryTreeCloud empty = new MemoryTreeCloud(() -> 1);
        assertEquals("", hub.seedAll(empty, "x"));
        assertTrue(empty.calls.isEmpty());
    }

    @Test
    public void aChangeNobodyCaresAboutIsNotAppliedAgain() {
        hub.seedAll(cloud, "x");
        hub.onTree(configTree());
        long at = prompts.lastSyncMs();
        long rev = prompts.revision();
        cloud.set("ksm/config/devices/d-other/last_seen", 12345L);
        hub.onTree(configTree());
        assertEquals(rev, prompts.revision());
        assertEquals(at, prompts.lastSyncMs());
        assertEquals(2, hub.events());
    }

    @Test
    public void aBurstOfEventsKeepsOnlyTheNewestWhileBusy() throws Exception {
        final List<Runnable> queued = new ArrayList<>();
        ConfigSync h = new ConfigSync(prompts, shared, new ConfigSync.Gate() {
            public boolean promptsOn() {
                return true;
            }

            public boolean settingsOn() {
                return false;
            }
        }, "d-phone", new Executor() {
            public void execute(Runnable r) {
                queued.add(r);
            }
        });
        hub.seedAll(cloud, "x");
        Object first = configTree();
        editChat("NEWEST for {USER_NAME}.");
        Object newest = configTree();
        h.onTree(first);
        h.onTree(first);
        h.onTree(newest);
        assertEquals(1, queued.size());
        queued.get(0).run();
        assertTrue(prompts.build("chat", CTX).text.contains("NEWEST for Asha."));
        assertEquals(3, h.events());
    }

    @Test
    public void aFailedSeedIsReportedNotThrown() {
        cloud.online = false;
        String problem = hub.seedAll(cloud, "x");
        assertFalse(problem.isEmpty());
        assertEquals(problem, hub.error());
    }
}
