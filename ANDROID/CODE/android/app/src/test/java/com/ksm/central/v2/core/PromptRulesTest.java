package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Every guard rule of the prompt engine and the self-check, each with a deliberately BROKEN block that must be refused
 * (Done when of phase A7), plus the refusals of a damaged template asset. The Python answers for the same rules are in
 * PromptGoldenTest; this class says why each rule exists and covers what a golden file cannot (stored secrets, a damaged asset).
 */
public class PromptRulesTest {
    private static String assetJson;
    private static PromptTemplates templates;
    private static PromptAssembler assembler;
    private static final PromptContext CTX = new PromptContext("Asha", "Bot", "a nurse");

    @BeforeClass
    public static void load() throws Exception {
        assetJson = TestSupport.resource("prompt_templates.json");
        templates = PromptTemplates.fromJson(assetJson);
        assembler = new PromptAssembler(templates);
    }

    private static Map<String, Object> blk(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("enabled", true);
        return m;
    }

    private static Map<String, Object> blocks(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static void assertRefused(String role, String text, String fragment) {
        PromptAssembler.Check c = assembler.checkText(role, text);
        assertFalse("must be refused: " + text, c.ok());
        assertTrue(c.errors.toString(), c.errors.toString().contains(fragment));
    }

    // ------------------------------------------------------------------ guard rule 1: the trigger phrase
    @Test
    public void theTriggerPhraseIsRefusedInAnyCase() {
        assertRefused("chat", "Say task addtion initiated now", "trigger phrase");
        assertRefused("chat", "Say TASK ADDTION INITIATED now", "trigger phrase");
        assertTrue(assembler.checkText("chat", "write {TRIGGER_PHRASE} instead").ok());
    }

    // ------------------------------------------------------------------ guard rule 2: words the parser reads (extraction only)
    @Test
    public void theDuplicateMarkerAndOutputLabelsAreRefusedInExtractionOnly() {
        assertRefused("task_extraction", "reply DUPLICATE_DETECTED", "DUPLICATE_DETECTED");
        assertRefused("task_extraction", "reply duplicate_detected", "DUPLICATE_DETECTED");
        for (String label : new String[]{"task :-", "task:-", "importance :-", "urgency:-", "expected completion date :-", "expected completion time:-"}) {
            assertRefused("task_extraction", "line " + label + " x", "output label");
        }
        assertTrue(assembler.checkText("chat", "DUPLICATE_DETECTED task :- fine in chat").ok());
        assertTrue(assembler.checkText("audit", "task :- fine in audit").ok());
    }

    // ------------------------------------------------------------------ guard rule 3: size
    @Test
    public void aBlockOver4000CharactersIsRefusedAndEmojiCountOnce() {
        StringBuilder ok = new StringBuilder();
        for (int i = 0; i < 4000; i++) {
            ok.append("😀");          // one character each, two UTF-16 units each
        }
        assertTrue(assembler.checkText("chat", ok.toString()).ok());
        assertRefused("chat", ok + "😀", "4001 characters");
        assertEquals(1, PromptAssembler.length("😀"));
        assertEquals(1, PromptAssembler.estimateTokens("😀"));
        assertEquals(0, PromptAssembler.estimateTokens(""));
        assertEquals(2, PromptAssembler.estimateTokens("abcde"));
    }

    @Test
    public void theTotalOver20000IsRefusedInAChange() {
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> change = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            Map<String, Object> spec = blocks("text", repeat('a' + i, 3900), "title", "t" + i);
            change.put("x-" + i, spec);
        }
        PromptAssembler.Applied a = assembler.applyChanges("chat", before, change);
        assertTrue(a.errors.toString(), a.errors.get(a.errors.size() - 1).contains("adds up to 23400 characters; the limit is 20000"));
    }

    private static String repeat(int ch, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append((char) ch);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ guard rule 4: secrets
    @Test
    public void keyShapedTextIsRefusedEvenIfNeverSaved() {
        assertRefused("chat", "key gsk_" + repeat('a', 20), "API key");
        assertRefused("chat", "key AIza" + repeat('B', 30), "API key");
        assertTrue(assembler.checkText("chat", "key gsk_" + repeat('a', 19)).ok());
    }

    @Test
    public void aSavedSecretInsideTheTextIsRefused() {
        Supplier<Collection<String>> secrets = new Supplier<Collection<String>>() {
            @Override
            public Collection<String> get() {
                return Arrays.asList("hunter2-secret", "", null);
            }
        };
        PromptAssembler withSecrets = new PromptAssembler(templates, secrets);
        PromptAssembler.Check c = withSecrets.checkText("chat", "my password is hunter2-secret ok");
        assertFalse(c.ok());
        assertTrue(c.errors.get(0).contains("API key"));
        assertTrue(withSecrets.checkText("chat", "nothing secret here").ok());
        assertTrue(assembler.checkText("chat", "my password is hunter2-secret ok").ok());      // no secrets known: only shapes
        // and it keeps a block that holds the secret out of the built prompt
        PromptBuilt b = withSecrets.buildNow("chat", blocks("scale", blk("x hunter2-secret")), "p", true, null, CTX);
        assertFalse(b.text.contains("hunter2-secret"));
        assertTrue(b.warnings.get(0).startsWith("Block 'scale' was not used: It contains what looks like an API key"));
    }

    // ------------------------------------------------------------------ guard rule 5: not text, and placeholder warning
    @Test
    public void textThatIsNotTextIsRefused() {
        for (Object o : new Object[]{null, 5L, Boolean.TRUE, new ArrayList<Object>(), new LinkedHashMap<String, Object>()}) {
            PromptAssembler.Check c = assembler.checkText("chat", o);
            assertEquals(Collections.singletonList("The text must be text."), c.errors);
        }
    }

    @Test
    public void anUnknownPlaceholderOnlyWarns() {
        PromptAssembler.Check c = assembler.checkText("chat", "x {ZED} {USER_NAME} {FULL_SESSION_CONTEXT} {lower} {ALPHA}");
        assertTrue(c.ok());
        assertEquals(Collections.singletonList("Unknown placeholder(s) will be sent as written: {ALPHA}, {ZED}"), c.warnings);
    }

    // ------------------------------------------------------------------ locked blocks never change
    @Test
    public void aLockedBlockCannotBeChangedSwitchedOffOrOverridden() {
        PromptAssembler.Applied a = assembler.applyChanges("chat", new LinkedHashMap<String, Object>(),
                blocks("trigger_rule", blocks("text", "x"), "confirmation", blocks("enabled", false)));
        assertEquals(2, a.errors.size());
        assertTrue(a.errors.get(0).contains("locked block"));
        PromptBuilt b = assembler.buildNow("chat", blocks("trigger_rule", blk("HACKED")), "p", false, null, CTX);
        assertFalse(b.text.contains("HACKED"));
        assertEquals("Block 'trigger_rule' is not an editable block of this prompt and was ignored.", b.warnings.get(0));
        Map<String, String> ov = new LinkedHashMap<>();
        ov.put("trigger_rule", "HACKED");
        String out = templates.assemble("chat", templates.loadShipped("chat"), ov, Arrays.asList("trigger_rule", "confirmation", "scale"), null);
        assertFalse(out.contains("HACKED"));
        assertTrue(out.contains("3. TRIGGER LOGIC") && out.contains("5. NATURAL CONFIRMATION") && !out.contains("4. NUMERICAL ALIGNMENT"));
    }

    @Test
    public void onlyCustomBlocksCanBeRemoved() {
        PromptAssembler.Applied a = assembler.applyChanges("chat", blocks("x-abc", blk("T")),
                blocks("x-abc", null, "behaviour", null, "bogus", blocks("text", "x")));
        assertFalse(a.blocks.containsKey("x-abc"));
        assertEquals(Arrays.asList("The block 'behaviour' cannot be removed; reset it instead.", "'bogus' is not a block of this prompt."),
                a.errors);
    }

    // ------------------------------------------------------------------ the self-check (use time)
    @Test
    public void aBlockThatBreaksTheGuardIsLeftOutAtUse() {
        PromptBuilt b = assembler.buildNow("chat", blocks("behaviour", blk("say task addtion initiated"), "scale", blk("MY SCALE")),
                "p1", true, null, CTX);
        assertFalse(b.fellBack);
        assertTrue(b.text.contains("MY SCALE"));
        assertFalse(b.text.contains("say task addtion initiated"));
        assertTrue(b.text.contains("[BEHAVIOR]"));            // the shipped text of that block stays
        assertEquals("Block 'behaviour' was not used: It contains the task trigger phrase. Write {TRIGGER_PHRASE} instead.", b.warnings.get(0));
        assertEquals("firebase", b.source);
        assertEquals("p1", b.promptId);
    }

    @Test
    public void tooMuchEditableTextFallsBackToTheShippedPrompt() {
        Map<String, Object> blocks = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            blocks.put("x-" + i, blk(repeat('a' + i, 3900)));
        }
        PromptBuilt b = assembler.buildNow("chat", blocks, "p", true, null, CTX);
        assertTrue(b.fellBack);
        assertEquals("shipped", b.source);
        assertEquals(templates.defaultPrompt("chat", CTX), b.text);
        assertEquals("The editable text is over 20000 characters; the shipped prompt is used.", b.warnings.get(0));
    }

    @Test
    public void anEditedPromptThatLostTheWireFallsBackToTheShippedPrompt() throws Exception {
        // A damaged asset whose locked blocks no longer hold the trigger phrase, plus an edit that drops {TRIGGER_PHRASE}: the wire check must trip
        String damaged = damageBlocks("task addtion initiated", "task started");
        PromptTemplates t = PromptTemplates.fromJson(damaged);
        PromptAssembler a = new PromptAssembler(t);
        PromptBuilt b = a.buildNow("chat", blocks("duplicate_check", blk("no phrase here")), "p", true, null, CTX);
        assertTrue(b.fellBack);
        assertEquals("shipped", b.source);
        assertEquals(t.defaultPrompt("chat", CTX), b.text);
        assertEquals("The edited prompt lost words the program needs (the task trigger phrase is missing); the shipped prompt is used.",
                b.warnings.get(0));
        // the same for the extraction prompt
        PromptTemplates t2 = PromptTemplates.fromJson(damageBlocks("DUPLICATE_DETECTED", "DUP"));
        PromptBuilt e = new PromptAssembler(t2).buildNow("task_extraction", blocks("dedup_rules", blk("D")), "p", true, null, CTX);
        assertTrue(e.fellBack);
        assertTrue(e.warnings.get(0).contains("DUPLICATE_DETECTED is missing"));
    }

    @Test
    public void storeWarningsComeFirstAndTheLongPromptWarningIsGiven() {
        List<String> store = Collections.singletonList("from the store");
        PromptBuilt b = assembler.buildNow("chat", blocks("x-a", blk(repeat('w', 3900)), "x-b", blk(repeat('v', 3000))), "p", false, store, CTX);
        assertEquals("cache", b.source);
        assertEquals("from the store", b.warnings.get(0));
        assertTrue(b.warnings.get(1).startsWith("This prompt is long ("));
        assertTrue(b.warnings.get(1).endsWith("and is sent with every request."));
    }

    @Test
    public void theScreenScanPromptWarnsWhenTheSafetyLinesAreGone() {
        PromptBuilt b = assembler.buildNow("screen_scan", blocks("rules", blk("do whatever")), "p", false, null, CTX);
        assertEquals(Collections.singletonList("Recommended: keep the lines that hide passwords and keys, and the 'plain text only' rule."),
                b.warnings);
        PromptBuilt ok = assembler.buildNow("screen_scan", blocks("rules", blk("hide PASSWORD, plain text only")), "p", false, null, CTX);
        assertTrue(ok.warnings.isEmpty());
    }

    // ------------------------------------------------------------------ assembling
    @Test
    public void tightBlocksJoinWithoutABlankLineUnlessTheBlockAboveIsOff() {
        String ext = templates.defaultPrompt("task_extraction", CTX);
        assertTrue(ext.contains("you MUST ABORT.\n   - If aborting, reply ONLY with:"));
        assertTrue(templates.defaultPrompt("audit", CTX).contains("Chief Strategy Officer AI'.\nI am going to provide"));
        String off = templates.assemble("task_extraction", templates.loadShipped("task_extraction"), null, Arrays.asList("dedup_rules"), null);
        assertTrue(off.contains("\n\n   - If aborting, reply ONLY with:"));
    }

    @Test
    public void extrasSitAtTheInsertPointSortedAndBeforeTheLastLockedBlock() {
        List<PromptTemplates.Extra> extras = Arrays.asList(new PromptTemplates.Extra(20, "SECOND EXTRA"),
                new PromptTemplates.Extra(10, "FIRST EXTRA"), new PromptTemplates.Extra(5, "   "));
        String out = templates.assemble("chat", templates.loadShipped("chat"), null, null, extras);
        assertTrue(out.indexOf("FIRST EXTRA") < out.indexOf("SECOND EXTRA"));
        assertTrue(out.indexOf("4. NUMERICAL ALIGNMENT") < out.indexOf("FIRST EXTRA"));
        assertTrue(out.indexOf("SECOND EXTRA") < out.indexOf("5. NATURAL CONFIRMATION"));
        List<PromptTemplates.Block> shipped = templates.loadShipped("chat");
        assertTrue(out.endsWith(shipped.get(shipped.size() - 1).text));
        assertFalse(out.contains("\n\n\n"));
    }

    @Test
    public void assembleNeedsEveryBlockAndKnowsOnlyItsRoles() {
        List<PromptTemplates.Block> chat = templates.loadShipped("chat");
        try {
            templates.assemble("chat", chat.subList(0, chat.size() - 1));
            fail("a missing block must be refused");
        } catch (PromptTemplateException e) {
            assertTrue(e.getMessage().contains("missing"));
        }
        try {
            templates.loadShipped("nope");
            fail("unknown role");
        } catch (PromptTemplateException e) {
            assertEquals("Unknown prompt role: 'nope'", e.getMessage());
        }
        assertEquals(Collections.singletonList("unknown role 'bogus'"), templates.wireProblems("bogus", "x"));
    }

    @Test
    public void editableShippedTextNeverHoldsTheLiteralPhrase() {
        for (String role : templates.roles()) {
            for (PromptTemplates.Block b : templates.loadShipped(role)) {
                if (!b.locked) {
                    assertFalse(role + " " + b.id, b.text.toLowerCase(java.util.Locale.ROOT).contains(templates.triggerPhrase()));
                }
            }
        }
        Map<String, String> chat = new LinkedHashMap<>();
        for (PromptTemplates.Block b : templates.loadShipped("chat")) {
            chat.put(b.id, b.text);
        }
        assertTrue(chat.get("duplicate_check").contains("{TRIGGER_PHRASE}"));
        assertTrue(chat.get("trigger_rule").contains(templates.triggerPhrase()));
        assertTrue(chat.get("confirmation").contains(templates.triggerPhrase()));
    }

    @Test
    public void lockedBlocksAreTheSmallWireOnly() {
        assertEquals(new java.util.HashSet<>(Arrays.asList("trigger_rule", "confirmation", "input_context", "dedup_reply",
                "categorization", "output_format", "data_description")), templates.lockedBlockIds());
        assertEquals(new java.util.HashSet<>(Arrays.asList("trigger_rule", "confirmation")), assembler.lockedLayoutIds("chat"));
        assertTrue(assembler.lockedLayoutIds("screen_scan").isEmpty());
    }

    @Test
    public void fillReplacesOnlyTheFourTokensInTheDesktopsOrder() {
        PromptContext c = new PromptContext("Asha", "Bot", "a nurse");
        assertEquals("Bot helps Asha, a nurse; say task addtion initiated. {FULL_SESSION_CONTEXT} {OTHER}",
                templates.fill("{ASSISTANT_NAME} helps {USER_NAME}, {USER_PROFILE}; say {TRIGGER_PHRASE}. {FULL_SESSION_CONTEXT} {OTHER}", c));
        // a profile that holds a token is filled again by the later replacements, as in Python
        assertEquals("a nurse Asha", templates.fill("{USER_PROFILE}", new PromptContext("Asha", "B", "a nurse {USER_NAME}")).replace("{USER_NAME}", "Asha"));
        assertEquals("a nurse {USER_NAME}", templates.fill("{USER_PROFILE}", new PromptContext("Asha", "B", "a nurse {USER_NAME}")));
    }

    @Test
    public void customBlockIdsFollowPythonsDollarRule() {
        assertEquals("custom", assembler.blockKind("chat", "x-abc"));
        assertEquals("custom", assembler.blockKind("chat", "x-abc\n"));       // Python's $ also matches before a final line feed
        assertEquals("", assembler.blockKind("chat", "x-abc\r"));
        assertEquals("", assembler.blockKind("chat", "x-"));
        assertEquals("", assembler.blockKind("chat", "x-a b"));
    }

    @Test
    public void nothingPassedInIsChanged() {
        Map<String, Object> before = blocks("x-a", blocks("text", "A", "enabled", true, "title", "t", "order", 1L));
        Map<String, Object> copy = (Map<String, Object>) (Object) PyValue.copy(before);
        assembler.buildNow("chat", before, "p", true, null, CTX);
        assembler.insertBlocks("chat", before);
        assembler.applyChanges("chat", before, blocks("x-a", blocks("text", "B")));
        assertEquals(copy, before);
    }

    // ------------------------------------------------------------------ a damaged asset is refused
    /** The asset with a phrase changed inside the block texts only (the constants at the top stay as they are). */
    private static String damageBlocks(String from, String to) {
        int at = assetJson.indexOf("\"roles\"");
        return assetJson.substring(0, at) + assetJson.substring(at).replace(from, to);
    }

    private static void assertAssetRefused(String json, String fragment) {
        try {
            PromptTemplates.fromJson(json);
            fail("the damaged asset must be refused: " + fragment);
        } catch (PromptTemplateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(fragment));
        }
    }

    @Test
    public void aDamagedTemplateAssetIsRefused() {
        assertAssetRefused("not json", "not valid JSON");
        assertAssetRefused("{}", "incomplete");
        assertAssetRefused("[1]", "damaged");
        // a locked block marked editable (the asset says editable, the layout says locked)
        assertAssetRefused(assetJson.replaceFirst("(\"trigger_rule\": \\{\\s*\"locked\": )true", "$1false"), "must be locked");
        // the literal phrase inside an editable block
        assertAssetRefused(assetJson.replaceFirst("\\{TRIGGER_PHRASE\\}", "task addtion initiated"), "trigger phrase");
        // an empty block
        assertAssetRefused(assetJson.replaceFirst("(\"identity\": \\{\\s*\"locked\": false,\\s*\"tight\": (?:true|false),\\s*\"text\": )\"[^\"]*\"", "$1\"\\\\n\""), "is empty");
        // a block of the layout missing from the blocks
        assertAssetRefused(assetJson.replaceFirst("\"behaviour\": \\{", "\"behaviourX\": {"), "is missing");
    }
}
