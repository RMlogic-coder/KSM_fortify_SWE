package com.ksm.central.v2.core;

import java.util.List;

/** What the chat needs from Groq (the Android class {@code cloud/GroqHttpClient} and the test fakes implement it). Blocking: call it from a background thread. */
public interface GroqClient {
    /** One chat message: role is "system" or "user". */
    final class Message {
        public final String role;
        public final String content;

        public Message(String role, String content) {
            this.role = role;
            this.content = content;
        }
    }

    /** True when a key is saved (nothing is asked from the network). */
    boolean available();

    /**
     * Sends the messages and returns the model's reply text.
     *
     * @param temperature null = the model's default (the chat pass), 0.1 for the strict task pass
     * @throws AiException with a sentence for the owner when the call failed
     */
    String complete(String model, List<Message> messages, Double temperature);

    /** The call failed; the message is safe to show (no key in it). */
    class AiException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public AiException(String message) {
            super(message);
        }
    }
}
