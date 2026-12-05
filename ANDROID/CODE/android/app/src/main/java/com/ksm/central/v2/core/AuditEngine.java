package com.ksm.central.v2.core;

/** The desktop's StrategyOfficer: the assembled {@code audit} prompt, then the matrix JSON, one Gemini call at temperature 0.7. */
public final class AuditEngine {
    public static final String MISSING_KEY = "GEMINI_API_KEY is not set (or the 'google-genai' package isn't installed). "
            + "Add it in the SETTINGS tab to enable strategy audits.";
    public static final double TEMPERATURE = 0.7;

    private final GeminiClient gemini;
    private final PromptStore prompts;
    private final SettingsRepository settings;

    public AuditEngine(GeminiClient gemini, PromptStore prompts, SettingsRepository settings) {
        this.gemini = gemini;
        this.prompts = prompts;
        this.settings = settings;
    }

    public boolean available() {
        return gemini.available();
    }

    /** The text sent to Gemini (public so a test can compare it with Python's {@code full_query}). */
    public String query(String matrixJson) {
        String prompt = prompts.build("audit", new PromptContext(settings.get("USER_NAME"), settings.get("ASSISTANT_NAME"),
                settings.get("USER_PROFILE"))).text;
        return prompt + "\n\nHERE IS MY CURRENT MATRIX DATA:\n" + matrixJson;
    }

    public String run(String matrixJson) {
        if (!gemini.available()) {
            throw new GroqClient.AiException(MISSING_KEY);
        }
        String r = gemini.generate(settings.get("GEMINI_MODEL_ID"), query(matrixJson), TEMPERATURE);
        return r == null ? "" : r;
    }
}
