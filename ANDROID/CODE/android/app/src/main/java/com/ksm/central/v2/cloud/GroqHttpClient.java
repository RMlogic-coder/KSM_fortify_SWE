package com.ksm.central.v2.cloud;

import com.ksm.central.v2.core.GroqClient;
import com.ksm.central.v2.core.Json;
import com.ksm.central.v2.core.LogScrubber;
import com.ksm.central.v2.core.SettingsRepository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The real {@link GroqClient}: one HTTPS call to Groq's OpenAI-compatible endpoint. Thin; blocks, so call it from a background thread. */
public final class GroqHttpClient implements GroqClient {
    private static final String URL_TEXT = "https://api.groq.com/openai/v1/chat/completions";
    private static final int TIMEOUT_MS = 60_000;
    private final SettingsRepository settings;

    public GroqHttpClient(SettingsRepository settings) {
        this.settings = settings;
    }

    @Override
    public boolean available() {
        return !settings.get("GROQ_API_KEY").trim().isEmpty();
    }

    @Override
    public String complete(String model, List<Message> messages, Double temperature) {
        String key = settings.get("GROQ_API_KEY").trim();
        if (key.isEmpty()) {
            throw new AiException("GROQ_API_KEY is not set. Add it in Settings to enable the AI assistant.");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        java.util.List<Object> msgs = new java.util.ArrayList<>();
        for (Message m : messages) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("role", m.role);
            o.put("content", m.content);
            msgs.add(o);
        }
        body.put("messages", msgs);
        if (temperature != null) {
            body.put("temperature", temperature);
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(URL_TEXT).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(20_000);
            c.setReadTimeout(TIMEOUT_MS);
            c.setDoOutput(true);
            c.setRequestProperty("Authorization", "Bearer " + key);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = c.getOutputStream()) {
                out.write(Json.stringify(body).getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            String text = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code >= 400) {
                throw new AiException(explain(code, text));
            }
            Object parsed = Json.parse(text);
            Object choices = ((Map<?, ?>) parsed).get("choices");
            Object first = ((List<?>) choices).get(0);
            Object content = ((Map<?, ?>) ((Map<?, ?>) first).get("message")).get("content");
            return content == null ? "" : String.valueOf(content);
        } catch (AiException e) {
            throw e;
        } catch (IOException e) {
            throw new AiException("Could not reach Groq. Check the internet connection.");
        } catch (RuntimeException e) {
            throw new AiException("Groq sent an answer the app could not read.");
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
            // the body was not JSON
        }
        String base = code == 401 ? "Groq refused the API key (check it in Settings)."
                : code == 429 ? "Groq says too many requests; wait a moment and try again."
                : "Groq returned an error (" + code + ").";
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
