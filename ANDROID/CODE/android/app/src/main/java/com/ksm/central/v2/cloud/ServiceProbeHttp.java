package com.ksm.central.v2.cloud;

import com.ksm.central.v2.core.Json;
import com.ksm.central.v2.core.ServiceProbe;
import com.ksm.central.v2.core.SettingsRepository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The real {@link ServiceProbe} (A13.1): GET requests that list or read only (no prompt, no tokens; 15 s timeout). Blocking: background thread. The Firebase check reuses {@link ConnectionTest}. */
public final class ServiceProbeHttp implements ServiceProbe {
    private final CloudClient cloud;
    private final AuthManager auth;
    private final SettingsRepository settings;

    public ServiceProbeHttp(CloudClient cloud, AuthManager auth, SettingsRepository settings) {
        this.cloud = cloud;
        this.auth = auth;
        this.settings = settings;
    }

    @Override
    public List<String> groqModels(String key) throws Exception {
        String body = get("https://api.groq.com/openai/v1/models", "Authorization", "Bearer " + key);
        List<String> ids = new ArrayList<>();
        Object data = ((Map<?, ?>) Json.parse(body)).get("data");
        if (data instanceof List) {
            for (Object o : (List<?>) data) {
                if (o instanceof Map && ((Map<?, ?>) o).get("id") != null) {
                    ids.add(String.valueOf(((Map<?, ?>) o).get("id")));
                }
            }
        }
        return ids;
    }

    @Override
    public boolean geminiHasModel(String key, String model) throws Exception {
        try {
            get("https://generativelanguage.googleapis.com/v1beta/models/" + URLEncoder.encode(model, "UTF-8"), "x-goog-api-key", key);
            return true;
        } catch (IOException e) {
            String low = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (low.contains("http 404") || low.contains("not_found") || low.contains("not found")) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public String firebaseCheck() throws Exception {
        final StringBuilder last = new StringBuilder();
        final CountDownLatch done = new CountDownLatch(1);
        ConnectionTest.run(cloud, auth, new Consumer<String>() {
            @Override
            public void accept(String text) {
                String[] lines = text.split("\n");
                String tail = lines[lines.length - 1];
                if (!tail.startsWith("\u2026")) {   // "…" lines are progress; the last report ends in a result line
                    last.setLength(0);
                    last.append(text);
                    done.countDown();
                }
            }
        });
        if (!done.await(30, TimeUnit.SECONDS)) {
            throw new IOException("Firebase timed out");
        }
        for (String line : last.toString().split("\n")) {
            if (line.startsWith("\u2717")) {
                throw new SetupProblem(line.substring(1).trim());
            }
        }
        String id = settings.get("FIREBASE_PROJECT_ID").trim();
        return id.isEmpty() ? "(unknown)" : id;
    }

    private static String get(String url, String header, String value) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod("GET");
            c.setConnectTimeout(15_000);
            c.setReadTimeout(15_000);
            c.setRequestProperty(header, value);
            int code = c.getResponseCode();
            String text = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code >= 400) {
                throw new IOException("HTTP " + code + ": " + (text.length() > 200 ? text.substring(0, 200) : text));
            }
            return text;
        } finally {
            c.disconnect();
        }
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
