package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Before;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;

/** Phase A15: the same cases as the desktop's tests/test_settings_store.py (import .env, backup, restore). */
public class SettingsPorterTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-07T10:00:00Z"), ZoneOffset.UTC);
    private static final String GROQ = "gsk_" + "a1b2c3d4e5f6a7b8c9d0e1f2a3b4";
    private SettingsRepository repo;
    private SettingsPorter porter;

    private SettingsRepository newRepo() {
        return new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), CLOCK);
    }

    @Before
    public void setUp() {
        repo = newRepo();
        porter = new SettingsPorter(repo, CLOCK);
    }

    @Test
    public void importEnvSkipsSavedValuesUnlessOverwrite() {
        repo.set("USER_NAME", "Kept");
        SettingsPorter.Report r = porter.importEnvText("USER_NAME=FromFile\nGROQ_API_KEY=" + GROQ + "\nUNKNOWN=1\nSCREEN_MAX_WIDTH=99999\n", false);
        assertEquals(Arrays.asList("GROQ_API_KEY"), r.imported);
        assertEquals(Arrays.asList("USER_NAME"), r.skipped);
        assertTrue(r.problems.get(0).startsWith("SCREEN_MAX_WIDTH"));
        assertEquals("Kept", repo.get("USER_NAME"));
        SettingsPorter.Report r2 = porter.importEnvText("USER_NAME=Replaced", true);
        assertEquals(Arrays.asList("USER_NAME"), r2.imported);
        assertEquals("Replaced", repo.get("USER_NAME"));
    }

    @Test
    public void importEnvWithNothingUsefulIsAnError() {
        try {
            porter.importEnvText("hello world", false);
            fail();
        } catch (SettingsPorter.PorterException e) {
            assertTrue(e.getMessage().startsWith("No KSM settings were found"));
        }
    }

    @Test
    public void backupHasNoSecretsAndRestoresNormalSettings() {
        repo.set("USER_NAME", "Ravi");
        repo.set("LOG_LEVEL", "INFO");
        repo.set("GROQ_API_KEY", GROQ);
        String backup = porter.exportJson();
        assertFalse(backup.contains(GROQ));
        assertTrue(backup.contains("\"secrets_set\":[\"GROQ_API_KEY\"]"));
        SettingsRepository other = newRepo();
        SettingsPorter.Report r = new SettingsPorter(other, CLOCK).importJson(backup, true);
        assertEquals(Arrays.asList("LOG_LEVEL", "USER_NAME"), sorted(r));
        assertEquals("Ravi", other.get("USER_NAME"));
        assertEquals("", other.get("GROQ_API_KEY"));
        for (String bad : new String[]{"[1,2]", "not json"}) {
            try {
                new SettingsPorter(other, CLOCK).importJson(bad, true);
                fail(bad);
            } catch (SettingsPorter.PorterException e) {
                // expected
            }
        }
    }

    private static java.util.List<String> sorted(SettingsPorter.Report r) {
        java.util.List<String> l = new java.util.ArrayList<>(r.imported);
        java.util.Collections.sort(l);
        return l;
    }

    @Test
    public void restoreNeverAcceptsASecretFromAFile() {
        String text = "{\"ksm_settings_backup\":1,\"values\":{\"GROQ_API_KEY\":\"" + GROQ + "\",\"USER_NAME\":\"A\"}}";
        SettingsPorter.Report r = porter.importJson(text, true);
        assertEquals(Arrays.asList("USER_NAME"), r.imported);
        assertEquals("", repo.get("GROQ_API_KEY"));
    }

    @Test
    public void dotenvRules() {
        Map<String, String> m = SettingsPorter.parseEnvText(
                "# c\nexport USER_NAME = Asha # note\nA='it\\'s'\nB=\"x\\ny\"\nC\nD=\"multi\nline\"\n\nE=plain  \r\n");
        assertEquals("Asha", m.get("USER_NAME"));
        assertEquals("it's", m.get("A"));
        assertEquals("x\ny", m.get("B"));
        assertEquals("", m.get("C"));
        assertEquals("multi\nline", m.get("D"));
        assertEquals("plain", m.get("E"));
    }
}
