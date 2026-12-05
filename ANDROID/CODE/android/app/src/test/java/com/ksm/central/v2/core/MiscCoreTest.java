package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

public class MiscCoreTest {

    @Test
    public void deviceIdHasTheDesktopShape() {
        for (int seed = 0; seed < 50; seed++) {
            String id = DeviceIdentity.newId(new Random(seed));
            assertTrue(id, DeviceIdentity.isValidId(id));
            assertEquals(10, id.length());
        }
        assertFalse(DeviceIdentity.isValidId("d-ABCDEF12"));
        assertFalse(DeviceIdentity.isValidId("d-1234567"));
        assertFalse(DeviceIdentity.isValidId("x-12345678"));
        assertFalse(DeviceIdentity.isValidId(null));
    }

    @Test
    public void deviceIdIsMadeOnceAndKept() {
        TestSupport.MapStore store = new TestSupport.MapStore();
        DeviceIdentity a = new DeviceIdentity(store, new Random(1), "Pixel 7");
        String id = a.deviceId();
        assertEquals(id, a.deviceId());
        DeviceIdentity b = new DeviceIdentity(store, new Random(2), "Other");
        assertEquals("the saved id never changes", id, b.deviceId());
        assertEquals("Pixel 7", a.name());
    }

    @Test
    public void aDamagedSavedIdIsReplaced() {
        TestSupport.MapStore store = new TestSupport.MapStore();
        store.put(DeviceIdentity.KEY_ID, "garbage");
        String id = new DeviceIdentity(store, new Random(3), "P").deviceId();
        assertTrue(DeviceIdentity.isValidId(id));
    }

    @Test
    public void deviceNameIsCutAndHasAFallback() {
        TestSupport.MapStore store = new TestSupport.MapStore();
        DeviceIdentity d = new DeviceIdentity(store, new Random(1), "   ");
        assertEquals("This phone", d.name());
        char[] many = new char[120];
        Arrays.fill(many, 'a');
        d.setName(new String(many));
        assertEquals(80, d.name().length());
        d.setName("   ");
        assertEquals("a blank name is ignored", 80, d.name().length());
    }

    @Test
    public void scrubberHidesSavedAndKeyShapedSecrets() {
        assertEquals("key *** here", LogScrubber.redact("key abcdef123456 here", Collections.singletonList("abcdef123456")));
        assertEquals("gsk_*** used", LogScrubber.redact("gsk_abcdefghijklmnop1234 used", null));
        assertEquals("AIza***", LogScrubber.redact("AIzaSyABCDEFGHIJKLMNOPQRSTUV", null));
        assertEquals("api_key=***", LogScrubber.redact("api_key=abcdefgh12345", null));
        assertEquals("Authorization: ***", LogScrubber.redact("Authorization: Bearerxyz12345", null));
        assertEquals("nothing secret", LogScrubber.redact("nothing secret", Collections.singletonList("abc")));
        assertEquals("", LogScrubber.redact(null, null));
    }

    @Test
    public void logLevelNames() {
        assertEquals(LogLevel.WARNING, LogLevel.fromName("warn"));
        assertEquals(LogLevel.INFO, LogLevel.fromName(" info "));
        assertEquals(LogLevel.DEBUG, LogLevel.fromName("nonsense"));
        assertEquals(LogLevel.DEBUG, LogLevel.fromName(null));
        assertEquals("INFO   ", LogLevel.INFO.padded());
        assertTrue(LogLevel.ERROR.rank > LogLevel.WARNING.rank);
    }
}
