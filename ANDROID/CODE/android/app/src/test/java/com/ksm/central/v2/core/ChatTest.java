package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/** Phase A9: the task parser and the chat messages equal the real Python answers (chat_cases.json); the chat -> task pipeline and the busy guard. */
public class ChatTest {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-07T10:00:00Z"), ZoneOffset.UTC);
    private static final String GOOD = "task :- Finish maths assignment\nimportance :- 3\nurgency :- 2\ncurrent data :- 2026-10-26\n"
            + "current time :- 09:00:00\nexpected completion date :- 2026-10-30\nexpected completion time :- 18:00:00\n"
            + "reasoning :- Academic and due this week.";
    private static PromptTemplates templates;
    private static PromptAssembler assembler;
    private static JSONObject golden;
    private static String trigger;

    private SettingsRepository settings;
    private PromptStore prompts;
    private FakeGroq groq;
    private ChatEngine engine;

    @BeforeClass
    public static void load() throws Exception {
        templates = PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json"));
        assembler = new PromptAssembler(templates);
        golden = TestSupport.json("chat_cases.json");
        trigger = golden.getString("trigger_phrase");
    }

    /** Replies from a script; records what was sent; can wait on a gate. */
    static final class FakeGroq implements GroqClient {
        final LinkedList<String> replies = new LinkedList<>();
        final List<List<Message>> sent = new ArrayList<>();
        final List<Double> temps = new ArrayList<>();
        boolean available = true;
        RuntimeException fail;
        Runnable beforeReply;

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public String complete(String model, List<Message> messages, Double temperature) {
            sent.add(messages);
            temps.add(temperature);
            if (beforeReply != null) {
                beforeReply.run();
            }
            if (fail != null) {
                throw fail;
            }
            return replies.removeFirst();
        }
    }

    private static final Executor DIRECT = new Executor() {
        @Override
        public void execute(Runnable r) {
            r.run();
        }
    };

    @Before
    public void setUp() {
        settings = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), CLOCK);
        prompts = new PromptStore(assembler, null, CLOCK);
        groq = new FakeGroq();
        engine = new ChatEngine(groq, prompts, settings);
    }

    // ------------------------------------------------------------------ golden: the same answers as Python
    @Test
    public void parserEqualsPythonOnEveryCase() throws Exception {
        JSONArray cases = golden.getJSONArray("parse");
        assertTrue(cases.length() >= 20);
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            JSONArray want = c.getJSONArray("tasks");
            List<ParsedTask> got = TaskParser.parse(c.getString("input"));
            assertEquals("case " + i + ": " + c.getString("input"), want.length(), got.size());
            for (int k = 0; k < want.length(); k++) {
                JSONObject w = want.getJSONObject(k);
                ParsedTask g = got.get(k);
                assertEquals("title " + i, w.getString("title"), g.title);
                assertEquals("importance " + i, w.getInt("importance"), g.importance);
                assertEquals("urgency " + i, w.getInt("urgency"), g.urgency);
                assertEquals("expected_at " + i, w.getString("expected_at"), g.expectedAt);
                assertEquals("reasoning " + i, w.getString("reasoning"), g.reasoning);
            }
        }
    }

    @Test
    public void chatMessagesEqualPython() throws Exception {
        settings.set("USER_NAME", "Asha");
        settings.set("ASSISTANT_NAME", "Bot");
        settings.set("USER_PROFILE", "a nurse");
        JSONArray cases = golden.getJSONArray("chat");
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            List<String> hist = new ArrayList<>();
            for (int k = 0; k < c.getJSONArray("history").length(); k++) {
                hist.add(c.getJSONArray("history").getString(k));
            }
            groq.replies.add("ok");
            engine.chat(hist, c.getString("matrix"));
            List<GroqClient.Message> sent = groq.sent.get(groq.sent.size() - 1);
            JSONArray want = c.getJSONArray("messages");
            assertEquals(want.length(), sent.size());
            for (int k = 0; k < sent.size(); k++) {
                assertEquals(want.getJSONObject(k).getString("role"), sent.get(k).role);
                assertEquals("chat case " + i + " message " + k, want.getJSONObject(k).getString("content"), sent.get(k).content);
            }
            assertNull("the chat pass uses the model's default temperature", groq.temps.get(groq.temps.size() - 1));
            assertFalse(c.getBoolean("has_temperature"));
            assertEquals(c.getString("model"), settings.get("GROQ_MODEL_ID"));
        }
    }

    @Test
    public void triggerAnswersEqualPython() throws Exception {
        JSONArray cases = golden.getJSONArray("triggers");
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            assertEquals(c.getString("reply"), c.getBoolean("trigger"), engine.replyContainsTrigger(c.getString("reply")));
        }
    }

    @Test
    public void triggerIsFoundEvenWithOddSpaces() {
        assertTrue(engine.replyContainsTrigger("ok. task\u00a0addtion\u00a0initiated."));
        assertTrue(engine.replyContainsTrigger("**Task\u202faddtion  initiated**"));
        assertTrue(engine.replyContainsTrigger("task addtion\ninitiated"));
        assertFalse(engine.replyContainsTrigger("task addition initiated"));      // the correctly spelled phrase is NOT the trigger
        assertFalse(engine.replyContainsTrigger("nothing to add"));
    }

    @Test
    public void extractionPayloadHasTheLiveInfoTheMatrixAndTheContextAtLowTemperature() {
        groq.replies.add("x");
        engine.validateAndExtract("User: x", "", java.time.LocalDateTime.of(2026, 11, 7, 15, 30, 5));
        String p = groq.sent.get(0).get(0).content;
        assertEquals("user", groq.sent.get(0).get(0).role);
        assertTrue(p.contains("[LIVE SYSTEM INFO]\ncurrent date :- 2026-11-07\ncurrent time :- 15:30:05\n"));
        assertTrue(p.contains("[EXISTING MATRIX TASKS]\nNo tasks in matrix.\n"));
        assertTrue(p.endsWith("{FULL_SESSION_CONTEXT: \"User: x\"}\n"));
        assertEquals(Double.valueOf(0.1), groq.temps.get(0));
    }

    // ------------------------------------------------------------------ the pipeline
    private static final class Phone {
        final RulesCloud cloud = new RulesCloud(TestClock.ms(TestClock.START));
        final TaskStoreCore store = new TaskStoreCore(INDIA);
        final TaskOps ops = new TaskOps(cloud, null, null, TestClock.ms(TestClock.START), null);
        final TaskService service = new TaskService(store, ops, INDIA);

        Phone() {
            store.onSchema(2L);
            store.onTree(null);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> tasks() {
            Object ksm = cloud.tree.get("ksm");
            Object t = ksm == null ? null : ((Map<String, Object>) ksm).get("tasks");
            return t == null ? new java.util.LinkedHashMap<String, Object>() : (Map<String, Object>) t;
        }
    }

    private ChatSession session(Phone p, Executor ex) {
        return new ChatSession(engine, p.service, new java.util.function.Supplier<String>() {
            @Override
            public String get() {
                return "[]";
            }
        }, settings, ex, CLOCK, INDIA, Redactor.NONE);
    }

    private static List<String> texts(ChatSession s) {
        List<String> out = new ArrayList<>();
        for (Map<String, String> m : s.messagesFrom(0)) {
            out.add(m.get("text"));
        }
        return out;
    }

    @Test
    public void chatTriggerExtractAddsTwoTasksWithTheAutoLine() {
        Phone p = new Phone();
        ChatSession s = session(p, DIRECT);
        groq.replies.add("Sounds good! " + trigger);
        groq.replies.add(GOOD + "\n\n" + GOOD.replace("maths assignment", "lab record"));
        assertTrue(s.send("I need to finish my maths assignment and lab record"));
        assertFalse(s.isBusy());
        assertEquals(2, p.tasks().size());
        List<String> t = texts(s);
        assertTrue(t.toString(), t.contains("SUCCESS: 'Finish maths assignment' added to matrix."));
        assertTrue(t.contains("SUCCESS: 'Finish lab record' added to matrix."));
        assertTrue(t.contains("Running strategic validation..."));
        assertTrue(t.contains("You: I need to finish my maths assignment and lab record"));
        assertTrue(t.contains(settings.get("ASSISTANT_NAME") + ": Sounds good! " + trigger));
        assertTrue(Json.stringify(p.tasks()).contains("[AUTO] Created."));
    }

    @Test
    public void aReplyWithoutTheTriggerAddsNothing() {
        Phone p = new Phone();
        ChatSession s = session(p, DIRECT);
        groq.replies.add("just chatting");
        s.send("hello");
        assertEquals(0, p.tasks().size());
        assertEquals(1, groq.sent.size());
    }

    @Test
    public void duplicateDetectedAddsNothing() {
        Phone p = new Phone();
        ChatSession s = session(p, DIRECT);
        groq.replies.add(trigger);
        groq.replies.add("DUPLICATE_DETECTED: This goal is already in your matrix.");
        s.send("again");
        assertEquals(0, p.tasks().size());
    }

    @Test
    public void oneBadTaskDoesNotBlockTheRest() {
        Phone p = new Phone();
        ChatSession s = session(p, DIRECT);
        groq.replies.add("ok " + trigger);
        groq.replies.add(GOOD.replace("Finish maths assignment", "   ") + "\n\n" + GOOD.replace("maths assignment", "lab record"));
        s.send("two tasks please");
        assertEquals(1, p.tasks().size());
        assertTrue(Json.stringify(p.tasks()).contains("Finish lab record"));
    }

    @Test
    public void taskThatTheServiceRefusesIsReportedAndTheRestGoOn() {
        Phone p = new Phone();
        p.store.onSchema(1L);                                // not on layout 2: nothing can be added
        ChatSession s = session(p, DIRECT);
        groq.replies.add("ok " + trigger);
        groq.replies.add(GOOD);
        s.send("add it");
        boolean found = false;
        for (String t : texts(s)) {
            found |= t.startsWith("Could not add 'Finish maths assignment': ");
        }
        assertTrue(texts(s).toString(), found);
    }

    @Test
    public void anAiFailureShowsAnErrorAndFreesTheChat() {
        Phone p = new Phone();
        ChatSession s = session(p, DIRECT);
        groq.fail = new GroqClient.AiException("Groq refused the API key (check it in Settings).");
        s.send("hi");
        assertTrue(texts(s).contains("AI error: Groq refused the API key (check it in Settings)."));
        assertFalse(s.isBusy());
        groq.fail = null;
        groq.replies.add("fine");
        assertTrue(s.send("again"));
    }

    @Test
    public void errorTextHasSecretsRemoved() {
        Phone p = new Phone();
        ChatSession s = new ChatSession(engine, p.service, new java.util.function.Supplier<String>() {
            public String get() {
                return "[]";
            }
        }, settings, DIRECT, CLOCK, INDIA, new Redactor() {
            public String redact(String text) {
                return text.replace("SECRETKEY123", "***");
            }
        });
        groq.fail = new GroqClient.AiException("bad SECRETKEY123");
        s.send("hi");
        assertTrue(texts(s).contains("AI error: bad ***"));
    }

    // ------------------------------------------------------------------ busy guard, history, availability
    @Test
    public void aSecondMessageWhileBusyIsRefusedAndNothingRunsConcurrently() {
        Phone p = new Phone();
        final List<Runnable> queued = new ArrayList<>();
        ChatSession s = session(p, new Executor() {
            public void execute(Runnable r) {
                queued.add(r);
            }
        });
        groq.replies.add("one");
        assertTrue(s.send("first"));
        assertTrue(s.isBusy());
        assertFalse(s.send("second"));
        assertEquals(1, queued.size());
        queued.get(0).run();
        assertFalse(s.isBusy());
        assertEquals(1, groq.sent.size());
        groq.replies.add("two");
        assertTrue(s.send("third"));
    }

    @Test
    public void blankTextOrNoKeyIsRefused() {
        Phone p = new Phone();
        ChatSession s = session(p, DIRECT);
        assertFalse(s.send("   "));
        assertFalse(s.send(null));
        groq.available = false;
        assertFalse(s.send("hi"));
        assertEquals(0, s.count());
        assertFalse(s.isBusy());
    }

    @Test
    public void historyKeepsTheNewestSixtyLinesAndClearStartsFresh() {
        Phone p = new Phone();
        ChatSession s = session(p, DIRECT);
        for (int i = 0; i < 40; i++) {
            groq.replies.add("r" + i);
            s.send("m" + i);
        }
        String user = groq.sent.get(39).get(1).content;
        String[] lines = user.substring("Full Conversation History:\n".length()).split("\n");
        assertEquals(ChatSession.HISTORY_LIMIT, lines.length);
        assertEquals("User: m39", lines[lines.length - 1]);
        s.clear();
        groq.replies.add("x");
        s.send("new");
        assertEquals("Full Conversation History:\nUser: new", groq.sent.get(40).get(1).content);
        assertTrue(texts(s).contains("Context cleared: starting a fresh session."));
    }

    // ------------------------------------------------------------------ matrix JSON
    @Test
    public void matrixJsonEqualsPythonJsonDumpsWithIndent2() {
        assertEquals("[]", MatrixJson.of(new ArrayList<MatrixCard>(), INDIA));
        List<MatrixCard> cards = new ArrayList<>();
        cards.add(new MatrixCard("101", "Caf\u00e9 \"x\"", 3, 2, "2026-11-03T10:00:00Z", "2026-11-10T12:30:00Z", "", Arrays.asList("[MANUAL] Created."), "", false, false, false));
        cards.add(new MatrixCard("102", "b", 1, 1, "2026-11-03T10:00:00Z", "2026-11-10T12:30:00Z", "", new ArrayList<String>(), "", false, false, false));
        String want = "[\n"
            + "  {\n"
            + "    \"id\": \"101\",\n"
            + "    \"title\": \"Caf\\u00e9 \\\"x\\\"\",\n"
            + "    \"imp\": 3,\n"
            + "    \"urg\": 2,\n"
            + "    \"created_at\": \"2026-11-03 15:30:00\",\n"
            + "    \"expected_at\": \"2026-11-10 18:00:00\",\n"
            + "    \"history\": [\n"
            + "      \"[MANUAL] Created.\"\n"
            + "    ]\n"
            + "  },\n"
            + "  {\n"
            + "    \"id\": \"102\",\n"
            + "    \"title\": \"b\",\n"
            + "    \"imp\": 1,\n"
            + "    \"urg\": 1,\n"
            + "    \"created_at\": \"2026-11-03 15:30:00\",\n"
            + "    \"expected_at\": \"2026-11-10 18:00:00\",\n"
            + "    \"history\": []\n"
            + "  }\n"
            + "]";
        assertEquals(want, MatrixJson.of(cards, INDIA));
    }
}
