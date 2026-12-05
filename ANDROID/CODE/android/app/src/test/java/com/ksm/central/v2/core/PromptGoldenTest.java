package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The prompt engine against the REAL Python code. Everything expected here was produced by {@code tools/make_prompt_fixtures.py}
 * from the desktop's prompt_templates.py and prompt_store.py: the four default prompts byte for byte ({@code prompts/golden_*.txt}),
 * and {@code prompt_cases.json} (assemble, fill, wire, guard rules, block kinds, apply_changes, build_now, insert blocks).
 */
public class PromptGoldenTest {
    private static PromptTemplates templates;
    private static PromptAssembler assembler;
    private static Map<String, Object> cases;

    @BeforeClass
    @SuppressWarnings("unchecked")
    public static void load() throws Exception {
        templates = PromptTemplates.fromJson(TestSupport.resource("prompt_templates.json"));
        assembler = new PromptAssembler(templates);
        cases = (Map<String, Object>) Json.parse(TestSupport.resource("prompt_cases.json"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(String key) {
        return (List<Map<String, Object>>) cases.get(key);
    }

    @SuppressWarnings("unchecked")
    private static PromptContext ctx(Object o) {
        Map<String, Object> m = (Map<String, Object>) o;
        return new PromptContext((String) m.get("user_name"), (String) m.get("assistant_name"), (String) m.get("user_profile"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    // ---------------------------------------------------------------------------------------- the four default prompts

    private void defaultPromptIsByteForByte(String role) throws Exception {
        String golden = TestSupport.resource("prompts/golden_" + role + ".txt");
        assertTrue("the golden file is not empty", golden.length() > 300);
        PromptContext c = ctx(cases.get("default_context"));
        assertEquals(role, golden, templates.defaultPrompt(role, c));
        PromptBuilt built = assembler.shippedBuilt(role, c);
        assertEquals(role, golden, built.text);
        assertEquals("shipped", built.source);
        assertTrue(built.warnings.isEmpty());
        // and through the full build path with nothing edited
        assertEquals(role, golden, assembler.buildNow(role, null, "x", true, null, c).text);
        assertEquals(role, golden, assembler.buildNow(role, new LinkedHashMap<String, Object>(), "x", true, null, c).text);
    }

    @Test
    public void chatDefaultPromptEqualsPython() throws Exception {
        defaultPromptIsByteForByte("chat");
    }

    @Test
    public void taskExtractionDefaultPromptEqualsPython() throws Exception {
        defaultPromptIsByteForByte("task_extraction");
    }

    @Test
    public void auditDefaultPromptEqualsPython() throws Exception {
        defaultPromptIsByteForByte("audit");
    }

    @Test
    public void screenScanDefaultPromptEqualsPython() throws Exception {
        defaultPromptIsByteForByte("screen_scan");
    }

    @Test
    public void everyDefaultKeepsTheWireAndHasNoLeftoverPlaceholder() throws Exception {
        PromptContext c = ctx(cases.get("default_context"));
        for (String role : templates.roles()) {
            String text = templates.defaultPrompt(role, c);
            assertEquals(role, Collections.emptyList(), templates.wireProblems(role, text));
            assertTrue(role, !text.contains("{USER_NAME}") && !text.contains("{ASSISTANT_NAME}") && !text.contains("{TRIGGER_PHRASE}"));
        }
    }

    @Test
    public void theTemplatesHaveTheDesktopsRolesAndLockedBlocks() {
        assertEquals(java.util.Arrays.asList("chat", "task_extraction", "audit", "screen_scan"), templates.roles());
        assertEquals("task addtion initiated", templates.triggerPhrase());       // misspelled on purpose
        assertEquals(new java.util.HashSet<Object>(cases.get("locked_block_ids") instanceof List ? (List<?>) cases.get("locked_block_ids") : null),
                new java.util.HashSet<Object>(templates.lockedBlockIds()));
        assertEquals(1, templates.templateVersion());
    }

    // ---------------------------------------------------------------------------------------- pieces

    @Test
    @SuppressWarnings("unchecked")
    public void assembleAndFillGiveWhatPythonGives() {
        List<Map<String, Object>> all = list("assemble");
        assertTrue(all.size() >= 100);
        for (Map<String, Object> c : all) {
            String role = (String) c.get("role");
            Map<String, String> overrides = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : map(c.get("overrides")).entrySet()) {
                overrides.put(e.getKey(), (String) e.getValue());
            }
            List<PromptTemplates.Extra> extras = new ArrayList<>();
            for (Object o : (List<Object>) c.get("extras")) {
                List<Object> pair = (List<Object>) o;
                extras.add(new PromptTemplates.Extra(((Number) pair.get(0)).doubleValue(), (String) pair.get(1)));
            }
            List<String> disabled = new ArrayList<>();
            for (Object o : (List<Object>) c.get("disabled")) {
                disabled.add((String) o);
            }
            String got = templates.fill(templates.assemble(role, templates.loadShipped(role), overrides, disabled, extras), ctx(c.get("ctx")));
            assertEquals(role + " " + c.get("overrides") + c.get("disabled") + c.get("extras"), c.get("expected"), got);
        }
    }

    @Test
    public void fillGivesWhatPythonGives() {
        for (Map<String, Object> c : list("fill")) {
            assertEquals((String) c.get("text"), c.get("expected"), templates.fill((String) c.get("text"), ctx(c.get("ctx"))));
        }
    }

    @Test
    public void wireProblemsGiveWhatPythonGives() {
        for (Map<String, Object> c : list("wire")) {
            assertEquals(c.get("role") + ": " + c.get("text"), c.get("expected"),
                    templates.wireProblems((String) c.get("role"), (String) c.get("text")));
        }
    }

    @Test
    public void guardRulesGiveWhatPythonGives() {
        List<Map<String, Object>> all = list("check_text");
        assertTrue(all.size() >= 30);
        for (Map<String, Object> c : all) {
            PromptAssembler.Check got = assembler.checkText((String) c.get("role"), c.get("text"));
            String label = c.get("role") + ": " + String.valueOf(c.get("text")).substring(0, Math.min(40, String.valueOf(c.get("text")).length()));
            assertEquals(label, c.get("errors"), got.errors);
            assertEquals(label, c.get("warnings"), got.warnings);
        }
    }

    @Test
    public void tokenEstimateGivesWhatPythonGives() {
        for (Map<String, Object> c : list("estimate_tokens")) {
            assertEquals(((Number) c.get("expected")).intValue(), PromptAssembler.estimateTokens((String) c.get("text")));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void blockKindsAndLayoutIdsGiveWhatPythonGives() {
        for (Map<String, Object> c : list("block_kind")) {
            assertEquals(c.get("role") + " " + c.get("id"), c.get("expected"), assembler.blockKind((String) c.get("role"), (String) c.get("id")));
        }
        Map<String, Object> ids = map(cases.get("layout_ids"));
        for (String role : templates.roles()) {
            Map<String, Object> want = map(ids.get(role));
            assertEquals(role, want.get("all"), assembler.layoutIds(role));
            assertEquals(role, want.get("editable"), assembler.editableLayoutIds(role));
            assertEquals(role, want.get("locked"), new ArrayList<>(new java.util.TreeSet<>(assembler.lockedLayoutIds(role))));
        }
    }

    @Test
    public void applyChangesGivesWhatPythonGives() {
        List<Map<String, Object>> all = list("apply_changes");
        assertTrue(all.size() >= 25);
        for (Map<String, Object> c : all) {
            Map<String, Object> blocksBefore = map(PyValue.copy(c.get("blocks")));
            Map<String, Object> changesBefore = map(PyValue.copy(c.get("changes")));
            PromptAssembler.Applied got = assembler.applyChanges((String) c.get("role"), map(c.get("blocks")), map(c.get("changes")));
            Map<String, Object> want = map(c.get("expected"));
            String label = String.valueOf(c.get("name"));
            assertEquals(label + " errors", want.get("errors"), got.errors);
            assertEquals(label + " warnings", want.get("warnings"), got.warnings);
            assertEquals(label + " blocks", want.get("blocks"), got.blocks);
            assertEquals(label + ": the input blocks were changed", blocksBefore, c.get("blocks"));
            assertEquals(label + ": the changes were changed", changesBefore, c.get("changes"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void buildNowGivesWhatPythonGives() {
        List<Map<String, Object>> all = list("build_now");
        assertTrue(all.size() >= 50);
        boolean sawFallback = false;
        for (Map<String, Object> c : all) {
            Map<String, Object> node = (Map<String, Object>) c.get("node");
            Map<String, Object> blocks = node == null ? null : map(node.get("blocks"));
            Map<String, Object> before = blocks == null ? null : map(PyValue.copy(blocks));
            List<String> sw = new ArrayList<>();
            for (Object o : (List<Object>) c.get("store_warnings")) {
                sw.add((String) o);
            }
            PromptBuilt got = assembler.buildNow((String) c.get("role"), blocks, (String) c.get("prompt_id"),
                    Boolean.TRUE.equals(c.get("from_cloud")), sw, ctx(c.get("ctx")));
            assertEquals(String.valueOf(c.get("name")), c.get("expected"), got.asMap());
            assertEquals(String.valueOf(c.get("name")) + ": the blocks were changed", before, blocks);
            sawFallback |= got.fellBack;
        }
        assertTrue("the cases include a self-check fallback", sawFallback);
    }

    @Test
    public void insertBlocksGiveWhatPythonGives() {
        for (Map<String, Object> c : list("insert_blocks")) {
            assertEquals(String.valueOf(c.get("name")), c.get("expected"),
                    assembler.insertBlocks((String) c.get("role"), map(c.get("blocks"))));
        }
    }
}
