package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Executor;

/**
 * The "Test" buttons of the Settings screen: the Java twin of the desktop's settings_tests.py (same statuses and sentences) plus the single-flight
 * runner of WebAPI.settings_test. Tests only read; the key never leaves in a result.
 */
public final class ServiceTests {
    public static final List<String> SERVICES = Collections.unmodifiableList(Arrays.asList("groq", "gemini", "firebase"));

    /** {service, status "pass"|"fail"|"warn"|"skip", message, detail, ms}. */
    public static final class Result {
        public final String service;
        public final String status;
        public final String message;
        public final String detail;
        public final long ms;

        Result(String service, String status, String message, String detail, long ms) {
            this.service = service;
            this.status = status;
            this.message = message;
            this.detail = detail;
            this.ms = ms;
        }

        Result with(String newMessage, String newDetail) {
            return new Result(service, status, newMessage, newDetail, ms);
        }
    }

    private final SettingsRepository settings;
    private final ServiceProbe probe;
    private final Executor executor;
    private final Object lock = new Object();
    private final Map<String, Boolean> running = new LinkedHashMap<>();
    private final Map<String, Result> results = new LinkedHashMap<>();

    public ServiceTests(SettingsRepository settings, ServiceProbe probe, Executor executor) {
        this.settings = settings;
        this.probe = probe;
        this.executor = executor;
    }

    // ---- the single-flight runner (WebAPI.settings_test / settings_test_status)

    /** Starts a test in the background. {@code overrides} are unsaved form values (only known setting keys count). Returns "" when started, else the reason. */
    public String start(final String service, final Map<String, String> overrides) {
        if (!SERVICES.contains(service)) {
            return "Unknown service: " + service;
        }
        synchronized (lock) {
            if (Boolean.TRUE.equals(running.get(service))) {
                return "A test for this service is already running.";
            }
            running.put(service, Boolean.TRUE);
        }
        final Map<String, String> ov = knownOverrides(overrides);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                Result r;
                try {
                    r = ServiceTests.this.run(service, ov);
                } catch (RuntimeException e) {
                    r = new Result(service, "fail", scrub("Test crashed: " + e.getMessage(), secretValues(ov)), "", 0);
                }
                synchronized (lock) {
                    results.put(service, r);
                    running.put(service, Boolean.FALSE);
                }
            }
        });
        return "";
    }

    public boolean isRunning(String service) {
        synchronized (lock) {
            return Boolean.TRUE.equals(running.get(service));
        }
    }

    /** The last finished result of a service, or null. */
    public Result last(String service) {
        synchronized (lock) {
            return results.get(service);
        }
    }

    private Map<String, String> knownOverrides(Map<String, String> in) {
        Map<String, String> out = new LinkedHashMap<>();
        if (in != null) {
            for (Map.Entry<String, String> e : in.entrySet()) {
                if (SettingDefs.find(e.getKey()) != null) {
                    out.put(e.getKey(), e.getValue());
                }
            }
        }
        return out;
    }

    // ---- run_test

    /** Runs one test now (blocking). Unsaved values win over saved ones. */
    public Result run(String service, Map<String, String> overrides) {
        final Map<String, String> ov = new LinkedHashMap<>();
        if (overrides != null) {
            for (Map.Entry<String, String> e : overrides.entrySet()) {
                String v = e.getValue() == null ? "" : PyValue.strip(e.getValue());
                if (!v.isEmpty()) {
                    ov.put(e.getKey(), v);
                }
            }
        }
        Getter get = new Getter() {
            @Override
            public String get(String key) {
                return ov.containsKey(key) ? ov.get(key) : settings.get(key);
            }
        };
        Result r;
        if ("groq".equals(service)) {
            r = testGroq(get);
        } else if ("gemini".equals(service)) {
            r = testGemini(get);
        } else if ("firebase".equals(service)) {
            r = testFirebase();
        } else {
            return new Result(service, "fail", "Unknown service: " + service, "", 0);
        }
        List<String> secrets = new ArrayList<>();
        for (String k : SettingDefs.secretKeys()) {
            secrets.add(get.get(k));
        }
        return r.with(scrub(r.message, secrets), scrub(r.detail, secrets));
    }

    private interface Getter {
        String get(String key);
    }

    private List<String> secretValues(Map<String, String> ov) {
        List<String> s = new ArrayList<>(settings.secretValues());
        s.addAll(ov.values());
        return s;
    }

    /** Removes saved secrets and any typed-but-unsaved value (4 characters or more), then key-shaped text. */
    static String scrub(String text, List<String> secrets) {
        String out = text == null ? "" : text;
        for (String s : secrets) {
            if (s != null && s.length() >= 4) {
                out = out.replace(s, "***");
            }
        }
        return LogScrubber.redact(out, null);
    }

    private static long since(long t0) {
        return (System.nanoTime() - t0) / 1000000L;
    }

    /** Turns a failure into a one-line, human reason (no secrets). */
    public static String explainError(String service, Exception err) {
        String msg = err.getMessage() == null ? err.getClass().getSimpleName() : err.getMessage();
        String low = msg.toLowerCase(java.util.Locale.ROOT);
        String name = "groq".equals(service) ? "Groq" : "gemini".equals(service) ? "Gemini" : "firebase".equals(service) ? "Firebase" : service;
        if (msg.contains("401") || msg.contains("403") || low.contains("invalid api key") || low.contains("api_key_invalid")
                || low.contains("permission") || low.contains("unauthorized") || low.contains("unauthenticated")) {
            return name + " rejected the key. Check it was copied completely and is still active.";
        }
        if (msg.contains("429") || low.contains("rate limit") || low.contains("resource_exhausted") || low.contains("quota")) {
            return name + " says you are over the rate limit or quota. The key itself may be fine; try again later.";
        }
        if (msg.contains("404") || low.contains("not found") || low.contains("not_found")) {
            return name + " could not find that model. Check the model name.";
        }
        for (String w : new String[] {"connection", "timed out", "timeout", "name or service", "network", "getaddrinfo", "ssl", "unable to resolve", "failed to connect"}) {
            if (low.contains(w)) {
                return "Could not reach " + name + ". Check your internet connection (or proxy).";
            }
        }
        return name + " test failed: " + (msg.length() > 200 ? msg.substring(0, 200) : msg);
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static String msgOf(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    // ---- Groq

    private Result testGroq(Getter get) {
        long t0 = System.nanoTime();
        String key = get.get("GROQ_API_KEY");
        if (key.isEmpty()) {
            return new Result("groq", "skip", "No Groq key yet. Paste one first.", "", 0);
        }
        String model = get.get("GROQ_MODEL_ID");
        List<String> ids;
        try {
            ids = probe.groqModels(key);
        } catch (Exception e) {
            return new Result("groq", "fail", explainError("groq", e), cut(msgOf(e), 300), since(t0));
        }
        if (!model.isEmpty() && ids != null && !ids.isEmpty() && !ids.contains(model)) {
            List<String> sorted = new ArrayList<>(new TreeSet<>(ids));
            return new Result("groq", "warn", "Key works, but model '" + model + "' is not in your list. Chat will fail until you change the model.",
                    "Available examples: " + join(sorted.subList(0, Math.min(6, sorted.size()))), since(t0));
        }
        boolean any = ids != null && !ids.isEmpty();
        return new Result("groq", "pass", any ? "Key works. Model '" + model + "' is available." : "Key works.", "", since(t0));
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(l.get(i));
        }
        return sb.toString();
    }

    // ---- Gemini

    private Result testGemini(Getter get) {
        long t0 = System.nanoTime();
        String key = get.get("GEMINI_API_KEY");
        if (key.isEmpty()) {
            return new Result("gemini", "skip", "No Gemini key yet. Paste one first.", "", 0);
        }
        List<String> missing = new ArrayList<>();
        try {
            String[][] pairs = {{"Strategy model", "GEMINI_MODEL_ID"}, {"Screen scan model", "SCREEN_MODEL_ID"}};
            for (String[] p : pairs) {
                String id = get.get(p[1]);
                if (!id.isEmpty() && !probe.geminiHasModel(key, id)) {
                    missing.add(p[0] + " '" + id + "'");
                }
            }
        } catch (Exception e) {
            return new Result("gemini", "fail", explainError("gemini", e), cut(msgOf(e), 300), since(t0));
        }
        if (!missing.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < missing.size(); i++) {
                sb.append(i == 0 ? "" : "; ").append(missing.get(i));
            }
            return new Result("gemini", "warn", "Key works, but not found: " + sb + ". Fix the model name.", "", since(t0));
        }
        return new Result("gemini", "pass", "Key works. Both models are available.", "", since(t0));
    }

    // ---- Firebase (the phone signs in with the app's own values instead of a service-account file)

    private Result testFirebase() {
        long t0 = System.nanoTime();
        try {
            String project = probe.firebaseCheck();
            return new Result("firebase", "pass", "Connected to project '" + project + "'.", "", since(t0));
        } catch (ServiceProbe.SetupProblem e) {
            return new Result("firebase", "fail", msgOf(e), "", since(t0));
        } catch (Exception e) {
            return new Result("firebase", "fail", explainError("firebase", e), cut(msgOf(e), 300), since(t0));
        }
    }
}
