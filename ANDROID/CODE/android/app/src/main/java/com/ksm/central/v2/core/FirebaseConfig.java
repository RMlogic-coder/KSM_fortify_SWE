package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.List;

/** The Firebase values the phone needs, read from the settings. Pure Java. */
public final class FirebaseConfig {
    public final String databaseUrl;
    public final String apiKey;
    public final String appId;
    public final String projectId;
    public final String email;
    public final String password;

    private FirebaseConfig(String databaseUrl, String apiKey, String appId, String projectId, String email, String password) {
        this.databaseUrl = databaseUrl;
        this.apiKey = apiKey;
        this.appId = appId;
        this.projectId = projectId;
        this.email = email;
        this.password = password;
    }

    public static FirebaseConfig from(SettingsRepository settings) {
        String url = settings.get(SettingDefs.FIREBASE_DATABASE_URL).trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return new FirebaseConfig(url,
                settings.get(SettingDefs.FIREBASE_API_KEY).trim(),
                settings.get(SettingDefs.FIREBASE_APP_ID).trim(),
                settings.get(SettingDefs.FIREBASE_PROJECT_ID).trim(),
                settings.get(SettingDefs.FIREBASE_AUTH_EMAIL).trim(),
                settings.get(SettingDefs.FIREBASE_AUTH_PASSWORD));
    }

    /** Names of the app values that are still empty (needed before Firebase can start). */
    public List<String> missingAppValues() {
        List<String> out = new ArrayList<>();
        if (databaseUrl.isEmpty()) {
            out.add("Realtime Database URL");
        }
        if (apiKey.isEmpty()) {
            out.add("Firebase API key");
        }
        if (appId.isEmpty()) {
            out.add("Firebase app id");
        }
        if (projectId.isEmpty()) {
            out.add("Firebase project id");
        }
        return out;
    }

    /** Names of the sign-in values that are still empty. */
    public List<String> missingSignIn() {
        List<String> out = new ArrayList<>();
        if (email.isEmpty()) {
            out.add("Sign-in email");
        }
        if (password.isEmpty()) {
            out.add("Sign-in password");
        }
        return out;
    }

    /** Changes when any app value changes, so a running Firebase app knows it must be rebuilt. Never contains the password. */
    public String appKey() {
        return databaseUrl + "|" + apiKey + "|" + appId + "|" + projectId;
    }
}
