package com.ksm.central.v2.core;

/** What the strategy audit needs from Gemini (the Android class cloud/GeminiHttpClient and the test fakes implement it). Blocking: call it from a background thread. */
public interface GeminiClient {
    /** True when a key is saved (nothing is asked from the network). */
    boolean available();

    /** Sends one prompt and returns the reply text. Throws {@link GroqClient.AiException} with a sentence for the owner when the call failed. */
    String generate(String model, String prompt, double temperature);

    /** Sends one JPEG image and a prompt (A12, screen scan). Default: not supported (test fakes for text only need not implement it). */
    default String generateWithImage(String model, String prompt, byte[] jpeg, double temperature) {
        throw new GroqClient.AiException("This Gemini client cannot read images.");
    }
}
