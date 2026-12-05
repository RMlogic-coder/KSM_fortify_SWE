package com.ksm.central.v2.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Reads the four values the phone needs out of the {@code google-services.json} file downloaded from the Firebase console. */
public final class GoogleServicesImport {
    private GoogleServicesImport() {
    }

    public static final class Result {
        public final boolean ok;
        public final String error;
        public final String warning;
        public final String databaseUrl;
        public final String apiKey;
        public final String appId;
        public final String projectId;

        private Result(boolean ok, String error, String warning, String databaseUrl, String apiKey, String appId, String projectId) {
            this.ok = ok;
            this.error = error;
            this.warning = warning;
            this.databaseUrl = databaseUrl;
            this.apiKey = apiKey;
            this.appId = appId;
            this.projectId = projectId;
        }

        static Result fail(String error) {
            return new Result(false, error, "", "", "", "", "");
        }
    }

    public static Result parse(String text, String wantedPackage) {
        if (text == null || text.trim().isEmpty()) {
            return Result.fail("The file is empty.");
        }
        JSONObject root;
        try {
            root = new JSONObject(text);
        } catch (JSONException e) {
            return Result.fail("That file is not a valid google-services.json.");
        }
        JSONObject info = root.optJSONObject("project_info");
        JSONArray clients = root.optJSONArray("client");
        if (info == null || clients == null) {
            return Result.fail("That file is not a valid google-services.json (no project_info or client part).");
        }
        String projectId = info.optString("project_id", "").trim();
        String url = info.optString("firebase_url", "").trim();

        List<String> seen = new ArrayList<>();
        JSONObject match = null;
        for (int i = 0; i < clients.length(); i++) {
            JSONObject c = clients.optJSONObject(i);
            if (c == null) {
                continue;
            }
            JSONObject ci = c.optJSONObject("client_info");
            JSONObject acp = ci == null ? null : ci.optJSONObject("android_client_info");
            String pkg = acp == null ? "" : acp.optString("package_name", "");
            seen.add(pkg);
            if (wantedPackage.equals(pkg)) {
                match = c;
            }
        }
        if (match == null) {
            return Result.fail("This file is for " + (seen.isEmpty() ? "no Android app" : String.join(", ", seen))
                    + ", not " + wantedPackage + ". In the Firebase console (Project settings, Add app) register "
                    + wantedPackage + " and download google-services.json again.");
        }
        String appId = match.optJSONObject("client_info").optString("mobilesdk_app_id", "").trim();
        String apiKey = "";
        JSONArray keys = match.optJSONArray("api_key");
        if (keys != null && keys.length() > 0) {
            JSONObject k = keys.optJSONObject(0);
            if (k != null) {
                apiKey = k.optString("current_key", "").trim();
            }
        }
        if (projectId.isEmpty() || appId.isEmpty() || apiKey.isEmpty()) {
            return Result.fail("The file has no project id, app id or API key for " + wantedPackage
                    + ". Download it again from Project settings.");
        }
        String warning = "";
        if (url.isEmpty()) {
            warning = "The file has no database URL. Copy it from the Realtime Database page of the console and paste it in Settings.";
        }
        return new Result(true, "", warning, url, apiKey, appId, projectId);
    }
}
