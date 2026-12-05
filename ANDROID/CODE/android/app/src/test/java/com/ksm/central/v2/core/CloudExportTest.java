package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.Test;

/** A19: EXPORT CLOUD DATA (twin of export_all + export_cloud_data's payload). */
public class CloudExportTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-08T10:15:30Z"), ZoneOffset.UTC);

    private MemoryTreeCloud filled() {
        MemoryTreeCloud c = new MemoryTreeCloud(() -> 1000L);
        c.put("ksm/tasks/101/title", "Pay rent");
        c.put("ksm/tasks/102/title", "Call SECRETKEY123 now");
        c.put("ksm/audits/a1/text", "audit");
        c.put("ksm/scans/s1/text", "scan");
        c.put("ksm/chats/sessA/m1/text", "hello");
        c.put("ksm/chats/sessB/m1/text", "hi");
        return c;
    }

    private static final Redactor HIDE = text -> text.replace("SECRETKEY123", "[hidden]");

    @Test
    public void exportsEveryKindWithCounts() {
        CloudExport.Result r = CloudExport.run(filled(), HIDE, CLOCK);
        assertTrue(r.error, r.ok);
        assertEquals(2, (int) r.counts.get("tasks"));
        assertEquals(1, (int) r.counts.get("audits"));
        assertEquals(1, (int) r.counts.get("scans"));
        assertEquals(2, (int) r.counts.get("chats"));
        assertEquals("ksm-cloud-export-20261108-101530.json", r.fileName);
        @SuppressWarnings("unchecked")
        Map<String, Object> back = (Map<String, Object>) Json.parse(r.text);
        assertEquals(1L, back.get("schema"));
        assertEquals("2026-11-08 10:15:30", back.get("exported_at"));
    }

    @Test
    public void keysAreRemovedFromTheText() {
        CloudExport.Result r = CloudExport.run(filled(), HIDE, CLOCK);
        assertFalse(r.text.contains("SECRETKEY123"));
        assertTrue(r.text.contains("Call [hidden] now"));
    }

    @Test
    public void emptyCloudGivesEmptyKinds() {
        CloudExport.Result r = CloudExport.run(new MemoryTreeCloud(() -> 1L), null, CLOCK);
        assertTrue(r.ok);
        assertEquals(0, (int) r.counts.get("tasks"));
        assertEquals(0, (int) r.counts.get("chats"));
    }

    @Test
    public void failedReadGivesErrorAndNoPartialText() {
        MemoryTreeCloud c = filled();
        c.online = false;
        CloudExport.Result r = CloudExport.run(c, HIDE, CLOCK);
        assertFalse(r.ok);
        assertEquals("", r.text);
        assertTrue(r.error.contains("Could not reach Firebase"));
    }
}
