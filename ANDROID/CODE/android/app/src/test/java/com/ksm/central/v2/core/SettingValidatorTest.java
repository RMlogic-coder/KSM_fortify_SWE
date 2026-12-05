package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class SettingValidatorTest {

    /** 1,679 answers given by the desktop's validate_value for every setting; the Java validator must agree. */
    @Test
    public void givesTheSameAnswersAsThePythonValidator() throws Exception {
        JSONArray cases = TestSupport.json("validate_cases_python.json").getJSONArray("cases");
        assertEquals(1679, cases.length());
        for (int i = 0; i < cases.length(); i++) {
            JSONObject c = cases.getJSONObject(i);
            String key = c.getString("key");
            String raw = c.isNull("raw") ? null : c.getString("raw");
            SettingDef d = SettingDefs.find(key);
            assertNotNull(key, d);
            Validation v = SettingValidator.validate(d, raw);
            String where = key + " with input [" + raw + "]";
            assertEquals(where + " ok", c.getBoolean("ok"), v.ok);
            assertEquals(where + " value", c.getString("value"), v.value);
            assertEquals(where + " error", c.getString("error"), v.error);
            assertEquals(where + " warning", c.getString("warning"), v.warning);
        }
    }

    @Test
    public void masksSecretsLikeThePython() throws Exception {
        JSONArray masks = TestSupport.json("validate_cases_python.json").getJSONArray("masks");
        for (int i = 0; i < masks.length(); i++) {
            JSONObject m = masks.getJSONObject(i);
            assertEquals(m.getString("masked"), SettingValidator.maskSecret(m.getString("raw")));
        }
        assertEquals("", SettingValidator.maskSecret(null));
    }

    @Test
    public void firebasePasswordRules() {
        SettingDef d = SettingDefs.find(SettingDefs.FIREBASE_AUTH_PASSWORD);
        assertFalse(SettingValidator.validate(d, "").ok);
        assertFalse(SettingValidator.validate(d, "12345").ok);
        Validation ok = SettingValidator.validate(d, "  pass word  ");
        assertTrue(ok.ok);
        assertEquals("a password is kept exactly as typed", "  pass word  ", ok.value);
    }

    @Test
    public void phoneOnlyFirebaseValuesAcceptPlainText() {
        SettingDef d = SettingDefs.find(SettingDefs.FIREBASE_AUTH_EMAIL);
        Validation v = SettingValidator.validate(d, "  me@example.com ");
        assertTrue(v.ok);
        assertEquals("me@example.com", v.value);
        assertTrue(SettingValidator.validate(SettingDefs.find(SettingDefs.FIREBASE_API_KEY), "AIzaSyExample").ok);
    }

    @Test
    public void refusesNonFiniteAndUnderscoreNumbers() {
        SettingDef f = SettingDefs.find("SCREEN_HIDE_DELAY");
        assertFalse(SettingValidator.validate(f, "nan").ok);
        assertFalse(SettingValidator.validate(f, "inf").ok);
        assertFalse(SettingValidator.validate(f, "1d").ok);
        assertFalse(SettingValidator.validate(SettingDefs.find("SCREEN_MAX_WIDTH"), "1_000").ok);
    }
}
