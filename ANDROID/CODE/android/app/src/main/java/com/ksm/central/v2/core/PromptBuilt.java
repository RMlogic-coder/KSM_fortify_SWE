package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A finished prompt for one role: the Java twin of {@code Built} in prompt_store.py. */
public final class PromptBuilt {
    public final String role;
    public final String text;
    public final String promptId;
    /** "shipped" (nothing edited in use), "firebase" or "cache". */
    public final String source;
    public final List<String> warnings;
    /** True when the self-check failed and the shipped default was used instead. */
    public final boolean fellBack;

    public PromptBuilt(String role, String text, String promptId, String source, List<String> warnings, boolean fellBack) {
        this.role = role;
        this.text = text;
        this.promptId = promptId == null ? "" : promptId;
        this.source = source;
        this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
        this.fellBack = fellBack;
    }

    /** Same keys and values as Python's {@code Built.as_dict()} ("chars" counts characters like Python's len, not UTF-16 units). */
    public Map<String, Object> asMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", role);
        m.put("text", text);
        m.put("prompt_id", promptId);
        m.put("source", source);
        m.put("warnings", new ArrayList<Object>(warnings));
        m.put("fell_back", fellBack);
        m.put("chars", (long) PromptAssembler.length(text));
        m.put("tokens", (long) PromptAssembler.estimateTokens(text));
        return m;
    }
}
