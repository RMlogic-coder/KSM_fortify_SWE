package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The phone's working copy of the shared prompts (the read side of the desktop's {@code PromptStore}, phase A8):
 * {@link #applySnapshot} takes what Firebase holds at {@code ksm/config/prompts} and {@code prompt_active}, cleans every node
 * (bad blocks are dropped with a warning, a block that fails the guard keeps its previous good text), keeps the last good copy in a
 * local cache, and {@link #build} gives the finished prompt of a role. {@link #seed} writes the built-in prompts that do not exist
 * yet and never overwrites. Editing prompts from the phone is a later phase, so there is no pending / conflict state here.
 * Pure Java, no Android imports; every method may be called from any thread.
 */
public final class PromptStore {
    public static final String CONFIG_ROOT = "ksm/config";
    public static final String PROMPTS_ROOT = CONFIG_ROOT + "/prompts";
    public static final String ACTIVE_ROOT = CONFIG_ROOT + "/prompt_active";
    public static final String CACHE_KEY = "prompts_cache";
    public static final int CACHE_VERSION = 1;
    public static final int MAX_NAME_CHARS = 100;
    public static final int MAX_DESCRIPTION_CHARS = 500;

    private static final Pattern ID_RE = Pattern.compile("^[A-Za-z0-9_-]{1,60}$", Pattern.UNIX_LINES);
    private static final Map<String, String> BUILTIN_IDS = new LinkedHashMap<>();
    private static final Map<String, String> BUILTIN_NAMES = new LinkedHashMap<>();
    private static final Map<String, String> BUILTIN_ROLE = new LinkedHashMap<>();

    static {
        BUILTIN_IDS.put("chat", "chat-default");
        BUILTIN_IDS.put("task_extraction", "task-extraction-default");
        BUILTIN_IDS.put("audit", "audit-default");
        BUILTIN_IDS.put("screen_scan", "screen-scan-default");
        BUILTIN_NAMES.put("chat", "Chat (default)");
        BUILTIN_NAMES.put("task_extraction", "Task extraction (default)");
        BUILTIN_NAMES.put("audit", "Strategy audit (default)");
        BUILTIN_NAMES.put("screen_scan", "Screen scan (default)");
        for (Map.Entry<String, String> e : BUILTIN_IDS.entrySet()) {
            BUILTIN_ROLE.put(e.getValue(), e.getKey());
        }
    }

    public static String builtinId(String role) {
        return BUILTIN_IDS.get(role);
    }

    public static List<String> roles() {
        return new ArrayList<>(BUILTIN_IDS.keySet());
    }

    private final PromptAssembler assembler;
    private final KeyValueStore cacheStore;
    private final java.time.Clock clock;
    private Map<String, Map<String, Object>> nodes = new LinkedHashMap<>();
    private Map<String, String> active = new LinkedHashMap<>();
    private Map<String, String> pendingActive = new LinkedHashMap<>();
    private java.util.function.BooleanSupplier switchOn = () -> true;
    private java.util.function.BooleanSupplier configured = () -> true;
    private CloudStore cloudStore;
    private java.util.function.IntSupplier keepVersions = () -> 30;
    private boolean flushing;

    /** A save that waits for the online copy: the twin of the desktop's {@code _pending} items. */
    private static final class Pending {
        long base;
        Map<String, Object> node;
        String note = "";
        String stage = "node";          // "node": not written yet; "version": node written, history entry missing
        boolean create;
    }

    private final Map<String, Pending> pending = new LinkedHashMap<>();
    /** prompt id -> what is online now (null: deleted there). Only prompts that also wait in {@link #pending}. */
    private final Map<String, Map<String, Object>> conflicts = new LinkedHashMap<>();
    private java.util.function.Supplier<String> whoSupplier = () -> "android";
    public static final String VERSIONS_ROOT = "ksm/config_versions/prompts";
    public static final int MAX_NOTE_CHARS = 500;
    private List<String> warnings = new ArrayList<>();
    private boolean fromCloud;
    private long lastSyncMs;
    private long rev;
    private String error = "";

    /** @param cacheStore where the last good copy is kept (null: no cache, used by tests) */
    public PromptStore(PromptAssembler assembler, KeyValueStore cacheStore, java.time.Clock clock) {
        this.assembler = assembler;
        this.cacheStore = cacheStore;
        this.clock = clock;
        loadCache();
    }

    // ---------------------------------------------------------------------------------------------------- cache

    @SuppressWarnings("unchecked")
    private synchronized void loadCache() {
        if (cacheStore == null) {
            return;
        }
        String text = cacheStore.get(CACHE_KEY);
        if (text == null || text.isEmpty()) {
            return;
        }
        try {
            Object data = Json.parse(text);
            if (!(data instanceof Map)) {
                throw new IllegalArgumentException("not an object");
            }
            Map<String, Object> d = (Map<String, Object>) data;
            List<String> warns = new ArrayList<>();
            Object prompts = d.get("prompts");
            if (prompts instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) prompts).entrySet()) {
                    Map<String, Object> node = cleanNode(e.getKey(), e.getValue(), warns, null);
                    if (node != null) {
                        nodes.put(e.getKey(), node);
                    }
                }
            }
            Object act = d.get("active");
            if (act instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) act).entrySet()) {
                    if (validActive(e.getKey(), e.getValue())) {
                        active.put(e.getKey(), (String) e.getValue());
                    }
                }
            }
            Object pa = d.get("pending_active");
            if (pa instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) pa).entrySet()) {
                    if (validActive(e.getKey(), e.getValue())) {
                        pendingActive.put(e.getKey(), (String) e.getValue());
                        active.put(e.getKey(), (String) e.getValue());
                    }
                }
            }
            Object pn = d.get("pending");
            if (pn instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) pn).entrySet()) {
                    if (!(e.getValue() instanceof Map)) {
                        continue;
                    }
                    Map<String, Object> it = (Map<String, Object>) e.getValue();
                    Map<String, Object> node = cleanNode(e.getKey(), it.get("node"), warns, null);
                    if (node == null) {
                        continue;
                    }
                    Pending pd = new Pending();
                    pd.base = toLong(it.get("base_version"), 0);
                    pd.node = node;
                    pd.note = it.get("note") instanceof String ? (String) it.get("note") : "";
                    pd.stage = "version".equals(it.get("stage")) ? "version" : "node";
                    pd.create = Boolean.TRUE.equals(it.get("create"));
                    pending.put(e.getKey(), pd);
                    nodes.put(e.getKey(), node);
                }
            }
            Object cf = d.get("conflicts");
            if (cf instanceof Map) {
                for (Map.Entry<String, Object> e : ((Map<String, Object>) cf).entrySet()) {
                    if (pending.containsKey(e.getKey())) {
                        Object th = e.getValue() instanceof Map ? ((Map<String, Object>) e.getValue()).get("theirs") : null;
                        conflicts.put(e.getKey(), th == null ? null : cleanNode(e.getKey(), th, new ArrayList<String>(), null));
                    }
                }
            }
            lastSyncMs = toLong(d.get("last_sync_ms"), 0);
            rev++;
        } catch (RuntimeException e) {
            nodes = new LinkedHashMap<>();                     // a damaged cache must never stop the app
            active = new LinkedHashMap<>();
            error = "The saved prompt copy was unreadable; the shipped prompts are used.";
            cacheStore.remove(CACHE_KEY);
        }
    }

    private void persist() {
        if (cacheStore == null) {
            return;
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("version", (long) CACHE_VERSION);
        d.put("prompts", new LinkedHashMap<String, Object>(nodes));
        d.put("active", new LinkedHashMap<String, Object>(active));
        d.put("pending_active", new LinkedHashMap<String, Object>(pendingActive));
        Map<String, Object> pn = new LinkedHashMap<>();
        for (Map.Entry<String, Pending> e : pending.entrySet()) {
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("base_version", e.getValue().base);
            it.put("node", e.getValue().node);
            it.put("note", e.getValue().note);
            it.put("stage", e.getValue().stage);
            it.put("create", e.getValue().create);
            pn.put(e.getKey(), it);
        }
        d.put("pending", pn);
        Map<String, Object> cf = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> e : conflicts.entrySet()) {
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("theirs", e.getValue());
            cf.put(e.getKey(), it);
        }
        d.put("conflicts", cf);
        d.put("last_sync_ms", lastSyncMs);
        cacheStore.put(CACHE_KEY, Json.stringify(d));
    }

    // ---------------------------------------------------------------------------------------------------- cleaning

    private static boolean validActive(String role, Object pid) {
        return BUILTIN_IDS.containsKey(role) && pid instanceof String && ID_RE.matcher((String) pid).find();
    }

    static long toLong(Object v, long dflt) {
        if (v instanceof Number && !(v instanceof Boolean)) {
            return ((Number) v).longValue();
        }
        return dflt;
    }

    private static String cut(String s, int max) {
        if (s.codePointCount(0, s.length()) <= max) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, max));
    }

    /** Turns untrusted data into a node we may keep, or null (the desktop's {@code _clean_node}). */
    @SuppressWarnings("unchecked")
    Map<String, Object> cleanNode(String promptId, Object rawObj, List<String> warns, Map<String, Object> previous) {
        if (!(rawObj instanceof Map) || !ID_RE.matcher(promptId).find()) {
            return null;
        }
        Map<String, Object> raw = (Map<String, Object>) rawObj;
        String role;
        boolean builtin;
        if (BUILTIN_ROLE.containsKey(promptId)) {
            role = BUILTIN_ROLE.get(promptId);
            Object r = raw.get("role");
            if (!(r == null || "".equals(r) || role.equals(r))) {
                warns.add("The built-in prompt " + promptId + " has the wrong role online; it was ignored.");
                return null;
            }
            builtin = true;
        } else {
            Object r = raw.get("role");
            if (!(r instanceof String) || !BUILTIN_IDS.containsKey(r)) {
                warns.add("A prompt with an unknown role was ignored (" + promptId + ").");
                return null;
            }
            role = (String) r;
            builtin = false;
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("name", cut(str(raw.get("name"), BUILTIN_NAMES.get(role) == null ? promptId : BUILTIN_NAMES.get(role)), MAX_NAME_CHARS));
        node.put("description", cut(str(raw.get("description"), ""), MAX_DESCRIPTION_CHARS));
        node.put("role", role);
        node.put("builtin", builtin);
        node.put("template_version", toLong(raw.get("template_version"), 1));
        node.put("version", Math.max(0, toLong(raw.get("version"), 0)));
        node.put("updated_at", toLong(raw.get("updated_at"), 0));
        node.put("updated_by", cut(str(raw.get("updated_by"), ""), 60));
        Map<String, Object> out = new LinkedHashMap<>();
        node.put("blocks", out);
        Object blocks = raw.get("blocks");
        if (blocks instanceof Map) {
            String name = (String) node.get("name");
            Map<String, Object> prevBlocks = previous == null ? null : (Map<String, Object>) previous.get("blocks");
            for (Map.Entry<String, Object> e : ((Map<String, Object>) blocks).entrySet()) {
                String bid = e.getKey();
                Object rbObj = e.getValue();
                String kind = assembler.blockKind(role, bid);
                if (kind.equals("locked")) {
                    warns.add("Online block '" + bid + "' of " + name + " has the name of a locked block; it was ignored.");
                    continue;
                }
                if (kind.isEmpty() || !(rbObj instanceof Map) || !(((Map<String, Object>) rbObj).get("text") instanceof String)) {
                    warns.add("Online block '" + bid + "' of " + name + " is not part of this prompt; it was ignored.");
                    continue;
                }
                Map<String, Object> rb = (Map<String, Object>) rbObj;
                Object en = rb.get("enabled");
                boolean enabled = !(en instanceof Boolean) || (Boolean) en;
                PromptAssembler.Check c = assembler.checkText(role, rb.get("text"));
                if (!c.errors.isEmpty()) {
                    warns.add("Online block '" + bid + "' of " + name + " was not used: " + c.errors.get(0));
                    Object old = prevBlocks == null ? null : prevBlocks.get(bid);
                    if (old != null) {
                        out.put(bid, old);
                    }
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("text", rb.get("text"));
                entry.put("enabled", enabled);
                if (kind.equals("custom")) {
                    entry.put("title", cut(str(rb.get("title"), ""), PromptAssembler.MAX_TITLE_CHARS));
                }
                Object order = rb.get("order");
                if ((kind.equals("custom") || kind.equals("extra")) && order instanceof Number) {
                    entry.put("order", order);
                }
                out.put(bid, entry);
            }
        }
        return node;
    }

    private static String str(Object v, String dflt) {
        // Python: str(raw.get(x) or default)
        if (v == null || Boolean.FALSE.equals(v) || "".equals(v) || (v instanceof Number && ((Number) v).doubleValue() == 0)) {
            return dflt;
        }
        return String.valueOf(v);
    }

    // ---------------------------------------------------------------------------------------------------- reading Firebase

    /**
     * Takes what Firebase holds at {@code ksm/config/prompts} and {@code ksm/config/prompt_active} (a Map or null each) and makes it
     * the working copy. Returns the warnings found.
     */
    @SuppressWarnings("unchecked")
    public synchronized List<String> applySnapshot(Object prompts, Object activeObj) {
        List<String> warns = new ArrayList<>();
        Map<String, Map<String, Object>> fresh = new LinkedHashMap<>();
        if (prompts instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) prompts).entrySet()) {
                Map<String, Object> node = cleanNode(e.getKey(), e.getValue(), warns, nodes.get(e.getKey()));
                if (node != null) {
                    fresh.put(e.getKey(), node);
                }
            }
        }
        for (Map.Entry<String, Pending> pe : pending.entrySet()) {
            String pid = pe.getKey();
            Pending item = pe.getValue();
            Map<String, Object> theirs = fresh.get(pid);
            boolean clash;
            if (item.create) {
                clash = theirs != null;                                   // an id that did not exist is now taken
            } else if (theirs == null) {
                clash = item.base != 0;                                   // it was deleted elsewhere
            } else {
                clash = toLong(theirs.get("version"), 0) != item.base;    // it moved on while mine waited
            }
            if (clash) {
                conflicts.put(pid, theirs);
            } else {
                conflicts.remove(pid);
            }
            fresh.put(pid, item.node);                                    // my unsent copy stays the working copy
        }
        for (Map.Entry<String, Map<String, Object>> old : nodes.entrySet()) {
            if (!fresh.containsKey(old.getKey()) && toLong(old.getValue().get("version"), 0) > 0) {
                warns.add("The online copy no longer has the prompt '" + old.getValue().get("name") + "'; the shipped text is used.");
            }
        }
        nodes = fresh;
        Map<String, String> newActive = new LinkedHashMap<>();
        if (activeObj instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) activeObj).entrySet()) {
                if (validActive(e.getKey(), e.getValue())) {
                    newActive.put(e.getKey(), (String) e.getValue());
                }
            }
        }
        for (Map.Entry<String, String> e : pendingActive.entrySet()) {
            newActive.put(e.getKey(), e.getValue());
        }
        active = newActive;
        warnings = warns;
        fromCloud = true;
        lastSyncMs = clock.millis();
        error = "";
        rev++;
        persist();
        return new ArrayList<>(warns);
    }

    // ---------------------------------------------------------------------------------------------------- using

    private Map<String, Object> effectiveNode(String promptId) {
        Map<String, Object> node = nodes.get(promptId);
        if (node != null) {
            return node;
        }
        String role = BUILTIN_ROLE.get(promptId);
        if (role != null) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("name", BUILTIN_NAMES.get(role));
            v.put("role", role);
            v.put("blocks", new LinkedHashMap<String, Object>());
            return v;
        }
        return null;
    }

    /** The prompt a role uses now (the built-in one if the choice is missing or points to something unusable). */
    public synchronized String activeId(String role) {
        String pid = active.get(role);
        Map<String, Object> node = pid == null ? null : effectiveNode(pid);
        if (node != null && role.equals(node.get("role"))) {
            return pid;
        }
        return BUILTIN_IDS.get(role);
    }

    /** The finished prompt of a role from the active prompt's blocks, with the self-check (memory only, no network). */
    @SuppressWarnings("unchecked")
    public synchronized PromptBuilt build(String role, PromptContext ctx) {
        if (!BUILTIN_IDS.containsKey(role)) {
            throw new IllegalArgumentException("Unknown prompt role: " + role);
        }
        String pid = activeId(role);
        Map<String, Object> node = effectiveNode(pid);
        Map<String, Object> blocks = node == null ? null : (Map<String, Object>) node.get("blocks");
        List<String> warns = new ArrayList<>(warnings);
        return assembler.buildNow(role, blocks, pid, fromCloud, warns, ctx);
    }

    /** The task trigger phrase of the shipped template (the chat reply is searched for it). */
    public String triggerPhrase() {
        return assembler.templates().triggerPhrase();
    }

    public synchronized List<String> warnings() {
        return Collections.unmodifiableList(new ArrayList<>(warnings));
    }

    public synchronized boolean fromCloud() {
        return fromCloud;
    }

    public synchronized long lastSyncMs() {
        return lastSyncMs;
    }

    public synchronized String error() {
        return error;
    }

    public synchronized long revision() {
        return rev;
    }

    public synchronized void recordError(String text) {
        error = text;
    }

    // ---------------------------------------------------------------------------------------------------- the PROMPTS screen (A16)

    /** Tells the store when the online copy is switched on and when Firebase is set up (the desktop's switch / configured callbacks). */
    public synchronized void setSwitches(java.util.function.BooleanSupplier on, java.util.function.BooleanSupplier configuredNow) {
        this.switchOn = on;
        this.configured = configuredNow;
    }

    private Map<String, PromptTemplates.Block> shipped(String role) {
        Map<String, PromptTemplates.Block> m = new LinkedHashMap<>();
        for (PromptTemplates.Block b : assembler.templates().loadShipped(role)) {
            m.put(b.id, b);
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    private boolean isModified(Map<String, Object> node) {
        String role = (String) node.get("role");
        Map<String, Object> blocks = (Map<String, Object>) node.get("blocks");
        Map<String, PromptTemplates.Block> ship;
        try {
            ship = shipped(role);
        } catch (PromptTemplateException e) {
            return !blocks.isEmpty();
        }
        for (Map.Entry<String, Object> e : blocks.entrySet()) {
            Map<String, Object> blk = (Map<String, Object>) e.getValue();
            String kind = assembler.blockKind(role, e.getKey());
            boolean enabled = !(blk.get("enabled") instanceof Boolean) || (Boolean) blk.get("enabled");
            String text = String.valueOf(blk.get("text"));
            if (kind.equals("custom")) {
                return true;
            }
            if (kind.equals("extra")) {
                if (!PyValue.strip(text).isEmpty() || !enabled) {
                    return true;
                }
            } else if (kind.equals("layout")) {
                PromptTemplates.Block sb = ship.get(e.getKey());
                if (!enabled || sb == null || !stripNl(text).equals(stripNl(sb.text))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String stripNl(String t) {
        int a = 0;
        int b = t.length();
        while (a < b && t.charAt(a) == '\n') {
            a++;
        }
        while (b > a && t.charAt(b - 1) == '\n') {
            b--;
        }
        return t.substring(a, b);
    }

    /** Every prompt: built-in ones first (fixed order), then the others by id (the desktop's list_prompts). */
    public synchronized List<Map<String, Object>> listPrompts() {
        List<String> ids = new ArrayList<>(BUILTIN_IDS.values());
        List<String> others = new ArrayList<>();
        for (String k : nodes.keySet()) {
            if (!BUILTIN_ROLE.containsKey(k)) {
                others.add(k);
            }
        }
        Collections.sort(others);
        ids.addAll(others);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String pid : ids) {
            Map<String, Object> node = effectiveNode(pid);
            if (node == null) {
                continue;
            }
            String role = (String) node.get("role");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", pid);
            m.put("name", node.get("name"));
            m.put("description", node.get("description") == null ? "" : node.get("description"));
            m.put("role", role);
            m.put("builtin", node.get("builtin") == null ? Boolean.TRUE : node.get("builtin"));
            m.put("version", node.get("version") == null ? 0L : node.get("version"));
            m.put("updated_at", node.get("updated_at") == null ? 0L : node.get("updated_at"));
            m.put("updated_by", node.get("updated_by") == null ? "" : node.get("updated_by"));
            m.put("active", activeId(role).equals(pid));
            m.put("modified", isModified(node));
            m.put("pending", pending.containsKey(pid));
            m.put("conflict", conflicts.containsKey(pid));
            out.add(m);
        }
        return out;
    }

    /** One prompt for the screen: its blocks in order, locked blocks with the shipped text (the desktop's get_prompt). */
    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> getPrompt(String promptId) {
        Map<String, Object> res = new LinkedHashMap<>();
        Map<String, Object> node = effectiveNode(promptId);
        if (node == null) {
            res.put("ok", false);
            res.put("message", "No such prompt.");
            return res;
        }
        String role = (String) node.get("role");
        Map<String, PromptTemplates.Block> ship;
        try {
            ship = shipped(role);
        } catch (PromptTemplateException e) {
            res.put("ok", false);
            res.put("message", e.getMessage());
            return res;
        }
        Map<String, Object> nodeBlocks = (Map<String, Object>) node.get("blocks");
        List<Map<String, Object>> blocks = new ArrayList<>();
        for (PromptTemplates.Entry entry : assembler.templates().layout(role)) {
            if (entry.isInsert()) {
                blocks.addAll(assembler.insertBlocks(role, nodeBlocks));
                continue;
            }
            PromptTemplates.Block sb = ship.get(entry.id);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("id", entry.id);
            b.put("title", PromptAssembler.titleFor(entry.id));
            b.put("default_text", sb.text);
            if (sb.locked) {
                b.put("kind", "locked");
                b.put("locked", true);
                b.put("text", sb.text);
                b.put("enabled", true);
                b.put("modified", false);
            } else {
                Map<String, Object> mine = (Map<String, Object>) nodeBlocks.get(entry.id);
                String text = mine == null ? sb.text : String.valueOf(mine.get("text"));
                boolean enabled = mine == null || !(mine.get("enabled") instanceof Boolean) || (Boolean) mine.get("enabled");
                b.put("kind", "layout");
                b.put("locked", false);
                b.put("text", text);
                b.put("enabled", enabled);
                b.put("modified", !stripNl(text).equals(stripNl(sb.text)) || !enabled);
            }
            blocks.add(b);
        }
        res.put("ok", true);
        res.put("id", promptId);
        res.put("name", node.get("name"));
        res.put("description", node.get("description") == null ? "" : node.get("description"));
        res.put("role", role);
        res.put("builtin", node.get("builtin") == null ? Boolean.TRUE : node.get("builtin"));
        res.put("version", node.get("version") == null ? 0L : node.get("version"));
        res.put("active", activeId(role).equals(promptId));
        res.put("pending", pending.containsKey(promptId));
        res.put("conflict", conflicts.containsKey(promptId));
        res.put("blocks", blocks);
        res.put("warnings", new ArrayList<Object>(warnings));
        return res;
    }

    /** The final text of any prompt with the placeholders filled and the token estimate; saves nothing, no AI tokens (the desktop's preview without changes). */
    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> preview(String promptId, PromptContext ctx) {
        Map<String, Object> res = new LinkedHashMap<>();
        Map<String, Object> node = effectiveNode(promptId);
        if (node == null) {
            res.put("ok", false);
            res.put("message", "No such prompt.");
            return res;
        }
        String role = (String) node.get("role");
        try {
            PromptBuilt built = assembler.buildNow(role, (Map<String, Object>) node.get("blocks"), promptId, fromCloud,
                    new ArrayList<>(warnings), ctx);
            res.putAll(built.asMap());
            res.put("ok", true);
            res.put("errors", new ArrayList<Object>());
            return res;
        } catch (PromptTemplateException e) {
            res.put("ok", false);
            res.put("message", e.getMessage());
            res.put("errors", new ArrayList<Object>(Collections.singletonList(e.getMessage())));
            return res;
        }
    }

    /** The sync state for the status line (the desktop's status()). */
    public synchronized Map<String, Object> status() {
        String state;
        if (!switchOn.getAsBoolean()) {
            state = "off";
        } else if (!configured.getAsBoolean()) {
            state = "no_firebase";
        } else if (!conflicts.isEmpty()) {
            state = "conflict";
        } else if (!pendingActive.isEmpty() || !pending.isEmpty()) {
            state = error.isEmpty() ? "pending" : "offline";
        } else if (!error.isEmpty()) {
            state = "offline";
        } else {
            state = fromCloud ? "synced" : "starting";
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", state);
        m.put("pending", (long) (pendingActive.size() + pending.size()));
        m.put("conflicts", new ArrayList<Object>(new java.util.TreeSet<String>(conflicts.keySet())));
        m.put("last_sync_ms", lastSyncMs);
        m.put("last_error", error);
        m.put("from_cloud", fromCloud);
        m.put("warnings", new ArrayList<Object>(warnings));
        return m;
    }

    /** Chooses which prompt a role uses; applies at once, the choice waits in {@link #flushActive} until it is sent. Returns the message for the owner, or null with ok=false text. */
    public synchronized String[] setActive(String role, String promptId) {
        Map<String, Object> node = promptId == null ? null : effectiveNode(promptId);
        if (!BUILTIN_IDS.containsKey(role) || node == null || !role.equals(node.get("role"))) {
            return new String[]{"false", "That prompt does not belong to this role."};
        }
        active.put(role, promptId);
        pendingActive.put(role, promptId);
        rev++;
        persist();
        return new String[]{"true", "Now in use."};
    }

    public synchronized int pendingActiveCount() {
        return pendingActive.size();
    }

    /** Sends the waiting "in use" choices to ksm/config/prompt_active. Blocking; a failure keeps them waiting and is recorded. */
    public void flushActive(CloudStore cloud) {
        Map<String, String> todo;
        synchronized (this) {
            if (pendingActive.isEmpty() || !switchOn.getAsBoolean() || !configured.getAsBoolean()) {
                return;
            }
            todo = new LinkedHashMap<>(pendingActive);
        }
        for (Map.Entry<String, String> e : todo.entrySet()) {
            try {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put(e.getKey(), e.getValue());
                cloud.update(ACTIVE_ROOT, m);
            } catch (RuntimeException ex) {
                synchronized (this) {
                    error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    rev++;
                }
                return;
            }
            synchronized (this) {
                if (e.getValue().equals(pendingActive.get(e.getKey()))) {
                    pendingActive.remove(e.getKey());
                }
                error = "";
                rev++;
                persist();
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------- editing (A17)

    /** Gives the store the online copy for saving. Every save, reset and delete below BLOCKS on the network: call them off the main thread. */
    public synchronized void attachCloud(CloudStore cloud, java.util.function.Supplier<String> who) {
        this.cloudStore = cloud;
        this.whoSupplier = who;
    }

    private synchronized boolean enabled() {
        return cloudStore != null && switchOn.getAsBoolean() && configured.getAsBoolean();
    }

    private static Map<String, Object> result(boolean ok, String message, String promptId, long version, boolean conflict,
                                              List<String> errors, List<String> warns) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("message", message);
        m.put("prompt_id", promptId == null ? "" : promptId);
        m.put("version", version);
        m.put("queued", false);
        m.put("conflict", conflict);
        m.put("errors", new ArrayList<Object>(errors != null ? errors : (ok ? new ArrayList<String>() : Collections.singletonList(message))));
        m.put("warnings", new ArrayList<Object>(warns == null ? new ArrayList<String>() : warns));
        return m;
    }

    private static Map<String, Object> fail(String message, String promptId) {
        return result(false, message, promptId, 0, false, null, null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopy(Map<String, Object> m) {
        return (Map<String, Object>) Json.parse(Json.stringify(m));
    }

    /** The live guard check for the editor (nothing saved). {@code changes}: {block id: {text?, enabled?, title?, order?} or null}. */
    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> validate(String promptId, Map<String, Object> changes) {
        Map<String, Object> node = effectiveNode(promptId);
        if (node == null) {
            return result(false, "No such prompt.", promptId, 0, false, Collections.singletonList("No such prompt."), null);
        }
        PromptAssembler.Applied a = assembler.applyChanges((String) node.get("role"), (Map<String, Object>) node.get("blocks"), changes);
        return result(a.errors.isEmpty(), a.errors.isEmpty() ? "" : a.errors.get(0), promptId, 0, false, a.errors, a.warnings);
    }

    /** Preview with the unsaved changes applied (saves nothing, no AI tokens). */
    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> preview(String promptId, Map<String, Object> changes, PromptContext ctx) {
        Map<String, Object> node = effectiveNode(promptId);
        if (node == null || changes == null || changes.isEmpty()) {
            return preview(promptId, ctx);
        }
        String role = (String) node.get("role");
        PromptAssembler.Applied a = assembler.applyChanges(role, (Map<String, Object>) node.get("blocks"), changes);
        Map<String, Object> res = new LinkedHashMap<>();
        if (!a.errors.isEmpty()) {
            res.put("ok", false);
            res.put("errors", new ArrayList<Object>(a.errors));
            res.put("warnings", new ArrayList<Object>(a.warnings));
            res.put("message", a.errors.get(0));
            return res;
        }
        try {
            List<String> warns = new ArrayList<>(a.warnings);
            for (String w : warnings) {
                if (!warns.contains(w)) {
                    warns.add(w);
                }
            }
            PromptBuilt built = assembler.buildNow(role, a.blocks, promptId, fromCloud, warns, ctx);
            res.putAll(built.asMap());
            res.put("ok", true);
            res.put("errors", new ArrayList<Object>());
            return res;
        } catch (PromptTemplateException e) {
            res.put("ok", false);
            res.put("message", e.getMessage());
            res.put("errors", new ArrayList<Object>(Collections.singletonList(e.getMessage())));
            return res;
        }
    }

    /** Guard rules over a whole node just before upload (the desktop's _guard_node). */
    @SuppressWarnings("unchecked")
    private List<String> guardNode(Map<String, Object> node) {
        List<String> errors = new ArrayList<>();
        String role = (String) node.get("role");
        int total = 0;
        for (Map.Entry<String, Object> e : ((Map<String, Object>) node.get("blocks")).entrySet()) {
            String kind = assembler.blockKind(role, e.getKey());
            if (kind.equals("locked") || kind.isEmpty()) {
                errors.add("'" + e.getKey() + "' is not an editable block.");
                continue;
            }
            String text = String.valueOf(((Map<String, Object>) e.getValue()).get("text"));
            PromptAssembler.Check c = assembler.checkText(role, text);
            for (String err : c.errors) {
                errors.add(PromptAssembler.titleFor(e.getKey()) + ": " + err);
            }
            total += PromptAssembler.length(text);
        }
        if (total > PromptAssembler.MAX_TOTAL_CHARS) {
            errors.add("The editable text adds up to " + total + " characters; the limit is " + PromptAssembler.MAX_TOTAL_CHARS + ".");
        }
        return errors;
    }

    /** Saves changes as a new version (a transaction that checks {@code version}). {@code baseVersion} null = the working version. Blocks; never throws. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> save(String promptId, Map<String, Object> changes, Long baseVersion, String note) {
        try {
            Map<String, Object> blocks;
            List<String> warns;
            synchronized (this) {
                Map<String, Object> node = effectiveNode(promptId);
                if (node == null) {
                    return fail("No such prompt.", promptId);
                }
                PromptAssembler.Applied a = assembler.applyChanges((String) node.get("role"),
                        (Map<String, Object>) node.get("blocks"), changes);
                if (!a.errors.isEmpty()) {
                    return result(false, "The prompt was not saved: " + a.errors.get(0), promptId, 0, false, a.errors, null);
                }
                blocks = a.blocks;
                warns = a.warnings;
            }
            return commit(promptId, blocks, baseVersion, note, warns, false, null, null);
        } catch (RuntimeException e) {
            return fail("The prompt was not saved (" + e.getClass().getSimpleName() + ").", promptId);
        }
    }

    /** A new custom prompt for a role, copied from {@code fromPrompt} (null: the built-in one) with {@code changes} applied. Not made active. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> saveAsNew(String role, String name, Map<String, Object> changes, String description,
                                         String fromPrompt, String note) {
        try {
            if (!BUILTIN_IDS.containsKey(role)) {
                return fail("Unknown prompt role.", "");
            }
            String nm = PyValue.strip(name == null ? "" : name);
            if (nm.isEmpty() || PromptAssembler.length(nm) > MAX_NAME_CHARS) {
                return fail("Give the prompt a name of 1 to " + MAX_NAME_CHARS + " characters.", "");
            }
            String desc = description == null ? "" : description;
            if (PromptAssembler.length(desc) > MAX_DESCRIPTION_CHARS) {
                return fail("The description is too long (at most " + MAX_DESCRIPTION_CHARS + " characters).", "");
            }
            Map<String, Object> blocks;
            List<String> warns;
            String newId;
            synchronized (this) {
                Map<String, Object> src = effectiveNode(fromPrompt == null || fromPrompt.isEmpty() ? BUILTIN_IDS.get(role) : fromPrompt);
                if (src == null || !role.equals(src.get("role"))) {
                    return fail("The prompt to copy from does not exist for this role.", "");
                }
                newId = TaskKeys.pushId(clock.millis(), Math::random);
                PromptAssembler.Applied a = assembler.applyChanges(role, deepCopy((Map<String, Object>) src.get("blocks")),
                        changes == null ? new LinkedHashMap<String, Object>() : changes);
                if (!a.errors.isEmpty()) {
                    return result(false, "The prompt was not saved: " + a.errors.get(0), "", 0, false, a.errors, null);
                }
                blocks = a.blocks;
                warns = a.warnings;
            }
            Map<String, Object> shell = new LinkedHashMap<>();
            shell.put("role", role);
            shell.put("builtin", Boolean.FALSE);
            shell.put("version", 0L);
            shell.put("name", nm);
            shell.put("description", desc);
            return commitNode(newId, shell, blocks, 0L, note == null || note.isEmpty() ? "Created" : note, warns, true, nm, desc);
        } catch (RuntimeException e) {
            return fail("The prompt was not saved (" + e.getClass().getSimpleName() + ").", "");
        }
    }

    /** Returns one block to its shipped text (extra: emptied; custom: removed), saved as a version. */
    public Map<String, Object> resetBlock(String promptId, String blockId) {
        String role;
        synchronized (this) {
            Map<String, Object> node = effectiveNode(promptId);
            if (node == null) {
                return fail("No such prompt.", promptId);
            }
            role = (String) node.get("role");
        }
        String kind = assembler.blockKind(role, blockId);
        Map<String, Object> ch = new LinkedHashMap<>();
        if (kind.equals("custom")) {
            ch.put(blockId, null);
            return save(promptId, ch, null, "Removed block " + blockId);
        }
        if (kind.equals("extra")) {
            ch.put(blockId, off("", true));
            return save(promptId, ch, null, "Reset extra instructions");
        }
        if (kind.equals("layout")) {
            try {
                ch.put(blockId, off(shipped(role).get(blockId).text, true));
            } catch (RuntimeException e) {
                return fail("The shipped text is not available.", promptId);
            }
            return save(promptId, ch, null, "Reset block " + blockId);
        }
        return fail("'" + blockId + "' is not an editable block.", promptId);
    }

    private static Map<String, Object> off(String text, boolean enabled) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("enabled", enabled);
        return m;
    }

    /** Returns a whole prompt to the shipped text: every block shipped and on, extra empty, custom blocks removed. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> resetPrompt(String promptId) {
        Map<String, Object> ch = new LinkedHashMap<>();
        synchronized (this) {
            Map<String, Object> node = effectiveNode(promptId);
            if (node == null) {
                return fail("No such prompt.", promptId);
            }
            String role = (String) node.get("role");
            Map<String, PromptTemplates.Block> ship;
            try {
                ship = shipped(role);
            } catch (PromptTemplateException e) {
                return fail(e.getMessage(), promptId);
            }
            for (String bid : assembler.editableLayoutIds(role)) {
                ch.put(bid, off(ship.get(bid).text, true));
            }
            ch.put(PromptAssembler.EXTRA_ID, off("", true));
            for (String bid : ((Map<String, Object>) node.get("blocks")).keySet()) {
                if (assembler.blockKind(role, bid).equals("custom")) {
                    ch.put(bid, null);
                }
            }
        }
        return save(promptId, ch, null, "Reset to the shipped text");
    }

    /** An id for a custom block the owner adds (starts with x-). */
    public String newBlockId() {
        return PromptAssembler.CUSTOM_PREFIX + TaskKeys.pushId(clock.millis(), Math::random);
    }

    private Map<String, Object> commit(String promptId, Map<String, Object> blocks, Long baseVersion, String note, List<String> warns,
                                       boolean create, String name, String description) {
        Map<String, Object> node;
        synchronized (this) {
            node = effectiveNode(promptId);
        }
        if (node == null) {
            return fail("No such prompt.", promptId);
        }
        return commitNode(promptId, node, blocks, baseVersion, note, warns, create, name, description);
    }

    public synchronized void setKeepVersions(java.util.function.IntSupplier keep) {
        this.keepVersions = keep;
    }

    private void noteError(Exception e) {
        synchronized (this) {
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            rev++;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> commitNode(String promptId, Map<String, Object> node, Map<String, Object> blocks, Long baseVersion,
                                           String note, List<String> warns, boolean create, String name, String description) {
        String n = note == null ? "" : cut(note, MAX_NOTE_CHARS);
        final Map<String, Object> next = new LinkedHashMap<>();
        final long base;
        final boolean pendCreate;
        CloudStore cloud;
        boolean online;
        boolean hadPending;
        synchronized (this) {
            long working = toLong(node.get("version"), 0);
            if (baseVersion != null && baseVersion != working && !create) {
                return result(false, "This prompt was changed since you opened it. Reload it and try again.", promptId, 0, true, null, null);
            }
            if (conflicts.containsKey(promptId)) {
                return result(false, "This prompt has an unresolved conflict. Choose 'keep mine' or 'take theirs' first.",
                        promptId, 0, true, null, null);
            }
            Pending pend = pending.get(promptId);
            hadPending = pend != null;
            base = create ? 0 : (pend != null ? pend.base : working);
            pendCreate = create || (pend != null && pend.create);
            if (pend == null && !create && name == null && Json.stringify(blocks).equals(Json.stringify(node.get("blocks")))) {
                return result(true, "Nothing changed.", promptId, working, false, null, warns);
            }
            next.put("name", name != null ? cut(name, MAX_NAME_CHARS) : node.get("name"));
            next.put("description", description != null ? cut(description, MAX_DESCRIPTION_CHARS)
                    : node.get("description") == null ? "" : node.get("description"));
            next.put("role", node.get("role"));
            next.put("builtin", node.get("builtin") == null ? Boolean.TRUE : node.get("builtin"));
            next.put("template_version", (long) assembler.templates().templateVersion());
            next.put("version", base + 1);
            next.put("updated_at", clock.millis());
            next.put("updated_by", whoSupplier.get());
            next.put("blocks", blocks);
            List<String> guard = guardNode(next);
            if (!guard.isEmpty()) {
                return result(false, "The prompt was not saved: " + guard.get(0), promptId, 0, false, guard, null);
            }
            online = enabled();
            cloud = cloudStore;
        }
        long newVersion = base + 1;
        boolean tried = false;
        if (online && !hadPending) {
            tried = true;
            Boolean committed;
            try {
                committed = writeNode(cloud, promptId, next, base, pendCreate);
            } catch (RuntimeException e) {                        // offline or refused: keep the work here
                noteError(e);
                committed = null;
            }
            if (committed != null && !committed) {
                refresh(cloud);                                   // somebody else saved first: bring in what is there now
                return result(false, "This prompt was changed elsewhere in the meantime, so your save was refused. "
                        + "Reload it and apply your change again.", promptId, 0, true, null, null);
            }
            if (committed != null) {
                synchronized (this) {
                    nodes.put(promptId, next);
                    error = "";
                    lastSyncMs = clock.millis();
                    rev++;
                    persist();
                }
                finishVersions(cloud, promptId, next, n);
                return result(true, "Saved as version " + newVersion + ".", promptId, newVersion, false, null, warns);
            }
        }
        synchronized (this) {                                     // not sent: work here and wait in the pending list
            Pending pd = pending.get(promptId);
            if (pd == null) {
                pd = new Pending();
                pending.put(promptId, pd);
            }
            pd.base = base;
            pd.node = next;
            pd.note = n;
            pd.stage = "node";
            pd.create = pendCreate;
            nodes.put(promptId, next);
            rev++;
            persist();
        }
        if (online && !tried) {
            flush(cloud);                                         // older work was already waiting: send it together, at once
            synchronized (this) {
                if (!pending.containsKey(promptId)) {
                    return result(true, "Saved as version " + newVersion + ".", promptId, newVersion, false, null, warns);
                }
                if (conflicts.containsKey(promptId)) {
                    Map<String, Object> r = result(true, "Saved here, but the prompt was changed elsewhere. Choose 'keep mine' or 'take theirs'.",
                            promptId, newVersion, true, null, warns);
                    r.put("queued", true);
                    return r;
                }
            }
        }
        String why = "Saved on this phone; it will be sent when the online copy is reachable.";
        synchronized (this) {
            if (!switchOn.getAsBoolean()) {
                why = "Saved on this phone only ('Keep prompts online' is off).";
            } else if (!configured.getAsBoolean()) {
                why = "Saved on this phone only (no Firebase is set up).";
            }
        }
        Map<String, Object> r = result(true, why, promptId, newVersion, false, null, warns);
        r.put("queued", true);
        return r;
    }

    /** The conditional write: only if the prompt still has the version we started from. Returns false when somebody else saved first. */
    private boolean writeNode(CloudStore cloud, String promptId, Map<String, Object> node, final long base, final boolean create) {
        final Map<String, Object> wire = deepCopy(node);
        wire.put("updated_at", CloudStore.SERVER_TIME);
        CloudStore.TxResult r = cloud.transaction(PROMPTS_ROOT + "/" + promptId, new CloudStore.TxFunction() {
            @Override
            @SuppressWarnings("unchecked")
            public Object apply(Object current) {
                if (!(current instanceof Map)) {
                    if (create || base == 0) {
                        return wire;
                    }
                    throw new TransactionAbort();                 // deleted elsewhere
                }
                if (create || toLong(((Map<String, Object>) current).get("version"), 0) != base) {
                    throw new TransactionAbort();
                }
                return wire;
            }
        });
        return r.committed;
    }

    /** After the node is committed: the history entry, then pruning. A failure keeps the work waiting at stage "version". */
    private void finishVersions(CloudStore cloud, String promptId, Map<String, Object> node, String note) {
        long version = toLong(node.get("version"), 0);
        try {
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("saved_at", CloudStore.SERVER_TIME);
            rec.put("saved_by", whoSupplier.get());
            rec.put("blocks", deepCopy((Map<String, Object>) node.get("blocks")));
            if (note != null && !note.isEmpty()) {
                rec.put("note", note);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(String.valueOf(version), rec);
            cloud.update(VERSIONS_ROOT + "/" + promptId, m);
        } catch (RuntimeException e) {
            noteError(e);
            synchronized (this) {
                Pending pd = new Pending();
                pd.base = version;
                pd.node = node;
                pd.note = note == null ? "" : note;
                pd.stage = "version";
                pd.create = false;
                pending.put(promptId, pd);
                persist();
            }
            return;
        }
        synchronized (this) {
            pending.remove(promptId);
            persist();
        }
        prune(cloud, promptId);
    }

    /** Deletes the oldest history entries beyond the number to keep; returns how many. Never throws. */
    private int prune(CloudStore cloud, String promptId) {
        try {
            int keep = keepVersions.getAsInt();
            List<Long> numbers = new ArrayList<>();
            for (String k : cloud.keys(VERSIONS_ROOT + "/" + promptId)) {
                if (k.matches("[0-9]+")) {
                    numbers.add(Long.parseLong(k));
                }
            }
            Collections.sort(numbers);
            List<Long> old = keep > 0 && numbers.size() > keep ? numbers.subList(0, numbers.size() - keep) : (keep > 0 ? new ArrayList<Long>() : numbers);
            if (old.isEmpty()) {
                return 0;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            for (Long k : old) {
                m.put(String.valueOf(k), null);
            }
            cloud.update(VERSIONS_ROOT + "/" + promptId, m);
            return old.size();
        } catch (RuntimeException e) {
            noteError(e);
            return 0;
        }
    }

    /** Reads the prompts from Firebase (one blocking call pair). Never throws. */
    public void refresh(CloudStore cloud) {
        try {
            Object prompts = cloud.get(PROMPTS_ROOT);
            Object act = cloud.get(ACTIVE_ROOT);
            applySnapshot(prompts, act);
        } catch (RuntimeException e) {
            noteError(e);
        }
    }

    /** Sends the saves and "in use" choices that wait (never a prompt with an unresolved conflict). Blocking; never throws. */
    @SuppressWarnings("unchecked")
    public void flush(CloudStore cloud) {
        synchronized (this) {
            if (!switchOn.getAsBoolean() || !configured.getAsBoolean() || flushing) {
                return;
            }
            flushing = true;
        }
        try {
            boolean broke = false;
            List<String> ids;
            synchronized (this) {
                ids = new ArrayList<>(pending.keySet());
            }
            for (String pid : ids) {
                Pending item;
                synchronized (this) {
                    item = pending.get(pid);
                    if (item == null || conflicts.containsKey(pid)) {
                        continue;
                    }
                }
                if (item.stage.equals("node")) {
                    List<String> errors = guardNode(item.node);
                    if (!errors.isEmpty()) {                      // never upload something the guard refuses now
                        noteError(new RuntimeException("A waiting prompt was not sent: " + errors.get(0)));
                        continue;
                    }
                    boolean committed;
                    try {
                        committed = writeNode(cloud, pid, item.node, item.base, item.create);
                    } catch (RuntimeException e) {
                        noteError(e);
                        broke = true;
                        break;
                    }
                    if (!committed) {
                        Object current;
                        try {
                            current = cloud.get(PROMPTS_ROOT + "/" + pid);
                        } catch (RuntimeException e) {
                            noteError(e);
                            broke = true;
                            break;
                        }
                        synchronized (this) {
                            conflicts.put(pid, current instanceof Map ? cleanNode(pid, current, new ArrayList<String>(), null) : null);
                            rev++;
                            persist();
                        }
                        continue;
                    }
                    synchronized (this) {
                        lastSyncMs = clock.millis();
                        error = "";
                    }
                }
                finishVersions(cloud, pid, item.node, item.note);
            }
            if (!broke) {
                flushActive(cloud);
            }
        } finally {
            synchronized (this) {
                flushing = false;
                rev++;
            }
        }
    }

    /** 'mine': upload my copy on top of what is there now. 'theirs': drop my copy and take what is online. Blocks. */
    public Map<String, Object> resolveConflict(String promptId, String keep) {
        CloudStore cloud;
        long version;
        synchronized (this) {
            Pending item = pending.get(promptId);
            if (!conflicts.containsKey(promptId) || item == null) {
                return fail("There is no conflict to settle for this prompt.", promptId);
            }
            Map<String, Object> theirs = conflicts.get(promptId);
            if ("theirs".equals(keep)) {
                pending.remove(promptId);
                conflicts.remove(promptId);
                if (theirs != null) {
                    nodes.put(promptId, theirs);
                } else {
                    nodes.remove(promptId);
                }
                rev++;
                persist();
                return result(true, "Took the online version.", promptId, theirs == null ? 0 : toLong(theirs.get("version"), 0),
                        false, null, null);
            }
            if (!"mine".equals(keep)) {
                return fail("Choose 'mine' or 'theirs'.", promptId);
            }
            long base = theirs == null ? 0 : toLong(theirs.get("version"), 0);
            item.base = base;
            item.create = theirs == null ? item.create : false;
            item.node = new LinkedHashMap<>(item.node);
            item.node.put("version", base + 1);
            item.stage = "node";
            nodes.put(promptId, item.node);
            conflicts.remove(promptId);
            rev++;
            persist();
            cloud = cloudStore;
        }
        if (cloud != null) {
            flush(cloud);
        }
        synchronized (this) {
            boolean still = pending.containsKey(promptId);
            version = nodes.get(promptId) == null ? 0 : toLong(nodes.get(promptId).get("version"), 0);
            Map<String, Object> r = result(true, "Kept my copy." + (still ? " It will be sent when the online copy is reachable." : ""),
                    promptId, version, conflicts.containsKey(promptId), null, null);
            r.put("queued", still);
            return r;
        }
    }

    /** The saved versions of a prompt, newest first: {ok, versions: [{n, saved_at, saved_by, note, chars}], message}. Blocks. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> history(String promptId) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("versions", new ArrayList<Object>());
        CloudStore cloud;
        synchronized (this) {
            cloud = enabled() ? cloudStore : null;
        }
        if (cloud == null) {
            res.put("ok", false);
            res.put("message", "History is kept online; it is not available now.");
            return res;
        }
        Object raw;
        try {
            raw = cloud.get(VERSIONS_ROOT + "/" + promptId);
        } catch (RuntimeException e) {
            noteError(e);
            res.put("ok", false);
            res.put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return res;
        }
        Map<String, Object> recs = new LinkedHashMap<>();
        if (raw instanceof List) {                                 // keys 1..N with no gaps come back as a list (index 0 empty)
            List<Object> l = (List<Object>) raw;
            for (int i = 0; i < l.size(); i++) {
                if (l.get(i) != null) {
                    recs.put(String.valueOf(i), l.get(i));
                }
            }
        } else if (raw instanceof Map) {
            recs = (Map<String, Object>) raw;
        }
        List<Map<String, Object>> versions = new ArrayList<>();
        for (Map.Entry<String, Object> e : recs.entrySet()) {
            if (!e.getKey().matches("[0-9]+") || !(e.getValue() instanceof Map)) {
                continue;
            }
            Map<String, Object> rec = (Map<String, Object>) e.getValue();
            long chars = 0;
            if (rec.get("blocks") instanceof Map) {
                for (Object b : ((Map<String, Object>) rec.get("blocks")).values()) {
                    if (b instanceof Map) {
                        Object t = ((Map<String, Object>) b).get("text");
                        chars += t == null ? 4 : PromptAssembler.length(String.valueOf(t));
                    }
                }
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("n", Long.parseLong(e.getKey()));
            v.put("saved_at", toLong(rec.get("saved_at"), 0));
            v.put("saved_by", rec.get("saved_by") == null ? "" : String.valueOf(rec.get("saved_by")));
            v.put("note", rec.get("note") == null ? "" : String.valueOf(rec.get("note")));
            v.put("chars", chars);
            versions.add(v);
        }
        Collections.sort(versions, new java.util.Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                return Long.compare((Long) b.get("n"), (Long) a.get("n"));
            }
        });
        res.put("ok", true);
        res.put("versions", new ArrayList<Object>(versions));
        res.put("message", "");
        return res;
    }

    /** Makes an old version the new working text (a NEW version; history is kept). Needs the online copy. Blocks. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> restore(String promptId, long version, String note) {
        try {
            CloudStore cloud;
            Map<String, Object> node;
            synchronized (this) {
                if (!enabled()) {
                    return fail("History is kept online. Turn on 'Keep prompts online' (and Firebase) to restore a version.", promptId);
                }
                node = effectiveNode(promptId);
                if (node == null) {
                    return fail("No such prompt.", promptId);
                }
                cloud = cloudStore;
            }
            Object rec;
            try {
                rec = cloud.get(VERSIONS_ROOT + "/" + promptId + "/" + version);
            } catch (RuntimeException e) {
                noteError(e);
                return fail("The online copy could not be reached.", promptId);
            }
            if (!(rec instanceof Map) || !(((Map<String, Object>) rec).get("blocks") instanceof Map)) {
                return fail("That version was not found.", promptId);
            }
            String role = (String) node.get("role");
            List<String> warns = new ArrayList<>();
            Map<String, Object> raw = new LinkedHashMap<>();
            raw.put("role", role);
            raw.put("blocks", ((Map<String, Object>) rec).get("blocks"));
            Map<String, Object> old;
            synchronized (this) {
                old = cleanNode(promptId, raw, warns, null);
            }
            if (old == null) {
                return fail("That version could not be read.", promptId);
            }
            Map<String, Object> blocks = deepCopy((Map<String, Object>) old.get("blocks"));
            Map<String, PromptTemplates.Block> ship = shipped(role);
            for (String bid : assembler.editableLayoutIds(role)) {
                if (!blocks.containsKey(bid)) {
                    blocks.put(bid, off(ship.get(bid).text, true));
                }
            }
            if (!blocks.containsKey(PromptAssembler.EXTRA_ID)) {
                blocks.put(PromptAssembler.EXTRA_ID, off("", true));
            }
            return commit(promptId, blocks, null, note == null || note.isEmpty() ? "Restored version " + version : note, warns, false, null, null);
        } catch (RuntimeException e) {
            return fail("The version was not restored (" + e.getClass().getSimpleName() + ").", promptId);
        }
    }

    /** Deletes a custom prompt and its history. Built-ins and the prompt a role uses cannot be deleted. Needs the online copy. Blocks. */
    public Map<String, Object> delete(String promptId) {
        CloudStore cloud;
        synchronized (this) {
            Map<String, Object> node = effectiveNode(promptId);
            if (node == null) {
                return fail("No such prompt.", promptId);
            }
            if (Boolean.TRUE.equals(node.get("builtin")) || BUILTIN_ROLE.containsKey(promptId)) {
                return fail("A built-in prompt cannot be deleted. Use 'Reset' to return it to the shipped text.", promptId);
            }
            String role = (String) node.get("role");
            if (activeId(role).equals(promptId) || promptId.equals(active.get(role))) {
                return fail("This prompt is in use. Choose another prompt for this role first.", promptId);
            }
            if (!enabled()) {
                return fail("Deleting needs the online copy: turn on 'Keep prompts online' and check the connection.", promptId);
            }
            cloud = cloudStore;
        }
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(promptId, null);
            cloud.update(PROMPTS_ROOT, m);
        } catch (RuntimeException e) {
            return fail("Could not delete: the online copy could not be reached.", promptId);
        }
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(promptId, null);
            cloud.update(VERSIONS_ROOT, m);
        } catch (RuntimeException e) {
            recordError(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());   // leftover history is harmless
        }
        synchronized (this) {
            nodes.remove(promptId);
            pending.remove(promptId);
            conflicts.remove(promptId);
            rev++;
            persist();
        }
        return result(true, "Deleted.", promptId, 0, false, null, null);
    }

    // ---------------------------------------------------------------------------------------------------- seeding

    /**
     * Writes the shipped editable blocks, the built-in prompts and the active choices into Firebase, ONLY where they do not exist yet
     * (a missing block of an older template is added too). Never overwrites. Returns the number of writes; may throw
     * {@link CloudException}.
     */
    @SuppressWarnings("unchecked")
    public int seed(CloudStore cloud, String who) {
        int written = 0;
        for (final String role : roles()) {
            final String pid = BUILTIN_IDS.get(role);
            Map<String, PromptTemplates.Block> shipped = new LinkedHashMap<>();
            for (PromptTemplates.Block b : assembler.templates().loadShipped(role)) {
                shipped.put(b.id, b);
            }
            final Map<String, Object> want = new LinkedHashMap<>();
            for (String bid : assembler.editableLayoutIds(role)) {
                Map<String, Object> blk = new LinkedHashMap<>();
                blk.put("text", shipped.get(bid).text);
                blk.put("enabled", Boolean.TRUE);
                want.put(bid, blk);
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("text", "");
            extra.put("enabled", Boolean.TRUE);
            want.put(PromptAssembler.EXTRA_ID, extra);
            final Map<String, Object> fresh = new LinkedHashMap<>();
            fresh.put("name", BUILTIN_NAMES.get(role));
            fresh.put("description", "");
            fresh.put("role", role);
            fresh.put("builtin", Boolean.TRUE);
            fresh.put("template_version", (long) assembler.templates().templateVersion());
            fresh.put("version", 0L);
            fresh.put("updated_at", CloudStore.SERVER_TIME);
            fresh.put("updated_by", who);
            fresh.put("blocks", want);
            final long tv = assembler.templates().templateVersion();
            CloudStore.TxResult r = cloud.transaction(PROMPTS_ROOT + "/" + pid, new CloudStore.TxFunction() {
                @Override
                public Object apply(Object current) {
                    if (!(current instanceof Map)) {
                        return fresh;
                    }
                    Map<String, Object> cur = (Map<String, Object>) current;
                    Map<String, Object> have = cur.get("blocks") instanceof Map
                            ? (Map<String, Object>) cur.get("blocks") : new LinkedHashMap<String, Object>();
                    Map<String, Object> added = new LinkedHashMap<>();
                    for (Map.Entry<String, Object> e : want.entrySet()) {
                        if (!have.containsKey(e.getKey())) {
                            added.put(e.getKey(), e.getValue());
                        }
                    }
                    if (added.isEmpty() && toLong(cur.get("template_version"), 1) >= tv) {
                        throw new TransactionAbort();
                    }
                    Map<String, Object> merged = new LinkedHashMap<>(cur);
                    Map<String, Object> blocks = new LinkedHashMap<>(have);
                    blocks.putAll(added);
                    merged.put("blocks", blocks);
                    merged.put("template_version", tv);
                    return merged;
                }
            });
            written += r.committed ? 1 : 0;
            if (cloud.get(ACTIVE_ROOT + "/" + role) == null) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put(role, pid);
                cloud.update(ACTIVE_ROOT, m);
                written++;
            }
        }
        return written;
    }
}
