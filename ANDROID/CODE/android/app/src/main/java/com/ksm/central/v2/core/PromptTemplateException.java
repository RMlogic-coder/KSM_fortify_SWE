package com.ksm.central.v2.core;

/** A prompt template that cannot be used (the Java twin of Python's PromptTemplateError); the message can be shown to the owner. */
public final class PromptTemplateException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public PromptTemplateException(String message) {
        super(message);
    }
}
