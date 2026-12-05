package com.ksm.central.v2.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Map;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/** Phase A12: the screen-scan prompt, the image call, the size rule, the workflow and the text-only record (screen_analyzer.py, web_api scan part). */
public class ScanTest {
    private static final Instant T0 = Instant.parse("2026-11-02T09:30:00Z");
    private static final Clock CLOCK = Clock.fixed(T0, ZoneOffset.UTC);
    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable r) {
            r.run();
        }
    };
    private static final ScanEngine.Sleeper NO_SLEEP = new ScanEngine.Sleeper() {
        @Override
        public void sleep(long millis) {
            slept++;
        }
    };
    private static int slept;
    private static PromptAssembler assembler;

    private static final class Fake implements GeminiClient {
        boolean available = true;
        final List<RuntimeException> failures = new ArrayList<>();
        String reply = "  A browser and a notes app.  ";
        final List<String> prompts = new ArrayList<>();
        final List<String> models = new ArrayList<>();
        final List<Double> temps = new ArrayList<>();
        final List<byte[]> images = new ArrayList<>();

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public String generate(String model, String prompt, double temperature) {
            throw new AssertionError("a scan must use the image call");
        }

        @Override
        public String generateWithImage(String model, String prompt, byte[] jpeg, double temperature) {
            models.add(model);
            prompts.add(prompt);
            temps.add(temperature);
            images.add(jpeg);
            if (!failures.isEmpty()) {
                throw failures.remove(0);
            }
            return reply;
        }
    }

    private Fake gemini;
    private SettingsRepository settings;
    private PromptStore prompts;
    private MemoryTreeCloud cloud;
    private ScanEngine engine;

    @BeforeClass
    public static void load() throws Exception {
        assembler = new PromptAssembler(PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json")));
    }

    @Before
    public void setUp() {
        slept = 0;
        gemini = new Fake();
        settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), CLOCK);
        prompts = new PromptStore(assembler, null, CLOCK);
        cloud = new MemoryTreeCloud(TestClock.ms(1000));
        engine = new ScanEngine(gemini, prompts, settings, NO_SLEEP);
    }

    private RecordSync records() {
        return new RecordSync(cloud, new TestSupport.MapStore(), new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return true;
            }
        }, "d-1a2b3c4d", CLOCK, Redactor.NONE, DIRECT);
    }

    private static ScanImage img() {
        return new ScanImage(new byte[] {1, 2, 3, 4}, new byte[] {9}, 4000, 3000, 1920, 1440, "gallery");
    }

    @Test
    public void onlyAWiderImageShrinksAndTheHeightIsCutLikePython() {
        assertArrayEquals(new int[] {1920, 1440}, ScanEngine.targetSize(4000, 3000, 1920));
        assertArrayEquals(new int[] {1920, 1080}, ScanEngine.targetSize(1920, 1080, 1920));
        assertArrayEquals(new int[] {800, 1280}, ScanEngine.targetSize(800, 1280, 1920));
        assertArrayEquals(new int[] {1000, 333}, ScanEngine.targetSize(3000, 1000, 1000));
        assertEquals(666, ScanEngine.targetSize(1500, 999, 1000)[1]);   // int(999 * (1000/1500)) = 666
    }

    @Test
    public void thePromptIsTheScreenScanPromptAndAQuestionIsAppended() {
        String base = engine.loadPrompt();
        assertFalse(base.isEmpty());
        assertEquals(base, engine.query(null));
        assertEquals(base, engine.query("   "));
        assertEquals(base + "\n\nEXTRA QUESTION FROM THE USER (answer it after the main report):\nWhat error?", engine.query("  What error?  "));
    }

    @Test
    public void theCallUsesTheScanModelTemperatureAndTheImageAndTrimsTheAnswer() {
        byte[] jpeg = {5, 6, 7};
        assertEquals("A browser and a notes app.", engine.analyze(jpeg, "Q"));
        assertEquals(settings.get("SCREEN_MODEL_ID"), gemini.models.get(0));
        assertEquals(0.2, gemini.temps.get(0), 0.0);
        assertArrayEquals(jpeg, gemini.images.get(0));
        assertEquals(engine.query("Q"), gemini.prompts.get(0));
    }

    @Test
    public void aTransientErrorIsRetriedOnceAnythingElseIsNot() {
        gemini.failures.add(new GroqClient.AiException("Gemini returned an error (503)."));
        assertEquals("A browser and a notes app.", engine.analyze(new byte[] {1}, ""));
        assertEquals(2, gemini.images.size());
        assertEquals(1, slept);

        gemini = new Fake();
        engine = new ScanEngine(gemini, prompts, settings, NO_SLEEP);
        gemini.failures.add(new GroqClient.AiException("Gemini returned an error (503)."));
        gemini.failures.add(new GroqClient.AiException("Gemini returned an error (503)."));
        try {
            engine.analyze(new byte[] {1}, "");
            assertTrue(false);
        } catch (GroqClient.AiException e) {
            assertEquals("AI request failed: Gemini returned an error (503).", e.getMessage());
        }
        assertEquals(2, gemini.images.size());

        gemini = new Fake();
        engine = new ScanEngine(gemini, prompts, settings, NO_SLEEP);
        gemini.failures.add(new GroqClient.AiException("Gemini refused the request (check the API key and model in Settings)."));
        try {
            engine.analyze(new byte[] {1}, "");
            assertTrue(false);
        } catch (GroqClient.AiException e) {
            assertEquals("Gemini rejected the API key. Check the Gemini key in the SETTINGS tab.", e.getMessage());
        }
        assertEquals(1, gemini.images.size());
    }

    @Test
    public void friendlyErrorsMatchTheDesktopSentences() {
        assertTrue(ScanEngine.friendly("Gemini says too many requests; wait a moment and try again.", "m")
                .startsWith("Free-tier rate limit hit"));
        assertTrue(ScanEngine.friendly("Gemini returned an error (404).", "gemini-x")
                .startsWith("Model 'gemini-x' was not found. Check the screen scan model in the SETTINGS tab."));
        assertEquals("AI request failed: boom", ScanEngine.friendly("boom", "m"));
    }

    @Test
    public void anEmptyAnswerIsAnErrorAndAMissingKeyMakesNoCall() {
        gemini.reply = "   ";
        try {
            engine.analyze(new byte[] {1}, "");
            assertTrue(false);
        } catch (GroqClient.AiException e) {
            assertEquals("The AI returned an empty answer (no reason given). Try again.", e.getMessage());
        }
        gemini = new Fake();
        gemini.available = false;
        engine = new ScanEngine(gemini, prompts, settings, NO_SLEEP);
        try {
            engine.analyze(new byte[] {1}, "");
            assertTrue(false);
        } catch (GroqClient.AiException e) {
            assertEquals(ScanEngine.MISSING_KEY, e.getMessage());
        }
        assertTrue(gemini.images.isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aScanKeepsTheTextAndRecordsTextOnlyNeverTheImage() {
        ScanSession s = new ScanSession(engine, settings, DIRECT, Redactor.NONE, records());
        assertFalse("no image chosen", s.start("q"));
        assertTrue(s.setImage(img()));
        assertTrue(s.start("What error?"));
        assertFalse(s.isRunning());
        assertEquals("A browser and a notes app.", s.text());
        assertEquals("", s.error());
        assertEquals(1920, s.meta().sentWidth);
        assertEquals(0.0, s.meta().kb, 0.05);
        Map<String, Object> scans = (Map<String, Object>) cloud.get("ksm/scans");
        assertEquals(1, scans.size());
        Map<String, Object> rec = (Map<String, Object>) scans.values().iterator().next();
        assertEquals("What error?", rec.get("question"));
        assertEquals("A browser and a notes app.", rec.get("answer"));
        assertEquals(Long.valueOf(1), rec.get("monitor"));
        assertEquals(settings.get("SCREEN_MODEL_ID"), rec.get("model"));
        assertEquals("d-1a2b3c4d", rec.get("device"));
        assertTrue(String.valueOf(rec.get("time")).endsWith("Z"));
        // text only: exactly these fields, no image bytes anywhere in the tree
        assertEquals(6, rec.size());
        assertFalse(String.valueOf(cloud.get("ksm")).contains("[B@"));
    }

    @Test
    public void aFailedScanShowsTheErrorAndWritesNothing() {
        gemini.failures.add(new GroqClient.AiException("Gemini returned an error (500)."));
        gemini.failures.add(new GroqClient.AiException("Gemini returned an error (500)."));
        ScanSession s = new ScanSession(engine, settings, DIRECT, Redactor.NONE, records());
        s.setImage(img());
        assertTrue(s.start(""));
        assertEquals("AI request failed: Gemini returned an error (500).", s.error());
        assertEquals("", s.text());
        assertNull(cloud.get("ksm/scans"));
        assertFalse(s.isRunning());
    }

    @Test
    public void oneScanAtATimeAndNoKeyMeansNoStart() {
        final List<Runnable> held = new ArrayList<>();
        ScanSession s = new ScanSession(engine, settings, new Executor() {
            @Override
            public void execute(Runnable r) {
                held.add(r);
            }
        }, Redactor.NONE, null);
        s.setImage(img());
        assertTrue(s.start(""));
        assertTrue(s.isRunning());
        assertEquals("asking AI", s.stage());
        assertFalse("already running", s.start(""));
        assertFalse("image locked while running", s.setImage(img()));
        held.get(0).run();
        assertFalse(s.isRunning());
        assertEquals("idle", s.stage());

        gemini.available = false;
        assertFalse(s.start(""));
    }
}
