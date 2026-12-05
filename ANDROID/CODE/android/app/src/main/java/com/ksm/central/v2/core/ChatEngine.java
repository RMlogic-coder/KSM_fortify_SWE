package com.ksm.central.v2.core;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The two AI passes of the desktop's {@code AIAssistant} (chat, then the strict task extraction), prompts from the {@link PromptStore}. */
public final class ChatEngine {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    private final GroqClient groq;
    private final PromptStore prompts;
    private final SettingsRepository settings;

    public ChatEngine(GroqClient groq, PromptStore prompts, SettingsRepository settings) {
        this.groq = groq;
        this.prompts = prompts;
        this.settings = settings;
    }

    public boolean available() {
        return groq.available();
    }

    private String prompt(String role) {
        return prompts.build(role, new PromptContext(settings.get("USER_NAME"), settings.get("ASSISTANT_NAME"),
                settings.get("USER_PROFILE"))).text;
    }

    /** Phase 1: the reply to the running conversation ({@code "User: ..."} / {@code "AI: ..."} lines) with the matrix JSON. */
    public String chat(List<String> sessionHistory, String matrixJson) {
        List<GroqClient.Message> messages = new ArrayList<>();
        messages.add(new GroqClient.Message("system", prompt("chat") + "\n\n[CURRENT_MATRIX_DATA]\n"
                + (matrixJson == null || matrixJson.isEmpty() ? "[]" : matrixJson)));
        messages.add(new GroqClient.Message("user", "Full Conversation History:\n" + String.join("\n", sessionHistory)));
        return nz(groq.complete(settings.get("GROQ_MODEL_ID"), messages, null));
    }

    public boolean replyContainsTrigger(String reply) {
        // Python tests plain `phrase in reply.lower()`. Some models write the phrase with a non-breaking or other odd space, which that test
        // misses. The phone is tolerant: any run of Unicode spaces / zero-width marks counts as one space (A20 fix after the first phone run).
        return squash(reply).contains(squash(prompts.triggerPhrase()));
    }

    /** Phase 2: the low-temperature pass; returns the model's raw structured text (give it to {@link TaskParser#parse}). */
    public String validateAndExtract(String fullSessionContext, String matrixJson, LocalDateTime now) {
        String payload = prompt("task_extraction") + "\n\n[LIVE SYSTEM INFO]\ncurrent date :- " + now.format(DATE)
                + "\ncurrent time :- " + now.format(TIME) + "\n\n[EXISTING MATRIX TASKS]\n"
                + (matrixJson == null || matrixJson.isEmpty() ? "No tasks in matrix." : matrixJson)
                + "\n\n{FULL_SESSION_CONTEXT: \"" + fullSessionContext + "\"}\n";
        List<GroqClient.Message> messages = new ArrayList<>();
        messages.add(new GroqClient.Message("user", payload));
        return nz(groq.complete(settings.get("GROQ_MODEL_ID"), messages, 0.1));
    }

    private static String squash(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s\\u00a0\\u1680\\u2000-\\u200f\\u2028\\u2029\\u202f\\u205f\\u2060\\u3000\\ufeff]+", " ");
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
