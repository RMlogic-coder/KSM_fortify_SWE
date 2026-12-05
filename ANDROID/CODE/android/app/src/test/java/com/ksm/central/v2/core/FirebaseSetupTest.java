package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.time.Clock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class FirebaseSetupTest {
    private static final String TWO_APPS = "{\"project_info\":{\"project_number\":\"1\",\"project_id\":\"task-manager-x\","
            + "\"firebase_url\":\"https://task-manager-x-default-rtdb.firebaseio.com\"},\"client\":["
            + "{\"client_info\":{\"mobilesdk_app_id\":\"1:1:android:old\",\"android_client_info\":{\"package_name\":\"com.ksm.central\"}},"
            + "\"api_key\":[{\"current_key\":\"AIzaOLDOLDOLDOLDOLDOLDOLD\"}]},"
            + "{\"client_info\":{\"mobilesdk_app_id\":\"1:1:android:new\",\"android_client_info\":{\"package_name\":\"com.ksm.central.v2\"}},"
            + "\"api_key\":[{\"current_key\":\"AIzaNEWNEWNEWNEWNEWNEWNEW\"}]}]}";

    private SettingsRepository repo;

    @Before
    public void setUp() {
        repo = new SettingsRepository(new TestSupport.MapStore(), new TestSupport.FakeCodec(), Clock.systemUTC());
    }

    @Test
    public void picksTheEntryOfTheV2App() {
        GoogleServicesImport.Result r = GoogleServicesImport.parse(TWO_APPS, "com.ksm.central.v2");
        assertTrue(r.error, r.ok);
        assertEquals("task-manager-x", r.projectId);
        assertEquals("1:1:android:new", r.appId);
        assertEquals("AIzaNEWNEWNEWNEWNEWNEWNEW", r.apiKey);
        assertEquals("https://task-manager-x-default-rtdb.firebaseio.com", r.databaseUrl);
        assertEquals("", r.warning);
    }

    @Test
    public void refusesAFileOfAnotherPackageAndNamesIt() {
        String oldOnly = TWO_APPS.replace("com.ksm.central.v2", "com.other");
        GoogleServicesImport.Result r = GoogleServicesImport.parse(oldOnly, "com.ksm.central.v2");
        assertFalse(r.ok);
        assertTrue(r.error, r.error.contains("com.ksm.central, com.other"));
        assertTrue(r.error.contains("not com.ksm.central.v2"));
    }

    @Test
    public void refusesBadFiles() {
        assertFalse(GoogleServicesImport.parse("", "p").ok);
        assertFalse(GoogleServicesImport.parse("not json", "p").ok);
        assertFalse(GoogleServicesImport.parse("{\"a\":1}", "p").ok);
        String noKey = TWO_APPS.replace("\"api_key\":[{\"current_key\":\"AIzaNEWNEWNEWNEWNEWNEWNEW\"}]", "\"api_key\":[]");
        assertFalse(GoogleServicesImport.parse(noKey, "com.ksm.central.v2").ok);
    }

    @Test
    public void aMissingDatabaseUrlIsAWarningNotAnError() {
        String noUrl = TWO_APPS.replace(",\"firebase_url\":\"https://task-manager-x-default-rtdb.firebaseio.com\"", "");
        GoogleServicesImport.Result r = GoogleServicesImport.parse(noUrl, "com.ksm.central.v2");
        assertTrue(r.ok);
        assertEquals("", r.databaseUrl);
        assertTrue(r.warning.contains("database URL"));
    }

    @Test
    public void configReportsWhatIsMissing() {
        FirebaseConfig c = FirebaseConfig.from(repo);
        assertEquals(4, c.missingAppValues().size());
        assertEquals(2, c.missingSignIn().size());
        repo.set(SettingDefs.FIREBASE_DATABASE_URL, "https://x-default-rtdb.firebaseio.com/");
        repo.set(SettingDefs.FIREBASE_API_KEY, "AIzaSyExampleExampleExample");
        repo.set(SettingDefs.FIREBASE_APP_ID, "1:1:android:abc");
        repo.set(SettingDefs.FIREBASE_PROJECT_ID, "x");
        repo.set(SettingDefs.FIREBASE_AUTH_EMAIL, "me@example.com");
        repo.set(SettingDefs.FIREBASE_AUTH_PASSWORD, "secret pass");
        FirebaseConfig d = FirebaseConfig.from(repo);
        assertTrue(d.missingAppValues().isEmpty());
        assertTrue(d.missingSignIn().isEmpty());
        assertEquals("the trailing slash is dropped", "https://x-default-rtdb.firebaseio.com", d.databaseUrl);
        assertFalse("the app key never holds the password", d.appKey().contains("secret pass"));
    }

    @Test
    public void ownerIdMatchesEveryRuleInTheRulesFile() throws Exception {
        String rules = TestSupport.resource("database.rules.json");
        Matcher m = Pattern.compile("auth\\.uid === '([^']+)'").matcher(rules);
        int count = 0;
        while (m.find()) {
            count++;
            assertEquals(OwnerRules.OWNER_UID, m.group(1));
        }
        assertTrue("rules file has owner checks", count >= 5);
        assertTrue(OwnerRules.isOwner(OwnerRules.OWNER_UID));
        assertFalse(OwnerRules.isOwner("someone-else"));
        assertFalse(OwnerRules.isOwner(null));
    }
}
