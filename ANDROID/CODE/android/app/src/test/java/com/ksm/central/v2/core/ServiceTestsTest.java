package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import org.junit.Before;
import org.junit.Test;

/** Phase A13.1: the Settings Test buttons (tests/test_settings_tests.py behaviour of settings_tests.py): statuses, sentences, no key in a result, one test at a time. */
public class ServiceTestsTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-02T09:30:00Z"), ZoneOffset.UTC);
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable r) {
            r.run();
        }
    };

    private static class Probe implements ServiceProbe {
        List<String> models = new ArrayList<>(Arrays.asList("llama-3.3-70b-versatile", "b-model"));
        Exception groqFail;
        Exception geminiFail;
        List<String> geminiKnown = new ArrayList<>();
        String project = "task-manager-x";
        Exception fbFail;
        final List<String> keysSeen = new ArrayList<>();

        @Override
        public List<String> groqModels(String key) throws Exception {
            keysSeen.add(key);
            if (groqFail != null) {
                throw groqFail;
            }
            return models;
        }

        @Override
        public boolean geminiHasModel(String key, String model) throws Exception {
            keysSeen.add(key);
            if (geminiFail != null) {
                throw geminiFail;
            }
            return geminiKnown.contains(model);
        }

        @Override
        public String firebaseCheck() throws Exception {
            if (fbFail != null) {
                throw fbFail;
            }
            return project;
        }
    }

    private SettingsRepository settings;
    private Probe probe;
    private ServiceTests tests;

    @Before
    public void setUp() {
        settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), CLOCK);
        probe = new Probe();
        tests = new ServiceTests(settings, probe, DIRECT);
    }

    private static Map<String, String> m(String... kv) {
        Map<String, String> r = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            r.put(kv[i], kv[i + 1]);
        }
        return r;
    }

    @Test
    public void noKeyIsSkippedWithoutACall() {
        ServiceTests.Result r = tests.run("groq", null);
        assertEquals("skip", r.status);
        assertEquals("No Groq key yet. Paste one first.", r.message);
        assertEquals("No Gemini key yet. Paste one first.", tests.run("gemini", null).message);
        assertTrue(probe.keysSeen.isEmpty());
    }

    @Test
    public void groqPassesWarnsAndFails() {
        String model = settings.get("GROQ_MODEL_ID");
        probe.models = new ArrayList<>(Arrays.asList(model, "x"));
        ServiceTests.Result ok = tests.run("groq", m("GROQ_API_KEY", " gsk_typed_key_123 "));
        assertEquals("pass", ok.status);
        assertEquals("Key works. Model '" + model + "' is available.", ok.message);
        assertEquals("gsk_typed_key_123", probe.keysSeen.get(0));   // unsaved typed value wins, trimmed

        probe.models = new ArrayList<>(Arrays.asList("z", "a", "c", "b", "e", "d", "g", "f"));
        ServiceTests.Result w = tests.run("groq", m("GROQ_API_KEY", "gsk_typed_key_123"));
        assertEquals("warn", w.status);
        assertEquals("Key works, but model '" + model + "' is not in your list. Chat will fail until you change the model.", w.message);
        assertEquals("Available examples: a, b, c, d, e, f", w.detail);

        probe.models = new ArrayList<>();
        assertEquals("Key works.", tests.run("groq", m("GROQ_API_KEY", "gsk_typed_key_123")).message);

        probe.groqFail = new Exception("HTTP 401: invalid api key");
        ServiceTests.Result f = tests.run("groq", m("GROQ_API_KEY", "gsk_typed_key_123"));
        assertEquals("fail", f.status);
        assertEquals("Groq rejected the key. Check it was copied completely and is still active.", f.message);
    }

    @Test
    public void geminiChecksBothModels() {
        Map<String, String> ov = m("GEMINI_API_KEY", "AIza_typed_key_123");
        probe.geminiKnown = new ArrayList<>(Arrays.asList(settings.get("GEMINI_MODEL_ID"), settings.get("SCREEN_MODEL_ID")));
        ServiceTests.Result ok = tests.run("gemini", ov);
        assertEquals("pass", ok.status);
        assertEquals("Key works. Both models are available.", ok.message);

        probe.geminiKnown = new ArrayList<>();
        ServiceTests.Result w = tests.run("gemini", ov);
        assertEquals("warn", w.status);
        assertEquals("Key works, but not found: Strategy model '" + settings.get("GEMINI_MODEL_ID") + "'; Screen scan model '"
                + settings.get("SCREEN_MODEL_ID") + "'. Fix the model name.", w.message);

        probe.geminiFail = new Exception("HTTP 429 RESOURCE_EXHAUSTED");
        assertEquals("Gemini says you are over the rate limit or quota. The key itself may be fine; try again later.", tests.run("gemini", ov).message);
    }

    @Test
    public void firebaseResults() {
        assertEquals("Connected to project 'task-manager-x'.", tests.run("firebase", null).message);
        probe.fbFail = new ServiceProbe.SetupProblem("Firebase is not set up.");
        ServiceTests.Result f = tests.run("firebase", null);
        assertEquals("fail", f.status);
        assertEquals("Firebase is not set up.", f.message);
        probe.fbFail = new Exception("connection reset");
        assertEquals("Could not reach Firebase. Check your internet connection (or proxy).", tests.run("firebase", null).message);
    }

    @Test
    public void explainErrorSentencesMatchThePython() {
        assertEquals("Groq could not find that model. Check the model name.", ServiceTests.explainError("groq", new Exception("404 model not found")));
        assertEquals("Could not reach Gemini. Check your internet connection (or proxy).", ServiceTests.explainError("gemini", new Exception("Read timed out")));
        assertEquals("Groq test failed: boom", ServiceTests.explainError("groq", new Exception("boom")));
        String longMsg = new String(new char[300]).replace('\0', 'x');
        assertEquals("Groq test failed: " + longMsg.substring(0, 200), ServiceTests.explainError("groq", new Exception(longMsg)));
    }

    @Test
    public void aKeyNeverAppearsInAResult() {
        String key = "TYPEDSECRETVALUE99";
        probe.groqFail = new Exception("HTTP 400 bad request for key " + key);
        ServiceTests.Result r = tests.run("groq", m("GROQ_API_KEY", key));
        assertFalse(r.message.contains(key));
        assertFalse(r.detail.contains(key));
        assertTrue(r.detail.contains("***"));
        // a saved key is removed too
        settings.set("GEMINI_API_KEY", "AIzaSavedKeyValue1234567");
        probe.geminiFail = new Exception("odd failure AIzaSavedKeyValue1234567 end");
        ServiceTests.Result g = tests.run("gemini", null);
        assertFalse(g.message.contains("AIzaSavedKeyValue1234567"));
        assertFalse(g.detail.contains("AIzaSavedKeyValue1234567"));
    }

    @Test
    public void unknownServiceAndOneTestAtATime() {
        assertEquals("Unknown service: slack", tests.start("slack", null));
        assertEquals("fail", tests.run("slack", null).status);

        final List<Runnable> held = new ArrayList<>();
        ServiceTests t = new ServiceTests(settings, probe, new Executor() {
            @Override
            public void execute(Runnable r) {
                held.add(r);
            }
        });
        assertEquals("", t.start("firebase", null));
        assertTrue(t.isRunning("firebase"));
        assertNull(t.last("firebase"));
        assertEquals("A test for this service is already running.", t.start("firebase", null));
        assertEquals("", t.start("groq", null));   // another service is free
        held.get(0).run();
        assertFalse(t.isRunning("firebase"));
        assertEquals("pass", t.last("firebase").status);
        assertEquals("", t.start("firebase", m("NOT_A_SETTING", "x")));   // unknown keys are dropped, not an error
    }

    @Test
    public void aCrashingProbeBecomesAFailedResultWithoutTheKey() {
        probe = new Probe() {
            @Override
            public String firebaseCheck() {
                throw new IllegalStateException("kaboom GEMINIKEYVALUE12345");
            }
        };
        tests = new ServiceTests(settings, probe, DIRECT);
        settings.set("GEMINI_API_KEY", "GEMINIKEYVALUE12345");
        assertEquals("", tests.start("firebase", null));
        // firebaseCheck's RuntimeException is not an Exception caught as checked; it surfaces through run() -> start() guard
        ServiceTests.Result r = tests.last("firebase");
        assertEquals("fail", r.status);
        assertFalse(r.message.contains("GEMINIKEYVALUE12345"));
    }
}
