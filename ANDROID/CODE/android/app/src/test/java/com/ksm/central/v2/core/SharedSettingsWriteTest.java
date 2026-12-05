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
import java.util.List;
import java.util.Map;

/** Phase A14.1: the write side of the shared settings (queue, check-then-write, conflict notice, offline, scopes). */
public class SharedSettingsWriteTest {
    private static PromptAssembler assembler;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-07T10:00:00Z"), ZoneOffset.UTC);
    private static final String ME = "android:d-phone";

    private MemoryTreeCloud cloud;
    private SettingsRepository settings;
    private SharedSettings shared;
    private TestSupport.MapStore state;
    private boolean on;

    @BeforeClass
    public static void load() throws Exception {
        assembler = new PromptAssembler(PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json")));
    }

    @Before
    public void setUp() {
        long[] now = {1000};
        cloud = new MemoryTreeCloud(() -> now[0] += 10);
        settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), CLOCK);
        state = new TestSupport.MapStore();
        on = true;
        shared = make();
    }

    private SharedSettings make() {
        SharedSettings s = new SharedSettings(settings, assembler, "d-phone");
        s.setSwitch(() -> on);
        s.setStateStore(state);
        s.attach();
        return s;
    }

    private String commonKey() {
        return "ASSISTANT_NAME";
    }

    private String commonPath() {
        return "ksm/config/settings/ASSISTANT_NAME";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> node(String path) {
        return (Map<String, Object>) cloud.get(path);
    }

    private void seedAndSee() {
        shared.seed(cloud, ME);
        shared.applySnapshot(cloud.get("ksm/config/settings"), cloud.get("ksm/config/devices"));
    }

    @Test
    public void localEditIsQueuedAndFlushWritesValueUpdatedAtAndWho() {
        seedAndSee();
        settings.set(commonKey(), "Maya");
        assertEquals(1, shared.pendingCount());
        SharedSettings.FlushResult r = shared.flush(cloud, ME);
        assertEquals(1, r.sent);
        assertEquals(0, shared.pendingCount());
        Map<String, Object> n = node(commonPath());
        assertEquals("Maya", n.get("value"));
        assertEquals(ME, n.get("updated_by"));
        assertTrue(n.get("updated_at") instanceof Number);
    }

    @Test
    public void sendHookFiresAfterAnEditButNotForCloudValues() {
        seedAndSee();
        final int[] hits = {0};
        shared.setSendHook(() -> hits[0]++);
        settings.set(commonKey(), "Maya");
        assertEquals(1, hits[0]);
        Map<String, Object> n = node(commonPath());
        n.put("value", "Zed");
        n.put("updated_at", 5L);
        cloud.set(commonPath(), n);
        shared.applySnapshot(cloud.get("ksm/config/settings"), null);
        assertEquals("Zed", settings.get(commonKey()));
        assertEquals(1, hits[0]);
    }

    @Test
    public void otherClientsValueWinsAndANoticeIsKept() {
        seedAndSee();
        settings.set(commonKey(), "Mine");
        Map<String, Object> n = node(commonPath());
        n.put("value", "Theirs");
        n.put("updated_at", 99999L);
        cloud.set(commonPath(), n);
        SharedSettings.FlushResult r = shared.flush(cloud, ME);
        assertEquals(1, r.conflicts);
        assertEquals(0, r.sent);
        assertEquals("Theirs", settings.get(commonKey()));
        assertEquals("Theirs", node(commonPath()).get("value"));
        List<Map<String, Object>> notes = shared.notices();
        assertEquals(1, notes.size());
        assertEquals("Mine", notes.get(0).get("mine"));
        assertEquals("Theirs", notes.get(0).get("theirs"));
        assertEquals(0, shared.pendingCount());
        assertEquals(1, shared.dismissNotices());
        assertTrue(shared.notices().isEmpty());
    }

    @Test
    public void offlineEditWaitsSurvivesRestartAndGoesOutLater() {
        seedAndSee();
        cloud.online = false;
        settings.set(commonKey(), "First");
        settings.set(commonKey(), "Second");
        SharedSettings.FlushResult r = shared.flush(cloud, ME);
        assertFalse(r.error.isEmpty());
        assertEquals(1, shared.pendingCount());
        cloud.online = true;
        SharedSettings again = make();                      // "restart": same settings and state store
        assertEquals(1, again.pendingCount());
        assertEquals(1, again.flush(cloud, ME).sent);
        assertEquals("Second", node(commonPath()).get("value"));
    }

    @Test
    public void switchOffQueuesAndSendsNothing() {
        seedAndSee();
        on = false;
        settings.set(commonKey(), "Quiet");
        assertEquals(0, shared.pendingCount());
        assertEquals(0, shared.flush(cloud, ME).sent);
        assertFalse("Quiet".equals(node(commonPath()).get("value")));
    }

    @Test
    public void onlyCommonAndPerDeviceKeysCanBeWritten() {
        for (String k : SharedSettings.shareableKeys()) {
            SettingDef d = SettingDefs.find(k);
            assertTrue(k, SettingDef.SCOPE_COMMON.equals(d.scope) || SettingDef.SCOPE_PER_DEVICE.equals(d.scope));
            assertFalse(k, d.isSecret());
        }
        seedAndSee();
        for (SettingDef d : SettingDefs.ALL) {
            if (SettingDef.SCOPE_LOCAL.equals(d.scope) || d.isSecret()) {
                settings.set(d.key, d.isSecret() ? "gsk_" + "a1b2c3d4e5f6a7b8c9d0e1f2" : settings.get(d.key));
            }
        }
        shared.flush(cloud, ME);
        assertEquals(0, shared.pendingCount());
        assertFalse(Json.stringify(cloud.get("ksm/config")).contains("gsk_"));
        for (SettingDef d : SettingDefs.ALL) {
            if (SettingDef.SCOPE_LOCAL.equals(d.scope) || d.isSecret()) {
                assertNull(d.key, cloud.get("ksm/config/settings/" + d.key));
                assertNull(d.key, cloud.get("ksm/config/devices/d-phone/settings/" + d.key));
            }
        }
    }

    @Test
    public void aValueThatLooksLikeAKeyIsNeverSent() {
        seedAndSee();
        settings.set(commonKey(), "gsk_" + "a1b2c3d4e5f6a7b8c9d0e1f2");
        shared.flush(cloud, ME);
        assertFalse(Json.stringify(cloud.get("ksm/config")).contains("gsk_"));
        assertEquals(0, shared.pendingCount());
    }

    @Test
    public void seedSkipsAKeyWithAWaitingEdit() {
        cloud.online = true;
        settings.set(commonKey(), "Waiting");
        assertEquals(1, shared.pendingCount());
        shared.seed(cloud, ME);
        assertNull(cloud.get(commonPath()));
    }

    @Test
    public void registerWritesNameKindAndLastSeenOnlyWhileOn() {
        shared.setDeviceName(() -> "Pixel");
        assertEquals("", shared.register(cloud));
        Map<String, Object> d = node("ksm/config/devices/d-phone");
        assertEquals("Pixel", d.get("name"));
        assertEquals("android", d.get("kind"));
        assertTrue(d.get("last_seen") instanceof Number);
        cloud.tree.clear();
        on = false;
        shared.register(cloud);
        assertNull(cloud.get("ksm/config/devices/d-phone"));
    }

    @Test
    public void failedSendAsksForARetryWithGrowingPauseAndSuccessResetsIt() {
        seedAndSee();
        final java.util.List<Long> delays = new java.util.ArrayList<>();
        shared.setRetryHook(delays::add);
        cloud.online = false;
        settings.set(commonKey(), "A");
        shared.flush(cloud, ME);
        shared.flush(cloud, ME);
        shared.flush(cloud, ME);
        assertEquals(java.util.Arrays.asList(30000L, 60000L, 120000L), delays);
        cloud.online = true;
        assertEquals(1, shared.flush(cloud, ME).sent);
        cloud.online = false;
        settings.set(commonKey(), "B");
        shared.flush(cloud, ME);
        assertEquals(30000L, (long) delays.get(3));
    }

    @Test
    public void noticeTextNamesTheKeyAndBothValues() {
        seedAndSee();
        settings.set(commonKey(), "Mine");
        Map<String, Object> n = node(commonPath());
        n.put("value", "Theirs");
        n.put("updated_at", 99999L);
        cloud.set(commonPath(), n);
        shared.flush(cloud, ME);
        String t = shared.noticeText();
        assertTrue(t.contains("ASSISTANT_NAME") && t.contains("Mine") && t.contains("Theirs"));
        shared.dismissNotices();
        assertEquals("", shared.noticeText());
    }
}
