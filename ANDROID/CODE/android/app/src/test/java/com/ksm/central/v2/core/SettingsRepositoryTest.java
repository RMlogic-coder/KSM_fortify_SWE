package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Before;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

public class SettingsRepositoryTest {
    private TestSupport.MapStore store;
    private TestSupport.FakeCodec codec;
    private SettingsRepository repo;

    @Before
    public void setUp() {
        store = new TestSupport.MapStore();
        codec = new TestSupport.FakeCodec();
        repo = new SettingsRepository(store, codec, Clock.fixed(Instant.parse("2026-11-03T10:15:30Z"), ZoneOffset.UTC));
    }

    @Test
    public void unsetSettingsGiveTheDesktopDefaults() {
        assertEquals("Karauli Shankar Mahadev", repo.get("ASSISTANT_NAME"));
        assertEquals("true", repo.get("SYNC_CHAT"));
        assertTrue(repo.getBool("SYNC_AUDITS_SCANS"));
        assertEquals("scifi", repo.get("THEME"));
        assertEquals(1920, repo.getInt("SCREEN_MAX_WIDTH"));
        assertEquals(SettingsRepository.SOURCE_DEFAULT, repo.resolve("USER_NAME").source);
        assertFalse(repo.hasStored("USER_NAME"));
    }

    @Test
    public void savedValueWinsAndSurvivesANewRepository() {
        assertTrue(repo.set("USER_NAME", "  Ravi  ").ok);
        assertEquals("Ravi", repo.get("USER_NAME"));
        assertEquals(SettingsRepository.SOURCE_STORE, repo.resolve("USER_NAME").source);
        SettingsRepository again = new SettingsRepository(store, codec, Clock.systemUTC());
        assertEquals("Ravi", again.get("USER_NAME"));
        assertTrue(again.hasStored("USER_NAME"));
    }

    @Test
    public void aFalseSwitchIsKeptAsFalse() {
        assertTrue(repo.set("SYNC_CHAT", "off").ok);
        assertEquals("false", repo.get("SYNC_CHAT"));
        assertFalse(repo.getBool("SYNC_CHAT"));
    }

    @Test
    public void invalidValuesAreRefusedAndNothingIsSaved() {
        Validation v = repo.set("SCREEN_JPEG_QUALITY", "500");
        assertFalse(v.ok);
        assertEquals("Must be at most 100.", v.error);
        assertFalse(repo.hasStored("SCREEN_JPEG_QUALITY"));
        assertFalse(repo.set("NOT_A_SETTING", "x").ok);
    }

    @Test
    public void secretsAreNeverStoredInPlainText() {
        String key = "gsk_abcdefghijklmnop1234";
        assertTrue(repo.set("GROQ_API_KEY", key).ok);
        for (String stored : store.map.values()) {
            assertFalse("a stored value contains the key", stored.contains(key));
        }
        assertEquals(key, repo.get("GROQ_API_KEY"));
        assertEquals("gsk_\u2026" + key.substring(key.length() - 4), repo.resolve("GROQ_API_KEY").shown);
        SettingsRepository again = new SettingsRepository(store, codec, Clock.systemUTC());
        assertEquals(key, again.get("GROQ_API_KEY"));
        assertTrue(again.secretValues().contains(key));
    }

    @Test
    public void deleteBringsTheDefaultBack() {
        repo.set("GROQ_API_KEY", "gsk_abcdefghijklmnop1234");
        assertTrue(repo.delete("GROQ_API_KEY").ok);
        assertEquals("", repo.get("GROQ_API_KEY"));
        assertFalse(repo.hasStored("GROQ_API_KEY"));
        repo.set("USER_NAME", "Ravi");
        repo.delete("USER_NAME");
        assertEquals("User", repo.get("USER_NAME"));
    }

    @Test
    public void revealOnlyWorksForSecretsAndIsRecorded() {
        repo.set("GEMINI_API_KEY", "AIzaSyABCDEFGHIJKLMNOPQRS");
        assertEquals("AIzaSyABCDEFGHIJKLMNOPQRS", repo.reveal("GEMINI_API_KEY"));
        assertTrue(repo.history(10).get(0).contains("| reveal  | GEMINI_API_KEY"));
        try {
            repo.reveal("USER_NAME");
            fail("expected an exception");
        } catch (IllegalArgumentException expected) {
            assertEquals("Only secrets can be revealed.", expected.getMessage());
        }
    }

    @Test
    public void unknownKeyThrowsOnRead() {
        try {
            repo.get("NOPE");
            fail("expected an exception");
        } catch (IllegalArgumentException expected) {
            assertEquals("Unknown setting: NOPE", expected.getMessage());
        }
    }

    @Test
    public void historyHasOneLinePerChangeNewestFirstAndNeverTheSecret() {
        repo.set("USER_NAME", "Ravi");
        repo.set("GROQ_API_KEY", "gsk_abcdefghijklmnop1234");
        repo.delete("USER_NAME");
        List<String> h = repo.history(10);
        assertEquals(3, h.size());
        assertEquals("2026-11-03 10:15:30 | delete  | USER_NAME", h.get(0));
        assertEquals("2026-11-03 10:15:30 | set     | GROQ_API_KEY | secret updated", h.get(1));
        assertEquals("2026-11-03 10:15:30 | set     | USER_NAME | source was default", h.get(2));
        for (String line : h) {
            assertFalse(line.contains("gsk_abc"));
        }
        assertEquals(1, repo.history(1).size());
    }

    @Test
    public void listenersHearAboutChangesAndABrokenOneDoesNotStopTheSave() {
        final List<String> heard = new ArrayList<>();
        repo.addListener(new SettingsRepository.Listener() {
            @Override
            public void onSettingsChanged(List<String> keys) {
                throw new RuntimeException("broken listener");
            }
        });
        repo.addListener(new SettingsRepository.Listener() {
            @Override
            public void onSettingsChanged(List<String> keys) {
                heard.addAll(keys);
            }
        });
        assertTrue(repo.set("USER_NAME", "Ravi").ok);
        repo.delete("USER_NAME");
        assertEquals(2, heard.size());
        assertEquals("USER_NAME", heard.get(0));
    }

    @Test
    public void aSecretThatCannotBeReadIsReportedNotThrown() {
        repo.set("GROQ_API_KEY", "gsk_abcdefghijklmnop1234");
        codec.failDecrypt = true;
        SettingsRepository again = new SettingsRepository(store, codec, Clock.systemUTC());
        assertEquals("", again.get("GROQ_API_KEY"));
        assertTrue(again.problem().contains("GROQ_API_KEY"));
    }

    @Test
    public void aFailedEncryptionSavesNothingAndSaysSo() {
        codec.failEncrypt = true;
        Validation v = repo.set("GROQ_API_KEY", "gsk_abcdefghijklmnop1234");
        assertFalse(v.ok);
        assertTrue(v.error.startsWith("Could not save:"));
        assertNotEquals("gsk_abcdefghijklmnop1234", repo.get("GROQ_API_KEY"));
    }

    @Test
    public void secretValuesFeedTheLogScrubber() {
        repo.set("FIREBASE_AUTH_PASSWORD", "my pass 123");
        repo.set("GROQ_API_KEY", "gsk_abcdefghijklmnop1234");
        List<String> secrets = repo.secretValues();
        assertEquals(2, secrets.size());
        String line = LogScrubber.redact("login with my pass 123 failed", secrets);
        assertEquals("login with *** failed", line);
    }
}
