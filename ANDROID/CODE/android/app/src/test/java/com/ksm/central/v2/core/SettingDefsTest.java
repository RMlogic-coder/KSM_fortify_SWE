package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** The Java setting list must be the desktop's list: same keys, defaults, kinds, scopes, limits, choices and texts. */
public class SettingDefsTest {

    @Test
    public void everyDesktopSettingExistsInJavaWithTheSameValues() throws Exception {
        JSONArray py = TestSupport.json("settings_defs_python.json").getJSONArray("settings");
        assertEquals("number of desktop settings (re-run tools/export_settings_defs.py after a change)", 23, py.length());
        for (int i = 0; i < py.length(); i++) {
            JSONObject p = py.getJSONObject(i);
            String key = p.getString("key");
            SettingDef j = SettingDefs.find(key);
            assertNotNull("missing in Java: " + key, j);
            assertEquals(key + " label", p.getString("label"), j.label);
            assertEquals(key + " group", p.getString("group"), j.group);
            assertEquals(key + " kind", p.getString("kind"), j.kind);
            assertEquals(key + " default", p.getString("default"), j.defaultValue);
            assertEquals(key + " help", p.getString("help"), j.help);
            assertEquals(key + " restart", p.getBoolean("restart"), j.restart);
            assertEquals(key + " service", p.getString("service"), j.service);
            assertEquals(key + " scope", p.getString("scope"), j.scope);
            assertEquals(key + " hidden", p.getBoolean("hidden"), j.hidden);
            assertEquals(key + " link", p.getString("link"), j.link);
            assertEquals(key + " placeholder", p.getString("placeholder"), j.placeholder);
            JSONArray ch = p.getJSONArray("choices");
            assertEquals(key + " choices count", ch.length(), j.choices.size());
            for (int c = 0; c < ch.length(); c++) {
                assertEquals(key + " choice " + c, ch.getString(c), j.choices.get(c));
            }
            if (p.isNull("minimum")) {
                assertNull(key + " minimum", j.minimum);
            } else {
                assertEquals(key + " minimum", p.getDouble("minimum"), j.minimum, 0.0);
            }
            if (p.isNull("maximum")) {
                assertNull(key + " maximum", j.maximum);
            } else {
                assertEquals(key + " maximum", p.getDouble("maximum"), j.maximum, 0.0);
            }
        }
    }

    @Test
    public void orderAndGroupsFollowTheDesktop() throws Exception {
        JSONArray py = TestSupport.json("settings_defs_python.json").getJSONArray("settings");
        for (int i = 0; i < py.length(); i++) {
            assertEquals("position " + i, py.getJSONObject(i).getString("key"), SettingDefs.ALL.get(i).key);
        }
        JSONArray groups = TestSupport.json("settings_defs_python.json").getJSONArray("groups");
        assertEquals(groups.length(), SettingDefs.GROUPS.size());
        for (int i = 0; i < groups.length(); i++) {
            assertEquals(groups.getJSONObject(i).getString("id"), SettingDefs.GROUPS.get(i).id);
            assertEquals(groups.getJSONObject(i).getString("title"), SettingDefs.GROUPS.get(i).title);
            assertEquals(groups.getJSONObject(i).getString("description"), SettingDefs.GROUPS.get(i).description);
        }
    }

    @Test
    public void onlyTheFivePhoneValuesAreExtra() throws Exception {
        JSONArray py = TestSupport.json("settings_defs_python.json").getJSONArray("settings");
        Set<String> pythonKeys = new HashSet<>();
        for (int i = 0; i < py.length(); i++) {
            pythonKeys.add(py.getJSONObject(i).getString("key"));
        }
        Set<String> extra = new HashSet<>();
        for (SettingDef d : SettingDefs.ALL) {
            if (!pythonKeys.contains(d.key)) {
                extra.add(d.key);
                assertTrue(d.key + " must be marked androidOnly", d.androidOnly);
            } else {
                assertFalse(d.key + " must not be androidOnly", d.androidOnly);
            }
        }
        assertEquals(new HashSet<>(Arrays.asList("FIREBASE_API_KEY", "FIREBASE_APP_ID", "FIREBASE_PROJECT_ID",
                "FIREBASE_AUTH_EMAIL", "FIREBASE_AUTH_PASSWORD")), extra);
    }

    @Test
    public void desktopOnlySettingsAreHiddenFromThePhone() {
        Set<String> hiddenOnPhone = new HashSet<>();
        for (SettingDef d : SettingDefs.ALL) {
            if (d.desktopOnly) {
                hiddenOnPhone.add(d.key);
                assertFalse(d.visibleOnPhone());
            }
        }
        assertEquals(new HashSet<>(Arrays.asList("FIREBASE_SERVICE_ACCOUNT_PATH", "SCREEN_HIDE_DELAY",
                "DATA_FILE_NAME", "DEBUG_UI")), hiddenOnPhone);
        assertFalse("THEME is set by the theme button, not listed", SettingDefs.find("THEME").visibleOnPhone());
    }

    @Test
    public void secretKeysAndScopes() {
        assertEquals(Arrays.asList("GROQ_API_KEY", "GEMINI_API_KEY", "FIREBASE_AUTH_PASSWORD"), SettingDefs.secretKeys());
        for (String k : SettingDefs.secretKeys()) {
            assertEquals(SettingDef.SCOPE_SECRET, SettingDefs.find(k).scope);
        }
        for (SettingDef d : SettingDefs.ALL) {
            assertFalse(d.key + " has no scope", d.scope.isEmpty());
            if (d.scope.equals(SettingDef.SCOPE_COMMON) || d.scope.equals(SettingDef.SCOPE_PER_DEVICE)) {
                assertFalse(d.key + " is a secret but may go to Firebase", d.isSecret());
            }
        }
    }
}
