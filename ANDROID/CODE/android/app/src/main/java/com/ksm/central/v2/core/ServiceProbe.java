package com.ksm.central.v2.core;

import java.util.List;

/** The read-only network checks behind the Settings Test buttons (A13.1). Blocking; the Android class cloud/ServiceProbeHttp implements it, tests use fakes. Never send prompt text. */
public interface ServiceProbe {
    /** The model ids Groq lists for this key. Throws with the HTTP status or network wording in the message (see {@link ServiceTests#explainError}). */
    List<String> groqModels(String key) throws Exception;

    /** True when Gemini knows the model; false on "not found"; any other failure throws. */
    boolean geminiHasModel(String key, String model) throws Exception;

    /** Signs in and reads a shallow Firebase key; returns the project id. Throws {@link SetupProblem} when the app is not set up for Firebase. */
    String firebaseCheck() throws Exception;

    /** A message for the owner about missing Firebase setup (shown as a failed test). */
    class SetupProblem extends Exception {
        private static final long serialVersionUID = 1L;

        public SetupProblem(String message) {
            super(message);
        }
    }
}
