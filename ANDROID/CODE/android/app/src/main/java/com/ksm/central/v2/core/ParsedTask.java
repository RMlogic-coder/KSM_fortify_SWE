package com.ksm.central.v2.core;

/** One task the model described: the Java twin of {@code ParsedTask} in ai_assistant.py. {@code expectedAt} is {@code YYYY-MM-DD HH:MM:SS} as Python keeps it (not zero-padded when the model did not pad it). */
public final class ParsedTask {
    public final String title;
    public final int importance;
    public final int urgency;
    public final String expectedAt;
    public final String reasoning;

    public ParsedTask(String title, int importance, int urgency, String expectedAt, String reasoning) {
        this.title = title;
        this.importance = importance;
        this.urgency = urgency;
        this.expectedAt = expectedAt;
        this.reasoning = reasoning;
    }
}
