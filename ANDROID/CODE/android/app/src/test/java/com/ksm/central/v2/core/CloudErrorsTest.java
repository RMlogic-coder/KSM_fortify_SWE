package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class CloudErrorsTest {
    private static final int[] ALL = {-1, -2, -3, -4, -6, -7, -8, -9, -10, -11, -24, -25, 0, 99};

    @Test
    public void onlyPermissionDeniedIsFinal() {
        for (int code : ALL) {
            CloudException.Kind want = code == -3 ? CloudException.Kind.REJECTED : CloudException.Kind.UNREACHABLE;
            assertEquals("code " + code, want, CloudErrors.kindFor(code));
            assertEquals(code == -3, CloudErrors.exceptionFor(code).isRejected());
        }
    }

    @Test
    public void aFailedReadIsFinalOnlyWhenTheTextSaysPermissionDenied() {
        assertEquals(CloudException.Kind.REJECTED, CloudErrors.kindForMessage("Firebase Database error: Permission denied"));
        assertEquals(CloudException.Kind.REJECTED, CloudErrors.kindForMessage("PERMISSION_DENIED"));
        assertEquals(CloudException.Kind.UNREACHABLE, CloudErrors.kindForMessage("Client is offline"));
        assertEquals(CloudException.Kind.UNREACHABLE, CloudErrors.kindForMessage(""));
        assertEquals(CloudException.Kind.UNREACHABLE, CloudErrors.kindForMessage(null));
    }

    @Test
    public void everyCodeHasASentenceForThePerson() {
        for (int code : ALL) {
            String m = CloudErrors.messageFor(code);
            assertTrue("code " + code, m.length() > 20 && m.endsWith(".") && !m.contains("null"));
            assertEquals(m, CloudErrors.exceptionFor(code).getMessage());
        }
        assertTrue(CloudErrors.messageFor(-3).contains("permission denied"));
        assertTrue(CloudErrors.messageFor(-24).contains("internet"));
        assertTrue(CloudErrors.messageFor(0).contains("error 0"));
    }

    @Test
    public void theConstantsAreTheSdkCodes() {
        assertEquals(-3, CloudErrors.PERMISSION_DENIED);
        assertEquals(-4, CloudErrors.DISCONNECTED);
        assertEquals(-24, CloudErrors.NETWORK_ERROR);
        assertEquals(-25, CloudErrors.WRITE_CANCELED);
        assertEquals(-10, CloudErrors.UNAVAILABLE);
    }

    @Test
    public void serverTimeBecomesAFreshMapTheSdkAccepts() {
        Object v = FirebaseValues.toFirebase(CloudStore.SERVER_TIME);
        Map<String, Object> want = new LinkedHashMap<>();
        want.put(".sv", "timestamp");
        assertEquals(want, v);
        assertFalse(v == CloudStore.SERVER_TIME);
        @SuppressWarnings("unchecked")
        Map<String, Object> changeable = (Map<String, Object>) v;
        changeable.put("x", 1);                                     // it is a normal map the SDK may change
    }

    @Test
    public void nestedValuesAreCopiedAndNumbersBecomeLong() {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("updated_at", CloudStore.SERVER_TIME);
        in.put("imp", 2);
        in.put("ratio", 1.5f);
        in.put("title", "x");
        in.put("gone", null);
        List<Object> list = new ArrayList<>();
        list.add(3);
        in.put("list", list);
        Map<String, Object> hist = new LinkedHashMap<>();
        hist.put("at_ms", 5);
        in.put("history", java.util.Collections.unmodifiableMap(hist));
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) FirebaseValues.toFirebase(in);
        assertEquals(2L, out.get("imp"));
        assertEquals(1.5, out.get("ratio"));
        assertEquals("x", out.get("title"));
        assertTrue(out.containsKey("gone") && out.get("gone") == null);
        assertEquals(java.util.Arrays.asList(3L), out.get("list"));
        assertEquals(5L, ((Map<?, ?>) out.get("history")).get("at_ms"));
        assertFalse(out.get("history") == hist);
        assertEquals(".sv", ((Map<?, ?>) out.get("updated_at")).keySet().iterator().next());
        assertEquals(7, FirebaseValues.toFirebaseMap(in).size());
    }

    @Test
    public void whatTheSdkReturnsIsReadWithLongNumbers() {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("imp", 2);
        in.put("urg", 3L);
        in.put("x", 0.5);
        List<Object> l = new ArrayList<>();
        l.add(7);
        in.put("l", l);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) FirebaseValues.fromFirebase(in);
        assertEquals(2L, out.get("imp"));
        assertEquals(3L, out.get("urg"));
        assertEquals(0.5, out.get("x"));
        assertEquals(java.util.Arrays.asList(7L), out.get("l"));
        assertEquals(null, FirebaseValues.fromFirebase(null));
    }
}
