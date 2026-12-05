package com.ksm.central.v2.core;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** Helpers shared by the unit tests: an in-memory store, a fake codec and a resource reader. */
final class TestSupport {
    private TestSupport() {
    }

    static final class MapStore implements KeyValueStore {
        final Map<String, String> map = new HashMap<>();

        @Override
        public String get(String key) {
            return map.get(key);
        }

        @Override
        public void put(String key, String value) {
            map.put(key, value);
        }

        @Override
        public void remove(String key) {
            map.remove(key);
        }
    }

    /** Not real encryption: only proves that secrets are transformed before they are stored. */
    static final class FakeCodec implements SecretCodec {
        boolean failDecrypt = false;
        boolean failEncrypt = false;

        @Override
        public String encrypt(String plain) throws Exception {
            if (failEncrypt) {
                throw new Exception("keystore unavailable");
            }
            return "enc:" + Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String decrypt(String stored) throws Exception {
            if (failDecrypt) {
                throw new Exception("key lost");
            }
            return new String(Base64.getDecoder().decode(stored.substring(4)), StandardCharsets.UTF_8);
        }
    }

    static String resource(String name) throws IOException {
        try (InputStream in = TestSupport.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("missing test resource " + name);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static JSONObject json(String name) throws Exception {
        return new JSONObject(resource(name));
    }
}
