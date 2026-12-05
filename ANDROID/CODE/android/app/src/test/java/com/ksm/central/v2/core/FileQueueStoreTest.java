package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The queue file: it must survive a restart, never be half written, and never lose a damaged file silently. */
public class FileQueueStoreTest {
    private static File dir() throws IOException {
        File d = Files.createTempDirectory("ksm-queue-test").toFile();
        d.deleteOnExit();
        return d;
    }

    private static Map<String, Object> op(String kind, String id, long at) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("op", kind);
        o.put("id", id);
        o.put("at_ms", at);
        o.put("op_id", at + "-0001-000001");
        return o;
    }

    private static Map<String, Object> addOp(String title) {
        Map<String, Object> o = op("add", "-Nabc123", 1793600000001L);
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("title", title);
        task.put("imp", 2L);
        task.put("urg", 3L);
        task.put("created_at", "2026-11-04T08:00:00Z");
        task.put("expected_at", "2026-11-05T18:29:59Z");
        o.put("task", task);
        o.put("key", "h1793600000001-ab12");
        o.put("line", "[MANUAL] Created.");
        return o;
    }

    @Test
    public void whatIsSavedComesBackAfterARestart() throws Exception {
        File f = new File(dir(), "task_ops_queue.json");
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(addOp("Submit lab report"));
        ops.add(op("delete", "101", 1793600000002L));
        new FileQueueStore(f).save(ops, 3);

        FileQueueStore again = new FileQueueStore(f);
        List<Map<String, Object>> got = again.load();
        assertEquals(ops, got);
        assertEquals(3, again.loadRejected());
        assertEquals("", again.problem());
    }

    @Test
    public void noFileMeansAnEmptyQueueAndNoComplaint() throws Exception {
        FileQueueStore s = new FileQueueStore(new File(dir(), "task_ops_queue.json"));
        assertTrue(s.load().isEmpty());
        assertEquals(0, s.loadRejected());
        assertEquals("", s.problem());
    }

    @Test
    public void theFileHasTheDesktopsShape() throws Exception {
        File f = new File(dir(), "q.json");
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(op("delete", "101", 5L));
        new FileQueueStore(f).save(ops, 2);
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) Json.parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        assertEquals(1L, m.get("version"));
        assertEquals(2L, m.get("rejected"));
        assertEquals(1, ((List<?>) m.get("ops")).size());
    }

    @Test
    public void aDamagedFileIsKeptAsideNotDeletedAndTheQueueStartsEmpty() throws Exception {
        File d = dir();
        File f = new File(d, "task_ops_queue.json");
        Files.write(f.toPath(), "{\"version\": 1, \"ops\": [ {\"op\": \"add\"".getBytes(StandardCharsets.UTF_8));
        FileQueueStore s = new FileQueueStore(f);
        assertTrue(s.load().isEmpty());
        assertEquals(0, s.loadRejected());
        assertTrue(s.problem(), s.problem().contains("could not be read"));
        assertFalse("the damaged file is moved away", f.exists());
        boolean kept = false;
        for (String n : d.list()) {
            kept |= n.startsWith("task_ops_queue.json.corrupt-");
        }
        assertTrue("a copy of the damaged file is kept", kept);
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(op("delete", "101", 5L));
        s.save(ops, 0);                                  // and the queue works again
        assertEquals(1, new FileQueueStore(f).load().size());
    }

    @Test
    public void aFileThatIsNotAnObjectOrHasNoListIsDamaged() throws Exception {
        for (String text : new String[]{"[1,2,3]", "\"hello\"", "{\"ops\": 5}", ""}) {
            File f = new File(dir(), "q.json");
            Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
            FileQueueStore s = new FileQueueStore(f);
            assertTrue(text, s.load().isEmpty());
            assertFalse(text + " -> " + s.problem(), s.problem().isEmpty());
        }
    }

    @Test
    public void entriesWithoutOpOrIdAreSkippedTheRestIsKept() throws Exception {
        File f = new File(dir(), "q.json");
        Files.write(f.toPath(), ("{\"version\":1,\"rejected\":0,\"ops\":[{\"op\":\"delete\",\"id\":\"1\",\"at_ms\":1},"
                + "{\"id\":\"2\"},{\"op\":\"delete\"},{\"op\":\"\",\"id\":\"3\"},5,null,{\"op\":\"delete\",\"id\":\"4\",\"at_ms\":2}]}")
                .getBytes(StandardCharsets.UTF_8));
        List<Map<String, Object>> got = new FileQueueStore(f).load();
        assertEquals(2, got.size());
        assertEquals("1", got.get(0).get("id"));
        assertEquals("4", got.get(1).get("id"));
    }

    @Test
    public void aSaveLeavesNoTemporaryFileBehind() throws Exception {
        File d = dir();
        File f = new File(d, "task_ops_queue.json");
        FileQueueStore s = new FileQueueStore(f);
        for (int i = 0; i < 5; i++) {
            List<Map<String, Object>> ops = new ArrayList<>();
            ops.add(op("delete", "t" + i, i));
            s.save(ops, i);
        }
        assertEquals(1, d.list().length);
        assertEquals("t4", s.load().get(0).get("id"));
        assertEquals(4, s.loadRejected());
    }

    @Test
    public void savingAnEmptyQueueEmptiesTheFile() throws Exception {
        File f = new File(dir(), "q.json");
        FileQueueStore s = new FileQueueStore(f);
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(op("delete", "1", 1));
        s.save(ops, 0);
        s.save(new ArrayList<Map<String, Object>>(), 0);
        assertTrue(new FileQueueStore(f).load().isEmpty());
    }

    @Test
    public void textInAnyLanguageAndEmojiSurvive() throws Exception {
        File f = new File(dir(), "q.json");
        String title = "\u091F\u093E\u0938\u094D\u0915 \u2014 lab report \uD83D\uDE80 \"quoted\" \\ back";
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(addOp(title));
        new FileQueueStore(f).save(ops, 0);
        @SuppressWarnings("unchecked")
        Map<String, Object> task = (Map<String, Object>) new FileQueueStore(f).load().get(0).get("task");
        assertEquals(title, task.get("title"));
    }

    @Test
    public void aSaveThatCannotBeWrittenNeverThrows() throws Exception {
        File d = dir();
        File blocker = new File(d, "not-a-folder");
        Files.write(blocker.toPath(), new byte[]{1});
        FileQueueStore s = new FileQueueStore(new File(blocker, "q.json"));   // the parent is a file, so nothing can be written
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(op("delete", "1", 1));
        s.save(ops, 0);
        assertTrue(s.problem(), s.problem().contains("could not be saved"));
    }

    @Test
    public void numbersComeBackAsWholeNumbers() throws Exception {
        File f = new File(dir(), "q.json");
        List<Map<String, Object>> ops = new ArrayList<>();
        ops.add(addOp("x"));
        new FileQueueStore(f).save(ops, 0);
        Map<String, Object> got = new FileQueueStore(f).load().get(0);
        assertTrue(got.get("at_ms") instanceof Long);
        @SuppressWarnings("unchecked")
        Map<String, Object> task = (Map<String, Object>) got.get("task");
        assertEquals(2L, task.get("imp"));
    }
}
