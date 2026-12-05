package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every setting of the app. The first block is the desktop's schema copied exactly (generated from settings_store.py,
 * see PythonSettingDefs); the second block holds the five values only the phone needs to reach Firebase
 * (the desktop uses a service-account file for that).
 */
public final class SettingDefs {
    public static final String THEME = "THEME";
    public static final String LOG_LEVEL = "LOG_LEVEL";
    public static final String GROQ_API_KEY = "GROQ_API_KEY";
    public static final String GEMINI_API_KEY = "GEMINI_API_KEY";
    public static final String ENABLE_FIREBASE = "ENABLE_FIREBASE";
    public static final String FIREBASE_DATABASE_URL = "FIREBASE_DATABASE_URL";
    public static final String FIREBASE_API_KEY = "FIREBASE_API_KEY";
    public static final String FIREBASE_APP_ID = "FIREBASE_APP_ID";
    public static final String FIREBASE_PROJECT_ID = "FIREBASE_PROJECT_ID";
    public static final String FIREBASE_AUTH_EMAIL = "FIREBASE_AUTH_EMAIL";
    public static final String FIREBASE_AUTH_PASSWORD = "FIREBASE_AUTH_PASSWORD";

    public static final List<SettingGroup> GROUPS;
    public static final List<SettingDef> ALL;
    private static final Map<String, SettingDef> BY_KEY = new LinkedHashMap<>();

    static {
        GROUPS = PythonSettingDefs.groups();
        List<SettingDef> all = new ArrayList<>(PythonSettingDefs.settings());

        all.add(SettingDef.of(FIREBASE_API_KEY, "Firebase API key", "firebase")
                .help("From google-services.json (current_key). Public by design; the database rules are the protection.")
                .restart(true).service("firebase").placeholder("AIza...")
                .scope(SettingDef.SCOPE_LOCAL).androidOnly(true).build());
        all.add(SettingDef.of(FIREBASE_APP_ID, "Firebase app id", "firebase")
                .help("From google-services.json (mobilesdk_app_id), like 1:1234567890:android:abcdef.")
                .restart(true).service("firebase").placeholder("1:123456789012:android:...")
                .scope(SettingDef.SCOPE_LOCAL).androidOnly(true).build());
        all.add(SettingDef.of(FIREBASE_PROJECT_ID, "Firebase project id", "firebase")
                .help("From google-services.json (project_id).")
                .restart(true).service("firebase")
                .scope(SettingDef.SCOPE_LOCAL).androidOnly(true).build());
        all.add(SettingDef.of(FIREBASE_AUTH_EMAIL, "Sign-in email", "firebase")
                .help("The owner account you created in the Firebase console (Authentication, Email/Password).")
                .restart(true).service("firebase").placeholder("you@example.com")
                .scope(SettingDef.SCOPE_LOCAL).androidOnly(true).build());
        all.add(SettingDef.of(FIREBASE_AUTH_PASSWORD, "Sign-in password", "firebase")
                .kind(SettingDef.KIND_SECRET)
                .help("Kept encrypted on this phone, never sent to Firebase as a setting.")
                .restart(true).service("firebase")
                .scope(SettingDef.SCOPE_SECRET).androidOnly(true).build());

        ALL = Collections.unmodifiableList(all);
        for (SettingDef d : ALL) {
            if (BY_KEY.put(d.key, d) != null) {
                throw new IllegalStateException("Duplicate setting key: " + d.key);
            }
        }
    }

    private SettingDefs() {
    }

    /** The definition of a key, or null when the key is unknown. */
    public static SettingDef find(String key) {
        return BY_KEY.get(key);
    }

    public static List<String> secretKeys() {
        List<String> out = new ArrayList<>();
        for (SettingDef d : ALL) {
            if (d.isSecret()) {
                out.add(d.key);
            }
        }
        return out;
    }

    public static List<String> keysWithScope(String scope) {
        List<String> out = new ArrayList<>();
        for (SettingDef d : ALL) {
            if (d.scope.equals(scope)) {
                out.add(d.key);
            }
        }
        return out;
    }

    /** Settings shown on the phone, in schema order. */
    public static List<SettingDef> visibleOnPhone() {
        List<SettingDef> out = new ArrayList<>();
        for (SettingDef d : ALL) {
            if (d.visibleOnPhone()) {
                out.add(d);
            }
        }
        return out;
    }
}
