package com.ksm.central.v2.core;

/** The desktop's ScreenAnalyzer.analyze (screen_analyzer.py): screen-scan prompt (+ optional question), one image call at temperature 0.2, one retry on a transient error. */
public final class ScanEngine {
    public static final double TEMPERATURE = 0.2;
    public static final String FALLBACK_PROMPT = "Look at this PC screenshot. List every visible app/window: its name, what it "
            + "does, and its key visible text. Only report what you can actually see.";
    public static final String MISSING_KEY = "GEMINI_API_KEY is not set. Add it in the SETTINGS tab.";

    /** Pause before the retry (a test passes a no-op). */
    public interface Sleeper {
        void sleep(long millis);
    }

    private final GeminiClient gemini;
    private final PromptStore prompts;
    private final SettingsRepository settings;
    private final Sleeper sleeper;

    public ScanEngine(GeminiClient gemini, PromptStore prompts, SettingsRepository settings, Sleeper sleeper) {
        this.gemini = gemini;
        this.prompts = prompts;
        this.settings = settings;
        this.sleeper = sleeper;
    }

    public boolean available() {
        return gemini.available();
    }

    /** prepare_image's size rule: only a wider image shrinks, to {@code maxWidth}, height cut like Python's int(). Returns {w, h}. */
    public static int[] targetSize(int width, int height, int maxWidth) {
        if (width > maxWidth) {
            double ratio = (double) maxWidth / width;
            return new int[] {maxWidth, (int) (height * ratio)};
        }
        return new int[] {width, height};
    }

    /** load_prompt: the screen_scan prompt, or the fallback when it is empty or cannot be built. */
    public String loadPrompt() {
        try {
            String t = PyValue.strip(prompts.build("screen_scan", new PromptContext(settings.get("USER_NAME"),
                    settings.get("ASSISTANT_NAME"), settings.get("USER_PROFILE"))).text);
            if (!t.isEmpty()) {
                return t;
            }
        } catch (RuntimeException e) {
            // fall through to the fallback prompt
        }
        return FALLBACK_PROMPT;
    }

    /** The text sent with the image (public so a test can check it). */
    public String query(String question) {
        String prompt = loadPrompt();
        String q = question == null ? "" : PyValue.strip(question);
        if (!q.isEmpty()) {
            prompt += "\n\nEXTRA QUESTION FROM THE USER (answer it after the main report):\n" + q;
        }
        return prompt;
    }

    /** Returns the answer text; throws {@link GroqClient.AiException} with a sentence for the owner. */
    public String analyze(byte[] jpeg, String question) {
        if (!gemini.available()) {
            throw new GroqClient.AiException(MISSING_KEY);
        }
        String prompt = query(question);
        String model = settings.get("SCREEN_MODEL_ID");
        String text = null;
        GroqClient.AiException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                text = gemini.generateWithImage(model, prompt, jpeg, TEMPERATURE);
                last = null;
                break;
            } catch (GroqClient.AiException e) {
                last = e;
                if (attempt == 1 && transientError(e.getMessage())) {
                    sleeper.sleep(1500);
                    continue;
                }
                break;
            }
        }
        if (last != null) {
            throw new GroqClient.AiException(friendly(last.getMessage(), model));
        }
        text = text == null ? "" : PyValue.strip(text);
        if (text.isEmpty()) {
            throw new GroqClient.AiException("The AI returned an empty answer (no reason given). Try again.");
        }
        return text;
    }

    static boolean transientError(String m) {
        String s = m == null ? "" : m;
        return s.contains("(503)") || s.contains("(500)") || s.contains("UNAVAILABLE") || s.contains("timed out") || s.contains("timeout");
    }

    /** _friendly_error, on the sentences GeminiHttpClient already makes. */
    static String friendly(String m, String model) {
        String s = m == null ? "unknown error" : m;
        if (s.contains("429") || s.contains("too many requests") || s.contains("RESOURCE_EXHAUSTED")) {
            return "Free-tier rate limit hit (too many requests per minute/day). "
                    + "Wait a minute and try again, or change the screen scan model in the SETTINGS tab.";
        }
        if (s.contains("(404)") || s.contains("NOT_FOUND")) {
            return "Model '" + model + "' was not found. Check the screen scan model in the SETTINGS tab. (" + cut(s, 160) + ")";
        }
        if (s.contains("refused the request") || s.contains("API_KEY") || s.contains("(401)") || s.contains("(403)")) {
            return "Gemini rejected the API key. Check the Gemini key in the SETTINGS tab.";
        }
        return "AI request failed: " + cut(s, 300);
    }

    private static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n);
    }
}
