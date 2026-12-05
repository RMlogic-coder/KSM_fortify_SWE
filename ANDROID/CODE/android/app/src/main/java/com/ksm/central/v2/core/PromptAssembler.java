package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Builds the finished prompt of a role and guards the owner's edits: the Java twin of the prompt helpers of prompt_store.py
 * ({@code check_text}, {@code block_kind}, {@code _insert_blocks}, {@code _apply_changes}, {@code _build_now}, {@code estimate_tokens}).
 * Python wins: messages, limits and the order of checks are the desktop's, and lengths count characters like Python's {@code len}
 * (an emoji is ONE character, not two UTF-16 units).
 *
 * <p>Pure Java 8, no Android. It reads no Firebase and no file: the caller (phase A8) hands it the blocks of the active prompt
 * as JSON-like maps ({@code {block id: {"text", "enabled", "order"?, "title"?}}}). Never throws for edited text; it throws
 * {@link PromptTemplateException} only when the SHIPPED templates themselves are unusable.
 */
public final class PromptAssembler {
    public static final String EXTRA_ID = "extra";
    public static final String CUSTOM_PREFIX = "x-";
    public static final int MAX_BLOCK_CHARS = 4000;
    public static final int MAX_TOTAL_CHARS = 20000;
    /** About 1500 tokens: the chat prompt goes out with every message. */
    public static final int SOFT_WARN_CHARS = 6000;
    public static final int MAX_TITLE_CHARS = 100;

    // UNIX_LINES: "$" matches only before a final \n, like Python (Java would also accept \r, \u0085 ...)
    private static final Pattern CUSTOM_BLOCK = Pattern.compile("^x-[A-Za-z0-9_-]{1,57}$", Pattern.UNIX_LINES);
    private static final Pattern TOKEN = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)\\}");
    // Key shapes that must never leave the machine even if that key is not saved on THIS computer.
    private static final Pattern GROQ_SHAPE = Pattern.compile("gsk_[A-Za-z0-9]{20,}");
    private static final Pattern GOOGLE_SHAPE = Pattern.compile("AIza[0-9A-Za-z_\\-]{30,}");

    /** The result of the guard rules for one block: it may be used when {@code errors} is empty. */
    public static final class Check {
        public final List<String> errors;
        public final List<String> warnings;

        Check(List<String> errors, List<String> warnings) {
            this.errors = errors;
            this.warnings = warnings;
        }

        public boolean ok() {
            return errors.isEmpty();
        }
    }

    /** The result of checking a change: the blocks as they would be, and what is wrong or worth a warning. */
    public static final class Applied {
        public final Map<String, Object> blocks;
        public final List<String> errors;
        public final List<String> warnings;

        Applied(Map<String, Object> blocks, List<String> errors, List<String> warnings) {
            this.blocks = blocks;
            this.errors = errors;
            this.warnings = warnings;
        }
    }

    private final PromptTemplates templates;
    private final Supplier<Collection<String>> secrets;

    /**
     * @param secrets the secrets saved on this phone, asked at each check (the desktop's {@code redact_text}); may be null.
     *                Any prompt text that contains one of them is refused.
     */
    public PromptAssembler(PromptTemplates templates, Supplier<Collection<String>> secrets) {
        this.templates = templates;
        this.secrets = secrets;
    }

    public PromptAssembler(PromptTemplates templates) {
        this(templates, null);
    }

    public PromptTemplates templates() {
        return templates;
    }

    // ------------------------------------------------------------------------------------------------ small helpers

    /** Python {@code len(text)}: the number of characters (code points). */
    public static int length(String s) {
        return s.codePointCount(0, s.length());
    }

    /** A rough count (about 4 characters per token) for the size warning and the preview: {@code (len + 3) // 4}. */
    public static int estimateTokens(String text) {
        return (length(text) + 3) / 4;
    }

    /** Python {@code repr()} of a text (or None), as it appears in the desktop's messages. */
    static String repr(String s) {
        if (s == null) {
            return "None";
        }
        char quote = s.indexOf('\'') >= 0 && s.indexOf('"') < 0 ? '"' : '\'';
        StringBuilder sb = new StringBuilder().append(quote);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == quote || c == '\\') {
                sb.append('\\').append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else if (c < 0x20 || c == 0x7f) {
                sb.append(String.format("\\x%02x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append(quote).toString();
    }

    /** Ids of the blocks the template has for a role, in order (locked and editable, not the insert point). */
    public List<String> layoutIds(String role) {
        List<String> out = new ArrayList<>();
        for (PromptTemplates.Entry e : templates.layout(role)) {
            if (!e.isInsert()) {
                out.add(e.id);
            }
        }
        return out;
    }

    public List<String> editableLayoutIds(String role) {
        List<String> out = new ArrayList<>();
        for (PromptTemplates.Entry e : templates.layout(role)) {
            if (!e.isInsert() && PromptTemplates.EDITABLE.equals(e.kind)) {
                out.add(e.id);
            }
        }
        return out;
    }

    public java.util.Set<String> lockedLayoutIds(String role) {
        java.util.Set<String> out = new LinkedHashSet<>();
        for (PromptTemplates.Entry e : templates.layout(role)) {
            if (!e.isInsert() && !PromptTemplates.EDITABLE.equals(e.kind)) {
                out.add(e.id);
            }
        }
        return out;
    }

    /** "locked", "layout" (an editable block of the template), "extra", "custom" or "" (not allowed). */
    public String blockKind(String role, String blockId) {
        if (lockedLayoutIds(role).contains(blockId) || templates.lockedBlockIds().contains(blockId)) {
            return "locked";
        }
        if (editableLayoutIds(role).contains(blockId)) {
            return "layout";
        }
        if (EXTRA_ID.equals(blockId)) {
            return "extra";
        }
        if (CUSTOM_BLOCK.matcher(blockId).find()) {
            return "custom";
        }
        return "";
    }

    /** Python {@code block_id.replace("_"," ").replace("-"," ").strip().capitalize() or block_id}. */
    static String titleFor(String blockId) {
        String t = PyValue.strip(blockId.replace("_", " ").replace("-", " "));
        if (t.isEmpty()) {
            return blockId;
        }
        int first = t.offsetByCodePoints(0, 1);
        return t.substring(0, first).toUpperCase(Locale.ROOT) + t.substring(first).toLowerCase(Locale.ROOT);
    }

    boolean secretsIn(String text) {
        if (secrets != null) {
            Collection<String> all = secrets.get();
            if (all != null) {
                for (String s : all) {
                    if (s != null && !s.isEmpty() && text.contains(s)) {
                        return true;
                    }
                }
            }
        }
        return GROQ_SHAPE.matcher(text).find() || GOOGLE_SHAPE.matcher(text).find();
    }

    /** Python truthiness of a JSON-like value (for the "enabled" flag). */
    private static boolean truthy(Object v) {
        if (v == null) {
            return false;
        }
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        if (v instanceof Number) {
            return ((Number) v).doubleValue() != 0.0;
        }
        if (v instanceof CharSequence) {
            return ((CharSequence) v).length() > 0;
        }
        if (v instanceof Collection) {
            return !((Collection<?>) v).isEmpty();
        }
        if (v instanceof Map) {
            return !((Map<?, ?>) v).isEmpty();
        }
        return true;
    }

    private static double orderOf(Map<String, Object> blk) {
        Object o = blk.get("order");
        return o instanceof Number ? ((Number) o).doubleValue() : 0.0;
    }

    private static String textOf(Object blk) {
        Object t = blk instanceof Map ? ((Map<?, ?>) blk).get("text") : null;
        return t instanceof String ? (String) t : "";
    }

    // ------------------------------------------------------------------------------------------------ the guard rules

    /** Guard rules for ONE editable block. {@code text} is an Object because the stored value may be anything. */
    public Check checkText(String role, Object text) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (!(text instanceof String)) {
            errors.add("The text must be text.");
            return new Check(errors, warnings);
        }
        String t = (String) text;
        String low = t.toLowerCase(Locale.ROOT);
        if (low.contains(templates.triggerPhrase())) {
            errors.add("It contains the task trigger phrase. Write {TRIGGER_PHRASE} instead.");
        }
        if ("task_extraction".equals(role)) {
            if (low.contains(templates.duplicateMarker().toLowerCase(Locale.ROOT))) {
                errors.add("It contains " + templates.duplicateMarker() + ", a word the program reads in the answer.");
            }
            if (templates.hasExtractionLabel(t)) {
                errors.add("It contains an output label line (for example 'task :-') that the program reads in the answer.");
            }
        }
        int len = length(t);
        if (len > MAX_BLOCK_CHARS) {
            errors.add("It is " + len + " characters; a block may have at most " + MAX_BLOCK_CHARS + ".");
        }
        if (secretsIn(t)) {
            errors.add("It contains what looks like an API key. Keys are never stored in a prompt.");
        }
        TreeSet<String> unknown = new TreeSet<>();
        java.util.regex.Matcher m = TOKEN.matcher(t);
        while (m.find()) {
            String tok = m.group(1);
            if (!templates.filledTokens().contains(tok) && !templates.leftAsWrittenTokens().contains(tok) && isUpper(tok)) {
                unknown.add(tok);
            }
        }
        if (!unknown.isEmpty()) {
            StringBuilder sb = new StringBuilder("Unknown placeholder(s) will be sent as written: ");
            boolean first = true;
            for (String tok : unknown) {
                sb.append(first ? "" : ", ").append('{').append(tok).append('}');
                first = false;
            }
            warnings.add(sb.toString());
        }
        return new Check(errors, warnings);
    }

    /** Python {@code str.isupper()} for the ASCII letters, digits and underscore a token can hold. */
    private static boolean isUpper(String tok) {
        boolean cased = false;
        for (int i = 0; i < tok.length(); i++) {
            char c = tok.charAt(i);
            if (c >= 'a' && c <= 'z') {
                return false;
            }
            if (c >= 'A' && c <= 'Z') {
                cased = true;
            }
        }
        return cased;
    }

    // ------------------------------------------------------------------------------------------------ the insert blocks

    /**
     * The {@code extra} block and the custom blocks of a prompt, in the order they are used, as rows for the editor
     * (same keys as the desktop's {@code _insert_blocks}). {@code blocks} is the node's {@code blocks} map.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> insertBlocks(String role, Map<String, Object> blocks) {
        final List<Object[]> rows = new ArrayList<>();       // {order(double), rank(int), id(String), row}
        Object ex = blocks.get(EXTRA_ID);
        Map<String, Object> extra = ex instanceof Map && !((Map<String, Object>) ex).isEmpty() ? (Map<String, Object>) ex : null;
        String extraText = extra == null ? "" : textOf(extra);
        boolean extraEnabled = extra == null || truthy(extra.get("enabled"));
        Object extraOrder = extra != null && extra.containsKey("order") ? extra.get("order") : Long.valueOf(0);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", EXTRA_ID);
        row.put("title", "Extra instructions");
        row.put("kind", "extra");
        row.put("locked", false);
        row.put("text", extraText);
        row.put("enabled", extraEnabled);
        row.put("default_text", "");
        row.put("modified", !PyValue.strip(extraText).isEmpty() || !extraEnabled);
        row.put("order", extraOrder);
        rows.add(new Object[]{((Number) extraOrder).doubleValue(), 0, EXTRA_ID, row});
        for (Map.Entry<String, Object> e : blocks.entrySet()) {
            if (!"custom".equals(blockKind(role, e.getKey()))) {
                continue;
            }
            Map<String, Object> blk = (Map<String, Object>) e.getValue();
            Object title = blk.get("title");
            Object order = blk.containsKey("order") ? blk.get("order") : Long.valueOf(0);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", e.getKey());
            r.put("title", truthy(title) ? title : "Custom block");
            r.put("kind", "custom");
            r.put("locked", false);
            r.put("text", blk.get("text"));
            r.put("enabled", truthy(blk.get("enabled")));
            r.put("default_text", "");
            r.put("modified", true);
            r.put("order", order);
            rows.add(new Object[]{((Number) order).doubleValue(), 1, e.getKey(), r});
        }
        Collections.sort(rows, new Comparator<Object[]>() {
            @Override
            public int compare(Object[] a, Object[] b) {
                int c = Double.compare((Double) a[0], (Double) b[0]);
                if (c == 0) {
                    c = Integer.compare((Integer) a[1], (Integer) b[1]);
                }
                return c != 0 ? c : ((String) a[2]).compareTo((String) b[2]);
            }
        });
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            out.add((Map<String, Object>) r[3]);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ validating a change

    /**
     * Applies {@code {block id: {"text"?, "enabled"?, "title"?, "order"?} | null}} to a COPY of {@code blocks}. A null change
     * removes a custom block. Nothing passed in is modified.
     */
    @SuppressWarnings("unchecked")
    public Applied applyChanges(String role, Map<String, Object> nodeBlocks, Map<String, Object> changes) {
        Map<String, Object> blocks = (Map<String, Object>) PyValue.copy(nodeBlocks);
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (changes != null) {
            for (Map.Entry<String, Object> ch : changes.entrySet()) {
                String bid = ch.getKey();
                Object spec = ch.getValue();
                String kind = blockKind(role, bid);
                if ("locked".equals(kind)) {
                    errors.add("'" + bid + "' is a locked block. Its text changes only with a program upgrade.");
                    continue;
                }
                if (kind.isEmpty()) {
                    errors.add("'" + bid + "' is not a block of this prompt.");
                    continue;
                }
                if (spec == null) {
                    if ("custom".equals(kind)) {
                        blocks.remove(bid);
                    } else {
                        errors.add("The block '" + bid + "' cannot be removed; reset it instead.");
                    }
                    continue;
                }
                if (!(spec instanceof Map)) {
                    errors.add("The change for '" + bid + "' is not valid.");
                    continue;
                }
                Map<String, Object> sp = (Map<String, Object>) spec;
                Object curObj = blocks.get(bid);
                Map<String, Object> entry = new LinkedHashMap<>();
                if (curObj instanceof Map && !((Map<String, Object>) curObj).isEmpty()) {
                    entry.putAll((Map<String, Object>) curObj);
                } else {
                    entry.put("text", "");
                    entry.put("enabled", true);
                }
                if (sp.containsKey("text")) {
                    Object newText = sp.get("text");
                    if (!(newText instanceof String)) {
                        errors.add("The text of '" + bid + "' must be text.");
                        continue;
                    }
                    Check c = checkText(role, newText);
                    if (!c.errors.isEmpty()) {
                        for (String e : c.errors) {
                            errors.add(titleFor(bid) + ": " + e);
                        }
                        continue;
                    }
                    for (String w : c.warnings) {
                        warnings.add(titleFor(bid) + ": " + w);
                    }
                    entry.put("text", newText);
                } else if (!blocks.containsKey(bid)) {
                    if ("layout".equals(kind)) {              // switching a shipped block on or off: start from its shipped text
                        String shippedText = null;
                        try {
                            for (PromptTemplates.Block b : templates.loadShipped(role)) {
                                if (b.id.equals(bid)) {
                                    shippedText = b.text;
                                    break;
                                }
                            }
                        } catch (PromptTemplateException e) {
                            shippedText = null;
                        }
                        if (shippedText == null) {
                            errors.add("The shipped text of '" + bid + "' is not available.");
                            continue;
                        }
                        entry.put("text", shippedText);
                    }
                }
                if (sp.containsKey("enabled")) {
                    if (!(sp.get("enabled") instanceof Boolean)) {
                        errors.add("'enabled' of '" + bid + "' must be true or false.");
                        continue;
                    }
                    entry.put("enabled", sp.get("enabled"));
                }
                if ("custom".equals(kind)) {
                    if (sp.containsKey("title")) {
                        Object title = sp.get("title");
                        if (!(title instanceof String) || length((String) title) > MAX_TITLE_CHARS) {
                            errors.add("The title of '" + bid + "' is too long (at most " + MAX_TITLE_CHARS + " characters).");
                            continue;
                        }
                        entry.put("title", title);
                    }
                    if (!entry.containsKey("title")) {
                        entry.put("title", "");
                    }
                }
                if (("custom".equals(kind) || "extra".equals(kind)) && sp.containsKey("order")) {
                    if (!(sp.get("order") instanceof Number)) {
                        errors.add("The order of '" + bid + "' must be a number.");
                        continue;
                    }
                    entry.put("order", sp.get("order"));
                }
                blocks.put(bid, entry);
            }
        }
        long total = 0;
        for (Object b : blocks.values()) {
            total += length(textOf(b));
        }
        if (total > MAX_TOTAL_CHARS) {
            errors.add("The editable text adds up to " + total + " characters; the limit is " + MAX_TOTAL_CHARS + ".");
        }
        return new Applied(blocks, errors, warnings);
    }

    // ------------------------------------------------------------------------------------------------ building the prompt

    /** The shipped default of a role with the placeholders filled (the Built the desktop returns when nothing is edited). */
    public PromptBuilt shippedBuilt(String role, PromptContext ctx) {
        return new PromptBuilt(role, templates.defaultPrompt(role, ctx), "", "shipped", Collections.<String>emptyList(), false);
    }

    /**
     * The finished prompt of a role, with the self-check: when the edited prompt breaks a rule, the shipped default is used and
     * {@code fellBack} is set. Memory only (the desktop's {@code _build_now}).
     *
     * @param blocks        the {@code blocks} of the active prompt; null (no prompt) or empty gives the shipped default
     * @param promptId      the id of the prompt in use
     * @param fromCloud     true once Firebase was read successfully this session (source "firebase", else "cache")
     * @param storeWarnings the warnings of the last time the online data was read (kept first in the result)
     */
    @SuppressWarnings("unchecked")
    public PromptBuilt buildNow(String role, Map<String, Object> blocks, String promptId, boolean fromCloud,
                                List<String> storeWarnings, PromptContext ctx) {
        List<PromptTemplates.Block> shipped = templates.loadShipped(role);
        String dflt = templates.fill(templates.assemble(role, shipped), ctx);
        List<String> warnings = new ArrayList<>(storeWarnings == null ? Collections.<String>emptyList() : storeWarnings);
        if (blocks == null || blocks.isEmpty()) {
            return new PromptBuilt(role, dflt, promptId, "shipped", warnings, false);
        }
        Map<String, String> overrides = new LinkedHashMap<>();
        List<String> disabled = new ArrayList<>();
        List<PromptTemplates.Extra> extras = new ArrayList<>();
        long total = 0;
        for (Map.Entry<String, Object> e : blocks.entrySet()) {
            String bid = e.getKey();
            Map<String, Object> blk = (Map<String, Object>) e.getValue();
            String kind = blockKind(role, bid);
            if (kind.equals("locked") || kind.isEmpty()) {
                warnings.add("Block '" + bid + "' is not an editable block of this prompt and was ignored.");
                continue;
            }
            Check c = checkText(role, blk.get("text"));          // the guard is applied again at use
            if (!c.errors.isEmpty()) {
                warnings.add("Block '" + bid + "' was not used: " + c.errors.get(0));
                continue;
            }
            if (!truthy(blk.get("enabled"))) {
                if (kind.equals("layout")) {
                    disabled.add(bid);
                }
                continue;
            }
            String text = (String) blk.get("text");
            total += length(text);
            if (kind.equals("layout")) {
                overrides.put(bid, text);
            } else {
                extras.add(new PromptTemplates.Extra(orderOf(blk), text));
            }
        }
        if (total > MAX_TOTAL_CHARS) {
            warnings.add("The editable text is over " + MAX_TOTAL_CHARS + " characters; the shipped prompt is used.");
            return new PromptBuilt(role, dflt, promptId, "shipped", warnings, true);
        }
        String text = templates.fill(templates.assemble(role, shipped, overrides, disabled, extras), ctx);
        List<String> problems = templates.wireProblems(role, text);
        if (!problems.isEmpty()) {
            warnings.add("The edited prompt lost words the program needs (" + join("; ", problems) + "); the shipped prompt is used.");
            return new PromptBuilt(role, dflt, promptId, "shipped", warnings, true);
        }
        int chars = length(text);
        if (chars > SOFT_WARN_CHARS) {
            warnings.add("This prompt is long (" + chars + " characters, about " + estimateTokens(text) + " tokens) and is "
                    + "sent with every request.");
        }
        if ("screen_scan".equals(role)) {
            String low = text.toLowerCase(Locale.ROOT);
            if (!low.contains("password") || !low.contains("plain text")) {
                warnings.add("Recommended: keep the lines that hide passwords and keys, and the 'plain text only' rule.");
            }
        }
        return new PromptBuilt(role, text, promptId, fromCloud ? "firebase" : "cache", warnings, false);
    }

    private static String join(String sep, List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            sb.append(i == 0 ? "" : sep).append(parts.get(i));
        }
        return sb.toString();
    }
}
