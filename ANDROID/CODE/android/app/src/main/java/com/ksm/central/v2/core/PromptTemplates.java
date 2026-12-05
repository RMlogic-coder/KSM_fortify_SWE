package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a prompt is made of: the Java twin of prompt_templates.py (Phase 5A of the desktop). A prompt is an ordered list of
 * blocks, each LOCKED (the program or the parser depends on its words) or EDITABLE, with an insert point where the owner's
 * extra blocks go.
 *
 * <p>The shipped blocks, the layouts and the constants are NOT typed here: they are read from {@code assets/prompt_templates.json},
 * which {@code tools/make_prompt_fixtures.py} writes from the real Python code (the desktop's own parser has already checked the
 * prompt files). {@link #fromJson} repeats the checks that matter, so a damaged asset is refused rather than used.
 * No Android, no network, Java 8 APIs only.
 */
public final class PromptTemplates {
    public static final String EDITABLE = "editable";
    public static final String LOCKED = "locked";
    public static final String INSERT = "insert";

    /** One block of a shipped prompt. */
    public static final class Block {
        public final String id;
        public final boolean locked;
        public final String text;
        /** Join to the block above with a single line break (no blank line). */
        public final boolean tight;

        Block(String id, boolean locked, String text, boolean tight) {
            this.id = id;
            this.locked = locked;
            this.text = text;
            this.tight = tight;
        }
    }

    /** One entry of a layout: a block id and its kind, or the insert point (id and kind both "insert"). */
    public static final class Entry {
        public final String id;
        public final String kind;

        Entry(String id, String kind) {
            this.id = id;
            this.kind = kind;
        }

        public boolean isInsert() {
            return INSERT.equals(kind);
        }
    }

    /** An extra block at the insert point: sorted by {@code order}; ties keep the order they were given in. */
    public static final class Extra {
        public final double order;
        public final String text;

        public Extra(double order, String text) {
            this.order = order;
            this.text = text;
        }
    }

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | RegexFlags.UNICODE_CLASS;

    private final int templateVersion;
    private final String triggerPhrase;
    private final List<String> filledTokens;
    private final List<String> leftAsWrittenTokens;
    private final List<String> labelPatternSources;
    private final List<Pattern> labelPatterns;
    private final String duplicateMarker;
    private final List<String> roles;
    private final Map<String, List<Entry>> layouts;
    private final Map<String, List<Block>> shipped;
    private final Set<String> lockedBlockIds;

    private PromptTemplates(int templateVersion, String triggerPhrase, List<String> filledTokens, List<String> leftAsWrittenTokens,
                            List<String> labelPatternSources, String duplicateMarker, List<String> roles,
                            Map<String, List<Entry>> layouts, Map<String, List<Block>> shipped) {
        this.templateVersion = templateVersion;
        this.triggerPhrase = triggerPhrase;
        this.filledTokens = filledTokens;
        this.leftAsWrittenTokens = leftAsWrittenTokens;
        this.labelPatternSources = labelPatternSources;
        List<Pattern> compiled = new ArrayList<>();
        for (String p : labelPatternSources) {
            compiled.add(Pattern.compile(p, FLAGS));
        }
        this.labelPatterns = compiled;
        this.duplicateMarker = duplicateMarker;
        this.roles = roles;
        this.layouts = layouts;
        this.shipped = shipped;
        Set<String> locked = new HashSet<>();
        for (List<Entry> layout : layouts.values()) {
            for (Entry e : layout) {
                if (LOCKED.equals(e.kind)) {
                    locked.add(e.id);
                }
            }
        }
        this.lockedBlockIds = Collections.unmodifiableSet(locked);
    }

    // ------------------------------------------------------------------------------------------------ reading the asset

    /** Reads {@code prompt_templates.json} (as UTF-8 text). Throws {@link PromptTemplateException} if it is damaged. */
    @SuppressWarnings("unchecked")
    public static PromptTemplates fromJson(String json) {
        Object root;
        try {
            root = Json.parse(json);
        } catch (RuntimeException e) {
            throw new PromptTemplateException("The prompt templates file is not valid JSON: " + e.getMessage());
        }
        try {
            Map<String, Object> m = (Map<String, Object>) root;
            Map<String, Object> rolesNode = (Map<String, Object>) m.get("roles");
            String trigger = (String) m.get("trigger_phrase");
            if (rolesNode == null || rolesNode.isEmpty() || trigger == null || trigger.isEmpty()) {
                throw new PromptTemplateException("The prompt templates file is incomplete.");
            }
            List<String> roles = new ArrayList<>();
            Map<String, List<Entry>> layouts = new LinkedHashMap<>();
            Map<String, List<Block>> shipped = new LinkedHashMap<>();
            for (Map.Entry<String, Object> re : rolesNode.entrySet()) {
                String role = re.getKey();
                Map<String, Object> rn = (Map<String, Object>) re.getValue();
                List<Object> layoutNode = (List<Object>) rn.get("layout");
                Map<String, Object> blocksNode = (Map<String, Object>) rn.get("blocks");
                List<Entry> layout = new ArrayList<>();
                List<Block> blocks = new ArrayList<>();
                int inserts = 0;
                for (Object o : layoutNode) {
                    Map<String, Object> en = (Map<String, Object>) o;
                    String id = (String) en.get("id");
                    String kind = (String) en.get("kind");
                    if (INSERT.equals(kind)) {
                        inserts++;
                        layout.add(new Entry(INSERT, INSERT));
                        continue;
                    }
                    if (!EDITABLE.equals(kind) && !LOCKED.equals(kind)) {
                        throw new PromptTemplateException(role + ": bad block kind for " + PromptAssembler.repr(id));
                    }
                    Map<String, Object> bn = (Map<String, Object>) blocksNode.get(id);
                    if (bn == null) {
                        throw new PromptTemplateException(role + ": block " + PromptAssembler.repr(id) + " is missing");
                    }
                    boolean locked = Boolean.TRUE.equals(bn.get("locked"));
                    if (locked != LOCKED.equals(kind)) {
                        throw new PromptTemplateException(role + ": block " + PromptAssembler.repr(id) + " must be " + kind
                                + " (the file says " + (locked ? LOCKED : EDITABLE) + ")");
                    }
                    String text = (String) bn.get("text");
                    if (text == null || stripNewlines(text).isEmpty()) {
                        throw new PromptTemplateException(role + ": block " + PromptAssembler.repr(id) + " is empty");
                    }
                    text = stripNewlines(text);
                    if (!locked && text.toLowerCase(Locale.ROOT).contains(trigger)) {
                        throw new PromptTemplateException(role + ": editable block " + PromptAssembler.repr(id)
                                + " contains the trigger phrase; write {TRIGGER_PHRASE}");
                    }
                    layout.add(new Entry(id, kind));
                    blocks.add(new Block(id, locked, text, Boolean.TRUE.equals(bn.get("tight"))));
                }
                if (inserts > 1 || layout.isEmpty()) {
                    throw new PromptTemplateException(role + ": the template needs exactly one insert point");
                }
                if (blocksNode.size() != blocks.size()) {
                    throw new PromptTemplateException(role + ": the file has blocks the template does not have");
                }
                roles.add(role);
                layouts.put(role, Collections.unmodifiableList(layout));
                shipped.put(role, Collections.unmodifiableList(blocks));
            }
            return new PromptTemplates(((Number) m.get("template_version")).intValue(), trigger, strings(m.get("filled_tokens")),
                    strings(m.get("left_as_written_tokens")), strings(m.get("extraction_label_patterns")),
                    (String) m.get("duplicate_marker"), Collections.unmodifiableList(roles), layouts, shipped);
        } catch (PromptTemplateException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PromptTemplateException("The prompt templates file is damaged: " + e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object o) {
        List<String> out = new ArrayList<>();
        for (Object x : (List<Object>) o) {
            out.add((String) x);
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------------------------------------------ constants

    public int templateVersion() {
        return templateVersion;
    }

    /** The phrase the model says when a task is found (verbatim, misspelled on purpose: one source of truth). */
    public String triggerPhrase() {
        return triggerPhrase;
    }

    public String duplicateMarker() {
        return duplicateMarker;
    }

    public List<String> filledTokens() {
        return filledTokens;
    }

    public List<String> leftAsWrittenTokens() {
        return leftAsWrittenTokens;
    }

    /** The label patterns the parser reads from the model's answer, as the Python source text. */
    public List<String> extractionLabelPatterns() {
        return labelPatternSources;
    }

    /** chat, task_extraction, audit, screen_scan (the desktop's ROLES order). */
    public List<String> roles() {
        return roles;
    }

    public boolean hasRole(String role) {
        return layouts.containsKey(role);
    }

    /** Ids that are locked in at least one role. */
    public Set<String> lockedBlockIds() {
        return lockedBlockIds;
    }

    /** The ordered layout of a role (block entries and the insert point). Throws for an unknown role. */
    public List<Entry> layout(String role) {
        List<Entry> l = role == null ? null : layouts.get(role);
        if (l == null) {
            throw new PromptTemplateException("Unknown prompt role: " + PromptAssembler.repr(role));
        }
        return l;
    }

    /** The shipped blocks of a role in layout order (the insert point is not a block). Throws for an unknown role. */
    public List<Block> loadShipped(String role) {
        layout(role);
        return shipped.get(role);
    }

    // ------------------------------------------------------------------------------------------------ building the text

    /**
     * Joins the blocks in layout order. Placeholders are NOT filled (see {@link #fill}).
     *
     * @param overrides {block id: text} replaces the text of EDITABLE blocks only (locked ones are ignored); may be null
     * @param disabled  ids of EDITABLE blocks to leave out (locked ones cannot be switched off); may be null
     * @param extras    blocks added at the insert point, sorted by order; may be null
     */
    public String assemble(String role, Collection<Block> blocks, Map<String, String> overrides, Collection<String> disabled,
                           List<Extra> extras) {
        List<Entry> layout = layout(role);
        Map<String, Block> byId = new LinkedHashMap<>();
        for (Block b : blocks) {
            byId.put(b.id, b);
        }
        Set<String> off = disabled == null ? Collections.<String>emptySet() : new HashSet<>(disabled);
        List<Extra> sortedExtras = new ArrayList<>(extras == null ? Collections.<Extra>emptyList() : extras);
        Collections.sort(sortedExtras, new java.util.Comparator<Extra>() {       // stable, like Python's sorted(key=order)
            @Override
            public int compare(Extra a, Extra b) {
                return Double.compare(a.order, b.order);
            }
        });
        List<String> texts = new ArrayList<>();
        List<Boolean> tights = new ArrayList<>();
        boolean prevWasBlock = false;
        for (Entry entry : layout) {
            if (entry.isInsert()) {
                for (Extra x : sortedExtras) {
                    if (x.text != null && !PyValue.strip(x.text).isEmpty()) {
                        texts.add(stripNewlines(x.text));
                        tights.add(false);
                    }
                }
                prevWasBlock = false;
                continue;
            }
            Block block = byId.get(entry.id);
            if (block == null) {
                throw new PromptTemplateException(role + ": block " + PromptAssembler.repr(entry.id) + " is missing");
            }
            if (!block.locked && off.contains(block.id)) {
                prevWasBlock = false;
                continue;
            }
            String text = block.text;
            if (!block.locked && overrides != null && overrides.get(block.id) != null) {
                text = overrides.get(block.id);
            }
            texts.add(stripNewlines(text));
            tights.add(block.tight && prevWasBlock);
            prevWasBlock = true;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) {
            if (i > 0) {
                out.append(tights.get(i) ? "\n" : "\n\n");
            }
            out.append(texts.get(i));
        }
        return out.toString();
    }

    public String assemble(String role, Collection<Block> blocks) {
        return assemble(role, blocks, null, null, null);
    }

    /** The default prompt for a role, placeholders NOT yet filled. */
    public String shippedText(String role) {
        return assemble(role, loadShipped(role));
    }

    /** The default prompt for a role with the placeholders filled: what the desktop sends when nothing was edited. */
    public String defaultPrompt(String role, PromptContext ctx) {
        return fill(shippedText(role), ctx);
    }

    /** Fills the placeholders. Only these exact tokens are replaced, in the desktop's order, so other braces are safe. */
    public String fill(String text, PromptContext ctx) {
        return text.replace("{USER_NAME}", ctx.userName)
                .replace("{ASSISTANT_NAME}", ctx.assistantName)
                .replace("{USER_PROFILE}", ctx.userProfile)
                .replace("{TRIGGER_PHRASE}", triggerPhrase);
    }

    // ------------------------------------------------------------------------------------------------ the wire

    /**
     * Checks a FINISHED prompt (placeholders filled) for the words the program depends on. Returns the problems; an empty list
     * means the connection to the code is intact.
     */
    public List<String> wireProblems(String role, String text) {
        String low = text.toLowerCase(Locale.ROOT);
        List<String> problems = new ArrayList<>();
        if ("chat".equals(role)) {
            if (!low.contains(triggerPhrase)) {
                problems.add("the task trigger phrase is missing");
            }
        } else if ("task_extraction".equals(role)) {
            if (!low.contains(duplicateMarker.toLowerCase(Locale.ROOT))) {
                problems.add(duplicateMarker + " is missing");
            }
            for (int i = 0; i < labelPatterns.size(); i++) {
                if (!labelPatterns.get(i).matcher(text).find()) {
                    problems.add("the output label matching " + PromptAssembler.repr(labelPatternSources.get(i)) + " is missing");
                }
            }
        } else if (!layouts.containsKey(role)) {
            problems.add("unknown role " + PromptAssembler.repr(role));
        }
        return problems;
    }

    /** True when the text has one of the output label lines the parser reads (used by the guard rules). */
    boolean hasExtractionLabel(String text) {
        for (Pattern p : labelPatterns) {
            if (p.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    /** Python {@code text.strip("\n")}: only line feeds are removed at both ends. */
    static String stripNewlines(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && s.charAt(a) == '\n') {
            a++;
        }
        while (b > a && s.charAt(b - 1) == '\n') {
            b--;
        }
        return s.substring(a, b);
    }
}
