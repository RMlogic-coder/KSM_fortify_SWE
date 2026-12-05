package com.ksm.central.v2.cloud;

import com.ksm.central.v2.core.GeminiClient;
import com.ksm.central.v2.core.GroqClient.AiException;
import com.ksm.central.v2.core.Json;
import com.ksm.central.v2.core.LogScrubber;
import com.ksm.central.v2.core.SettingsRepository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The real {@link GeminiClient}: one HTTPS call to the Gemini generateContent endpoint (key in a header, never in the URL). Blocks: call it from a background thread. */
public final class GeminiHttpClient implements GeminiClient {
    private static final String BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    private final SettingsRepository settings;

    public GeminiHttpClient(SettingsRepository settings) {
        this.settings = settings;
    }

    @Override
    public boolean available() {
        return !settings.get("GEMINI_API_KEY").trim().isEmpty();
    }

    @Override
    public String generate(String model, String prompt, double temperature) {
        return call(model, prompt, null, temperature);
    }

    @Override
    public String generateWithImage(String model, String prompt, byte[] jpeg, double temperature) {
        return call(model, prompt, jpeg, temperature);
    }

    private String call(String model, String prompt, byte[] jpeg, double temperature) {
        String key = settings.get("GEMINI_API_KEY").trim();
        if (key.isEmpty()) {
            throw new AiException("GEMINI_API_KEY is not set. Add it in Settings to enable strategy audits and screen scans.");
        }
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("text", prompt);
        List<Object> parts = new ArrayList<>();
        if (jpeg != null) {   // the image first, then the prompt (as the desktop sends it)
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("mime_type", "image/jpeg");
            data.put("data", java.util.Base64.getEncoder().encodeToString(jpeg));
            Map<String, Object> img = new LinkedHashMap<>();
            img.put("inline_data", data);
            parts.add(img);
        }
        parts.add(part);
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("parts", parts);
        List<Object> contents = new ArrayList<>();
        contents.add(content);
        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("temperature", temperature);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contents", contents);
        body.put("generationConfig", gen);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + URLEncoder.encode(model, "UTF-8") + ":generateContent").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(20_000);
            c.setReadTimeout(120_000);
            c.setDoOutput(true);
            c.setRequestProperty("x-goog-api-key", key);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = c.getOutputStream()) {
                out.write(Json.stringify(body).getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            String text = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code >= 400) {
                throw new AiException(explain(code, text));
            }
            Object cands = ((Map<?, ?>) Json.parse(text)).get("candidates");
            Object first = ((List<?>) cands).get(0);
            Object ps = ((Map<?, ?>) ((Map<?, ?>) first).get("content")).get("parts");
            StringBuilder sb = new StringBuilder();
            for (Object p : (List<?>) ps) {
                Object t = ((Map<?, ?>) p).get("text");
                if (t != null) {
                    sb.append(t);
                }
            }
            return sb.toString();
        } catch (AiException e) {
            throw e;
        } catch (IOException e) {
            throw new AiException("Could not reach Gemini. Check the internet connection.");
        } catch (RuntimeException e) {
            throw new AiException("Gemini sent an answer the app could not read (it may have been blocked).");
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private String explain(int code, String text) {
        String detail = "";
        try {
            Object err = ((Map<?, ?>) Json.parse(text)).get("error");
            if (err instanceof Map && ((Map<?, ?>) err).get("message") != null) {
                detail = String.valueOf(((Map<?, ?>) err).get("message"));
            }
        } catch (RuntimeException ignored) {
            // not JSON
        }
        String base = code == 400 || code == 403 ? "Gemini refused the request (check the API key and model in Settings)."
                : code == 429 ? "Gemini says too many requests; wait a moment and try again."
                : "Gemini returned an error (" + code + ").";
        return LogScrubber.redact(detail.isEmpty() ? base : base + " " + detail, settings.secretValues());
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = s.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
