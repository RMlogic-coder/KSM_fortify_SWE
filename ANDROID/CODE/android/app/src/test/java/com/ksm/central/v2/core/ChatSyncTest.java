package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/** Phase A10: chat records, Clear context, restart memory. Mirrors tests/test_chat_sync.py and tests/test_record_shape.py (chat part). */
public class ChatSyncTest {
    private static final String DEV_A = "d-1a2b3c4d";
    private static final String DEV_B = "d-9f8e7d6c";
    private static final Instant T0 = Instant.parse("2026-11-02T09:30:00Z");
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable r) {
            r.run();
        }
    };
    private static final Pattern TIME = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$");

    private MemoryTreeCloud cloud;
    private boolean on;

    private static PromptAssembler assembler;
    private static PromptTemplates templates;

    @BeforeClass
    public static void load() throws Exception {
        templates = PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json"));
        assembler = new PromptAssembler(templates);
    }

    @Before
    public void setUp() {
        cloud = new MemoryTreeCloud(TestClock.ms(1000));
        on = true;
    }

    private ChatSync chat(String device, Instant at, TestSupport.MapStore store) {
        return chat(device, at, store, Redactor.NONE);
    }

    private ChatSync chat(String device, Instant at, TestSupport.MapStore store, Redactor red) {
        return new ChatSync(cloud, store, new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return on;
            }
        }, device, Clock.fixed(at, ZoneOffset.UTC), red, DIRECT, 20);
    }

    private ChatSync chat() {
        return chat(DEV_A, T0, new TestSupport.MapStore());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sessions() {
        Object v = cloud.get("ksm/chats");
        return v == null ? new TreeMap<String, Object>() : new TreeMap<>((Map<String, Object>) v);
    }

    private void seed(String session, String... roleText) {
        for (int i = 0; i < roleText.length; i += 2) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", roleText[i]);
            m.put("text", roleText[i + 1]);
            m.put("time", "2026-10-20 10:00:00");
            cloud.set("ksm/chats/" + session + "/" + RecordKeys.messageKey(i / 2), m);
        }
    }

    // ---- switch off
    @Test
    public void switchOffQueuesSendsAndLoadsNothing() {
        on = false;
        TestSupport.MapStore st = new TestSupport.MapStore();
        ChatSync c = chat(DEV_A, T0, st);
        assertFalse(c.record("user", "hello"));
        assertFalse(c.recordClear());
        assertEquals(0, c.loadRecent().lines.size());
        c.start();
        assertTrue(cloud.calls.isEmpty());
        assertEquals(0, c.pendingCount());
        assertNull(st.get("chat_outbox"));
        assertEquals("off", c.state());
    }

    // ---- saving
    @Test
    @SuppressWarnings("unchecked")
    public void messagesGoToOneSessionInOrderWithTheFourFields() {
        ChatSync c = chat();
        assertTrue(c.record("user", "first") && c.record("assistant", "second") && c.record("user", "third"));
        Map<String, Object> s = sessions();
        assertEquals(Arrays.asList("20261102T093000Z-d-1a2b3c4d"), new ArrayList<>(s.keySet()));
        Map<String, Object> msgs = new TreeMap<>((Map<String, Object>) s.get("20261102T093000Z-d-1a2b3c4d"));
        assertEquals(Arrays.asList("m000000", "m000001", "m000002"), new ArrayList<>(msgs.keySet()));
        int i = 0;
        for (String want : new String[]{"first", "second", "third"}) {
            Map<String, Object> m = (Map<String, Object>) msgs.get(RecordKeys.messageKey(i++));
            assertEquals(want, m.get("text"));
            assertEquals(new java.util.HashSet<>(Arrays.asList("role", "text", "time", "device")), m.keySet());
            assertEquals(DEV_A, m.get("device"));
            assertTrue(TIME.matcher((String) m.get("time")).matches());
        }
        assertEquals("synced", c.state());
    }

    @Test
    public void savedKeysNeverLeaveThePhoneNotEvenInTheOutboxFile() {
        final String secret = "gsk_Qw1Er2Ty3Ui4Op5As6Df7";
        Redactor red = new Redactor() {
            @Override
            public String redact(String t) {
                return t.replace(secret, "***");
            }
        };
        TestSupport.MapStore st = new TestSupport.MapStore();
        ChatSync c = chat(DEV_A, T0, st, red);
        cloud.online = false;
        assertTrue(c.record("user", "my key is " + secret));
        assertFalse(st.get("chat_outbox").contains(secret));
        cloud.online = true;
        c.start();
        assertFalse(Json.stringify(cloud.get("ksm/chats")).contains(secret));
        assertTrue(Json.stringify(cloud.get("ksm/chats")).contains("***"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void badRolesAndEmptyTextAreIgnoredAndLongTextIsCut() {
        ChatSync c = chat();
        assertFalse(c.record("system", "x"));
        assertFalse(c.record("user", "   "));
        assertFalse(c.record("marker", "x"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ChatSync.MAX_TEXT + 500; i++) {
            sb.append('a');
        }
        assertTrue(c.record("user", sb.toString()));
        Map<String, Object> msgs = (Map<String, Object>) sessions().values().iterator().next();
        assertEquals(ChatSync.MAX_TEXT, ((String) ((Map<String, Object>) msgs.get("m000000")).get("text")).length());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void offlineMessagesWaitAndAreSentLaterInOrder() {
        ChatSync c = chat();
        cloud.online = false;
        c.record("user", "one");
        c.record("assistant", "two");
        assertEquals("offline", c.state());
        assertEquals(2, c.pendingCount());
        cloud.online = true;
        assertTrue(sessions().isEmpty());
        c.start();
        Map<String, Object> msgs = (Map<String, Object>) sessions().values().iterator().next();
        assertEquals("one", ((Map<String, Object>) msgs.get("m000000")).get("text"));
        assertEquals("two", ((Map<String, Object>) msgs.get("m000001")).get("text"));
        assertEquals("synced", c.state());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theOutboxSurvivesARestart() {
        TestSupport.MapStore st = new TestSupport.MapStore();
        ChatSync c = chat(DEV_A, T0, st);
        cloud.online = false;
        c.record("user", "kept across restart");
        ChatSync c2 = chat(DEV_A, T0.plusSeconds(3600), st);        // same store, new object
        assertEquals(1, c2.pendingCount());
        cloud.online = true;
        c2.start();
        Map<String, Object> msgs = (Map<String, Object>) sessions().values().iterator().next();
        assertEquals("kept across restart", ((Map<String, Object>) msgs.get("m000000")).get("text"));
        assertEquals(0, c2.pendingCount());
    }

    @Test
    public void aDamagedOutboxFileIsIgnored() {
        TestSupport.MapStore st = new TestSupport.MapStore();
        st.put("chat_outbox", "{not json");
        assertEquals(0, chat(DEV_A, T0, st).pendingCount());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theSessionKeyAndTheClearUseTheNewKeyShape() {
        ChatSync c = chat();
        assertTrue(c.record("user", "hello") && c.record("assistant", "hi") && c.recordClear());
        Map<String, Object> s = sessions();
        assertEquals(Arrays.asList("20261102T093000Z-d-1a2b3c4d", "20261102T093001Z-d-1a2b3c4d"), new ArrayList<>(s.keySet()));
        Map<String, Object> marker = (Map<String, Object>) ((Map<String, Object>) s.get("20261102T093001Z-d-1a2b3c4d")).get("m000000");
        assertEquals("marker", marker.get("role"));
        assertEquals("context cleared", marker.get("text"));
        assertEquals(DEV_A, marker.get("device"));
    }

    @Test
    public void twoDevicesAtTheSameSecondGetDifferentSessions() {
        chat(DEV_A, T0, new TestSupport.MapStore()).record("user", "from A");
        chat(DEV_B, T0, new TestSupport.MapStore()).record("user", "from B");
        assertEquals(Arrays.asList("20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c"), new ArrayList<>(sessions().keySet()));
    }

    @Test
    public void clearingThreeTimesInOneSecondGivesThreeDistinctOrderedSessionsWithoutASuffix() {
        ChatSync c = chat();
        for (int i = 0; i < 3; i++) {
            assertTrue(c.recordClear());
        }
        assertEquals(Arrays.asList("20261102T093001Z-d-1a2b3c4d", "20261102T093002Z-d-1a2b3c4d", "20261102T093003Z-d-1a2b3c4d"),
                new ArrayList<>(sessions().keySet()));
    }

    @Test
    public void anUnusableDeviceIdQueuesAndSendsNothing() {
        for (String bad : new String[]{"", "d-xyz", "D-1A2B3C4D", "d-1a2b3c4", "d-1a2b3c4d5", null}) {
            ChatSync c = chat(bad, T0, new TestSupport.MapStore());
            assertFalse(c.record("user", "x"));
            assertFalse(c.recordClear());
        }
        assertTrue(cloud.calls.isEmpty());
    }

    // ---- loading
    @Test
    public void loadReturnsTheLastNMessagesAcrossSessionsOldestFirst() {
        seed("2026-10-20_10:00:00", "user", "q1", "assistant", "a1", "user", "q2", "assistant", "a2");
        seed("2026-10-21_10:00:00", "user", "q3", "assistant", "a3", "user", "q4");
        ChatSync c = new ChatSync(cloud, new TestSupport.MapStore(), alwaysOn(), DEV_A, Clock.fixed(T0, ZoneOffset.UTC), Redactor.NONE, DIRECT, 5);
        assertEquals(Arrays.asList("User: q2", "AI: a2", "User: q3", "AI: a3", "User: q4"), c.loadRecent().lines);
    }

    private java.util.function.BooleanSupplier alwaysOn() {
        return new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return true;
            }
        };
    }

    @Test
    public void loadStopsAtASessionThatHoldsAMarker() {
        seed("2026-10-20_10:00:00", "user", "old secret plan", "assistant", "old answer");
        seed("2026-10-21_10:00:00", "marker", "context cleared", "user", "after clear", "assistant", "ok");
        assertEquals(Arrays.asList("User: after clear", "AI: ok"), chat().loadRecent().lines);
        seed("2026-10-22_10:00:00", "marker", "context cleared");
        assertTrue(chat().loadRecent().lines.isEmpty());
    }

    @Test
    public void aMarkerInTheMiddleDropsWhatCameBeforeItInThatSession() {
        seed("2026-10-20_10:00:00", "user", "before", "marker", "context cleared", "user", "after");
        assertEquals(Arrays.asList("User: after"), chat().loadRecent().lines);
    }

    @Test
    public void theRunningSessionIsNotLoadedBack() {
        ChatSync c = chat();
        c.record("user", "this run");
        seed("2026-10-01_10:00:00", "user", "earlier");
        assertEquals(Arrays.asList("User: earlier"), c.loadRecent().lines);
    }

    @Test
    public void loadIgnoresMalformedRecordsAndRemovesKeys() {
        final String secret = "gsk_Lm1Kn2Jo3Ip4Hq5Gr6";
        Redactor red = new Redactor() {
            @Override
            public String redact(String t) {
                return t.replace(secret, "***");
            }
        };
        String s = "ksm/chats/2026-10-01_10:00:00/";
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("role", "user");
        a.put("text", "has " + secret);
        cloud.set(s + "m000000", a);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("role", "alien");
        b.put("text", "x");
        cloud.set(s + "m000001", b);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("role", "assistant");
        d.put("text", 42L);
        cloud.set(s + "m000002", d);
        cloud.set(s + "m000003", "junk");
        ChatSync.Loaded got = chat(DEV_A, T0, new TestSupport.MapStore(), red).loadRecent();
        assertEquals("", got.error);
        assertEquals(Arrays.asList("User: has ***"), got.lines);
    }

    @Test
    public void loadWhenTheCloudIsDownReturnsNothingAndDoesNotThrow() {
        cloud.online = false;
        ChatSync.Loaded got = chat().loadRecent();
        assertTrue(got.lines.isEmpty());
        assertFalse(got.error.isEmpty());
    }

    @Test
    public void historyIsReadAcrossDevicesAndOldAndNewKeysInTimeOrder() {
        seed("2026-10-01_10:00:00", "user", "old question", "assistant", "old answer");
        ChatSync a = chat(DEV_A, T0, new TestSupport.MapStore());
        ChatSync b = chat(DEV_B, T0.plusSeconds(300), new TestSupport.MapStore());
        a.record("user", "A says hi");
        a.record("assistant", "A reply");
        b.record("user", "B says hi");
        ChatSync c = chat(DEV_A, T0.plusSeconds(3600), new TestSupport.MapStore());
        assertEquals(Arrays.asList("User: old question", "AI: old answer", "User: A says hi", "AI: A reply", "User: B says hi"),
                c.loadRecent().lines);
    }

    @Test
    public void theMarkerStopsTheLoadWithTheNewKeysToo() {
        ChatSync a = chat();
        a.record("user", "before the clear");
        a.recordClear();
        a.record("user", "after the clear");
        assertEquals(Arrays.asList("User: after the clear"), chat(DEV_A, T0.plusSeconds(3600), new TestSupport.MapStore()).loadRecent().lines);
    }

    // ---- the rules (local copy of database.rules.json for chats)
    @Test
    @SuppressWarnings("unchecked")
    public void everyWrittenRecordPassesTheChatRules() {
        ChatSync c = chat();
        c.record("user", "hello");
        c.record("assistant", "hi there");
        c.recordClear();
        c.record("user", "after the clear");
        Pattern session = Pattern.compile("^[0-9]{8}T[0-9]{6}Z-d-[0-9a-f]{8}$");
        int seen = 0;
        for (Map.Entry<String, Object> s : sessions().entrySet()) {
            assertTrue(session.matcher(s.getKey()).matches());
            for (Map.Entry<String, Object> m : ((Map<String, Object>) s.getValue()).entrySet()) {
                Map<String, Object> v = (Map<String, Object>) m.getValue();
                assertTrue(RecordKeys.isMessageKey(m.getKey()));
                assertEquals(new java.util.HashSet<>(Arrays.asList("role", "text", "time", "device")), v.keySet());
                assertTrue(Arrays.asList("user", "assistant", "marker").contains(v.get("role")));
                assertTrue(((String) v.get("text")).length() <= 20000);
                assertTrue(TIME.matcher((String) v.get("time")).matches());
                assertTrue(RecordKeys.isDeviceId((String) v.get("device")));
                assertTrue(s.getKey().endsWith((String) v.get("device")));
                seen++;
            }
        }
        assertEquals(4, seen);
    }

    // ---- ChatSession (the chat window)
    private ChatSession session(ChatTest.FakeGroq groq, ChatSync sync) {
        SettingsRepository settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), Clock.fixed(T0, ZoneOffset.UTC));
        ChatEngine engine = new ChatEngine(groq, new PromptStore(assembler, null, Clock.fixed(T0, ZoneOffset.UTC)), settings);
        ChatSession s = new ChatSession(engine, null, new java.util.function.Supplier<String>() {
            @Override
            public String get() {
                return "[]";
            }
        }, settings, DIRECT, Clock.fixed(T0, ZoneOffset.UTC), ZoneId.of("Asia/Kolkata"), Redactor.NONE);
        if (sync != null) {
            s.attachSync(sync);
        }
        return s;
    }

    private static String lastUser(ChatTest.FakeGroq g) {
        List<GroqClient.Message> m = g.sent.get(g.sent.size() - 1);
        return m.get(m.size() - 1).content;
    }

    @Test
    @SuppressWarnings("unchecked")
    public void chatMessagesAndRepliesAreSavedAndAClearThenRestartForgetsTheOldChat() {
        ChatTest.FakeGroq g = new ChatTest.FakeGroq();
        g.replies.add("reply one");
        g.replies.add("reply two");
        ChatSync sync = chat();
        ChatSession s = session(g, sync);
        assertTrue(s.send("before clear"));
        s.clear();
        assertTrue(s.send("after clear"));
        Map<String, Object> all = sessions();
        assertEquals(2, all.size());                                   // 2 messages, then marker + 2 messages
        List<Object> second = new ArrayList<>(((Map<String, Object>) all.get("20261102T093001Z-d-1a2b3c4d")).values());
        assertEquals("marker", ((Map<String, Object>) second.get(0)).get("role"));
        assertEquals(3, second.size());
        // restart: new ChatSync (later clock), new ChatSession; history comes back to the marker only
        ChatTest.FakeGroq g2 = new ChatTest.FakeGroq();
        g2.replies.add("reply three");
        ChatSession s2 = session(g2, chat(DEV_A, T0.plusSeconds(3600), new TestSupport.MapStore()));
        s2.restoreHistory();
        boolean loaded = false;
        for (Map<String, String> m : s2.messagesFrom(0)) {
            loaded |= m.get("text").startsWith("Loaded 2 earlier");
        }
        assertTrue(loaded);
        assertTrue(s2.send("next"));
        String ctx = lastUserHistory(g2);
        assertTrue(ctx, ctx.contains("User: after clear") && ctx.contains("AI: reply two") && ctx.contains("User: next"));
        assertFalse(ctx, ctx.contains("before clear"));
    }

    private static String lastUserHistory(ChatTest.FakeGroq g) {
        StringBuilder sb = new StringBuilder();
        for (GroqClient.Message m : g.sent.get(g.sent.size() - 1)) {
            sb.append(m.content).append('\n');
        }
        return sb.toString();
    }

    @Test
    public void clearingWhileTheHistoryIsLoadingDiscardsTheLoad() {
        seed("2026-10-01_10:00:00", "user", "old", "assistant", "older");
        final List<Runnable> held = new ArrayList<>();
        Executor hold = new Executor() {
            @Override
            public void execute(Runnable r) {
                held.add(r);
            }
        };
        ChatTest.FakeGroq g = new ChatTest.FakeGroq();
        g.replies.add("ok");
        SettingsRepository settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), Clock.fixed(T0, ZoneOffset.UTC));
        ChatEngine engine = new ChatEngine(g, new PromptStore(assembler, null, Clock.fixed(T0, ZoneOffset.UTC)), settings);
        ChatSession s = new ChatSession(engine, null, new java.util.function.Supplier<String>() {
            @Override
            public String get() {
                return "[]";
            }
        }, settings, hold, Clock.fixed(T0, ZoneOffset.UTC), ZoneId.of("Asia/Kolkata"), Redactor.NONE);
        s.attachSync(chat());
        s.restoreHistory();
        s.clear();                                  // before the load runs
        for (Runnable r : new ArrayList<>(held)) {
            r.run();
        }
        for (Map<String, String> m : s.messagesFrom(0)) {
            assertFalse(m.get("text"), m.get("text").startsWith("Loaded"));
        }
    }

    @Test
    public void aBrokenSyncNeverReachesTheChatAndNoSyncIsFine() {
        ChatTest.FakeGroq g = new ChatTest.FakeGroq();
        g.replies.add("fine");
        ChatSession s = session(g, null);
        assertTrue(s.send("hi"));
        s.clear();
        s.restoreHistory();                         // no sync: nothing happens
        assertEquals(0, cloud.calls.size());
    }
}
