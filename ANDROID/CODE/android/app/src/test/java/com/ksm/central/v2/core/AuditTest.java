package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/** Phase A11: the audit query, the audit workflow and the audit record (tests/test_record_sync.py, audit part). */
public class AuditTest {
    private static final String DEV = "d-1a2b3c4d";
    private static final Instant T0 = Instant.parse("2026-11-02T09:30:00Z");
    private static final Clock CLOCK = Clock.fixed(T0, ZoneOffset.UTC);
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable r) {
            r.run();
        }
    };
    private static final Pattern TIME = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$");
    private static PromptAssembler assembler;

    private MemoryTreeCloud cloud;
    private boolean on;
    private TestSupport.MapStore store;
    private FakeGemini gemini;
    private SettingsRepository settings;
    private PromptStore prompts;

    static final class FakeGemini implements GeminiClient {
        boolean available = true;
        RuntimeException fail;
        String reply = "Do these three things today.";
        final List<String> prompts = new ArrayList<>();
        final List<String> models = new ArrayList<>();
        final List<Double> temps = new ArrayList<>();

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public String generate(String model, String prompt, double temperature) {
            models.add(model);
            prompts.add(prompt);
            temps.add(temperature);
            if (fail != null) {
                throw fail;
            }
            return reply;
        }
    }

    @BeforeClass
    public static void load() throws Exception {
        assembler = new PromptAssembler(PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json")));
    }

    @Before
    public void setUp() {
        cloud = new MemoryTreeCloud(TestClock.ms(1000));
        on = true;
        store = new TestSupport.MapStore();
        gemini = new FakeGemini();
        settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), CLOCK);
        prompts = new PromptStore(assembler, null, CLOCK);
    }

    private RecordSync records(String device, Instant at, TestSupport.MapStore st) {
        return new RecordSync(cloud, st, new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return on;
            }
        }, device, Clock.fixed(at, ZoneOffset.UTC), Redactor.NONE, DIRECT);
    }

    private AuditSession session(RecordSync rs) {
        return new AuditSession(new AuditEngine(gemini, prompts, settings), new Supplier<String>() {
            @Override
            public String get() {
                return "[{\"id\": \"101\"}]";
            }
        }, DIRECT, Redactor.NONE, rs);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> audits() {
        Object v = cloud.get("ksm/audits");
        return v == null ? new TreeMap<String, Object>() : new TreeMap<>((Map<String, Object>) v);
    }

    // ---- the query and the call
    @Test
    public void theQueryIsThePromptThenTheMatrixAndTheCallUsesTheModelAndTemperature() {
        AuditEngine e = new AuditEngine(gemini, prompts, settings);
        String q = e.query("MATRIX");
        assertTrue(q.endsWith("\n\nHERE IS MY CURRENT MATRIX DATA:\nMATRIX"));
        assertEquals(prompts.build("audit", new PromptContext(settings.get("USER_NAME"), settings.get("ASSISTANT_NAME"),
                settings.get("USER_PROFILE"))).text + "\n\nHERE IS MY CURRENT MATRIX DATA:\nMATRIX", q);
        assertEquals("Do these three things today.", e.run("MATRIX"));
        assertEquals(settings.get("GEMINI_MODEL_ID"), gemini.models.get(0));
        assertEquals(0.7, gemini.temps.get(0), 0.0);
        assertEquals(q, gemini.prompts.get(0));
    }

    @Test
    public void aMissingKeyGivesTheDesktopMessageAndNoCall() {
        gemini.available = false;
        try {
            new AuditEngine(gemini, prompts, settings).run("x");
            assertTrue(false);
        } catch (GroqClient.AiException e) {
            assertEquals("GEMINI_API_KEY is not set (or the 'google-genai' package isn't installed). Add it in the SETTINGS tab to enable strategy audits.",
                    e.getMessage());
        }
        assertTrue(gemini.prompts.isEmpty());
        AuditSession s = session(null);
        assertFalse(s.start());
        assertFalse(s.available());
    }

    // ---- the workflow
    @Test
    public void anAuditRunsOnceAndKeepsItsTextAndAnErrorBecomesErrorText() {
        AuditSession s = session(null);
        assertTrue(s.start());
        assertEquals("Do these three things today.", s.text());
        assertFalse(s.isRunning());
        gemini.fail = new GroqClient.AiException("Gemini says too many requests");
        assertTrue(s.start());
        assertEquals("[ERROR]: Gemini says too many requests", s.text());
        assertFalse(s.isRunning());
    }

    @Test
    public void aSecondAuditWhileOneRunsIsRefused() {
        final List<Runnable> held = new ArrayList<>();
        AuditSession s = new AuditSession(new AuditEngine(gemini, prompts, settings), new Supplier<String>() {
            @Override
            public String get() {
                return "[]";
            }
        }, new Executor() {
            @Override
            public void execute(Runnable r) {
                held.add(r);
            }
        }, Redactor.NONE, null);
        assertTrue(s.start());
        assertTrue(s.isRunning());
        assertFalse(s.start());
        held.get(0).run();
        assertFalse(s.isRunning());
        assertTrue(s.start());
    }

    // ---- the record
    @Test
    @SuppressWarnings("unchecked")
    public void aFinishedAuditIsSavedWithTheFourFieldsAndAFailedOneIsNot() {
        AuditSession s = session(records(DEV, T0, store));
        assertTrue(s.start());
        Map<String, Object> a = audits();
        assertEquals(Arrays.asList("20261102T093000Z-d-1a2b3c4d"), new ArrayList<>(a.keySet()));
        Map<String, Object> r = (Map<String, Object>) a.get("20261102T093000Z-d-1a2b3c4d");
        assertEquals(new HashSet<>(Arrays.asList("question", "answer", "time", "device")), r.keySet());
        assertEquals("Strategy audit of the task matrix", r.get("question"));
        assertEquals("Do these three things today.", r.get("answer"));
        assertEquals(DEV, r.get("device"));
        assertTrue(TIME.matcher((String) r.get("time")).matches());
        gemini.fail = new GroqClient.AiException("boom");
        s.start();
        assertEquals(1, audits().size());
        assertFalse(Json.stringify(cloud.get("ksm")).contains("HERE IS MY CURRENT MATRIX"));     // never the matrix
    }

    @Test
    public void switchOffAndBadDeviceAndEmptyAnswerSaveNothing() {
        on = false;
        assertFalse(records(DEV, T0, store).recordAudit("x"));
        on = true;
        for (String bad : new String[]{"", "d-xyz", "D-1A2B3C4D", "d-1a2b3c4", null}) {
            assertFalse(records(bad, T0, new TestSupport.MapStore()).recordAudit("x"));
        }
        assertFalse(records(DEV, T0, store).recordAudit("   "));
        assertTrue(cloud.calls.isEmpty());
        assertEquals("off", offState());
    }

    private String offState() {
        on = false;
        String s = records(DEV, T0, new TestSupport.MapStore()).state();
        on = true;
        return s;
    }

    @Test
    public void threeAuditsInOneSecondGetDistinctOrderedKeysAndTwoDevicesDoNotOverwrite() {
        RecordSync r = records(DEV, T0, store);
        for (int i = 0; i < 3; i++) {
            assertTrue(r.recordAudit("a" + i));
        }
        records("d-9f8e7d6c", T0, new TestSupport.MapStore()).recordAudit("from B");
        assertEquals(Arrays.asList("20261102T093000Z-d-1a2b3c4d", "20261102T093000Z-d-9f8e7d6c", "20261102T093001Z-d-1a2b3c4d",
                "20261102T093002Z-d-1a2b3c4d"), new ArrayList<>(audits().keySet()));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aScanHasTheScanShapeAndTextIsCut() {
        RecordSync r = records(DEV, T0, store);
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 40500; i++) {
            big.append('a');
        }
        assertTrue(r.recordScan("What error?", big.toString(), 2, "gemini-x"));
        Map<String, Object> scans = (Map<String, Object>) cloud.get("ksm/scans");
        Map<String, Object> rec = (Map<String, Object>) scans.values().iterator().next();
        assertEquals(new HashSet<>(Arrays.asList("question", "answer", "monitor", "model", "time", "device")), rec.keySet());
        assertEquals(40000, ((String) rec.get("answer")).length());
        assertEquals(2L, rec.get("monitor"));
        assertFalse(rec.containsKey("image"));
    }

    @Test
    public void offlineAuditsWaitSurviveARestartAndAreSentLater() {
        RecordSync r = records(DEV, T0, store);
        cloud.online = false;
        r.recordAudit("kept");
        assertEquals("offline", r.state());
        RecordSync r2 = records(DEV, T0.plusSeconds(60), store);
        assertEquals(1, r2.pendingCount());
        cloud.online = true;
        assertTrue(audits().isEmpty());
        r2.start();
        assertEquals(1, audits().size());
        assertEquals("synced", r2.state());
    }

    @Test
    public void savedKeysNeverReachTheOutboxFileOrTheCloud() {
        final String secret = "AIzaSyA1b2C3d4E5f6G7h8";
        Redactor red = new Redactor() {
            @Override
            public String redact(String t) {
                return t.replace(secret, "***");
            }
        };
        RecordSync r = new RecordSync(cloud, store, new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return true;
            }
        }, DEV, CLOCK, red, DIRECT);
        cloud.online = false;
        r.recordAudit("my key " + secret);
        assertFalse(store.get("record_outbox").contains(secret));
        cloud.online = true;
        r.start();
        assertFalse(Json.stringify(cloud.get("ksm/audits")).contains(secret));
    }
}
