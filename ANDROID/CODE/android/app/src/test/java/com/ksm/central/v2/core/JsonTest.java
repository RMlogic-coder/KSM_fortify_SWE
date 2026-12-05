package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JsonTest {
    @Test
    public void readsEveryKindOfValue() {
        Map<String, Object> m = MiniJson.map(Json.parse("{\"a\":1,\"b\":-2.5,\"c\":\"x\\ny\\u00e9\",\"d\":[true,false,null],\"e\":{},\"f\":1e3}"));
        assertEquals(1L, m.get("a"));
        assertEquals(-2.5, m.get("b"));
        assertEquals("x\n\u00e9".replace("\u00e9", "y\u00e9"), m.get("c"));
        List<Object> d = MiniJson.list(m.get("d"));
        assertEquals(Boolean.TRUE, d.get(0));
        assertEquals(Boolean.FALSE, d.get(1));
        assertNull(d.get(2));
        assertTrue(MiniJson.map(m.get("e")).isEmpty());
        assertEquals(1000.0, m.get("f"));
    }

    @Test
    public void writesAndReadsBackTheSame() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", "quote \" backslash \\ tab \t newline \n unicode \u0939\u093f \uD83D\uDE00 control \u0001");
        m.put("n", 5L);
        m.put("neg", -7L);
        m.put("pi", 3.25);
        m.put("whole", 2.0);
        m.put("t", Boolean.TRUE);
        m.put("nil", null);
        m.put("list", java.util.Arrays.asList(1L, "two", null));
        m.put("empty", new LinkedHashMap<String, Object>());
        String text = Json.stringify(m);
        assertEquals(m, Json.parse(text));
        assertTrue("non-ASCII text is kept as it is", text.contains("\u0939\u093f"));
        assertEquals("{\"a\":1}", Json.stringify(MiniJson.map(Json.parse("{ \"a\" : 1 }"))));
    }

    @Test
    public void readsWhatPythonWrote() {
        Object tree = MiniJson.resource("ops_golden.json");
        assertEquals(tree, Json.parse(Json.stringify(tree)));
    }

    @Test
    public void badTextIsRefusedWithAParseException() {
        String[] bad = {"", "{", "[1,", "{\"a\"}", "{\"a\":1,}", "tru", "\"abc", "1 2", "{\"a\":1} x", "\"\\q\"", "\"\\u12\"", "@", "-", "\"a\nb\""};
        for (String b : bad) {
            try {
                Json.parse(b);
                fail("should refuse <" + b + ">");
            } catch (Json.ParseException expected) {
                // fine
            }
        }
        try {
            Json.parse(null);
            fail("null");
        } catch (Json.ParseException expected) {
            // fine
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void anObjectOfAnotherTypeCannotBeWritten() {
        Json.stringify(new Object());
    }

    @Test(expected = IllegalArgumentException.class)
    public void notANumberCannotBeWritten() {
        Json.stringify(Double.NaN);
    }
}
