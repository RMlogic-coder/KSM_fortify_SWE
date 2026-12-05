package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Replays the scripted run that the Python {@code TaskOps} made ({@code ops_golden.json}) and demands the SAME answers for
 * every step and the SAME final Firebase tree, byte for byte (ids, history keys, times, texts).
 */
public class TaskOpsGoldenTest {
    private static DoubleSupplier cycle(final List<Object> values) {
        return new DoubleSupplier() {
            int i = 0;

            @Override
            public double getAsDouble() {
                return ((Number) values.get(i++ % values.size())).doubleValue();
            }
        };
    }

    private static String ref(List<String> ids, Object v) {
        if (v instanceof String && ((String) v).startsWith("@")) {
            return ids.get(Integer.parseInt(((String) v).substring(1)));
        }
        return (String) v;
    }

    private static int num(Object o) {
        return ((Number) o).intValue();
    }

    private static void runFirst(Map<String, Object> golden, MemoryTreeCloud cloud, TaskOps[] opsOut, List<String> problems) {
        List<Object> steps = MiniJson.list(golden.get("steps"));
        List<Object> results = MiniJson.list(golden.get("results"));
        TaskOps ops = new TaskOps(cloud, null, null, new TestClock(((Number) golden.get("start")).longValue(), 1000),
                cycle(MiniJson.list(golden.get("rands"))));
        opsOut[0] = ops;
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> s = MiniJson.map(steps.get(i));
            Map<String, Object> want = MiniJson.map(results.get(i));
            String call = (String) s.get("call");
            OpResult r = null;
            if (call.equals("offline")) {
                cloud.online = !Boolean.TRUE.equals(s.get("value"));
            } else if (call.equals("flush")) {
                TaskOps.FlushResult f = ops.flush();
                if (f.sent != num(want.get("sent")) || f.left != num(want.get("left"))) {
                    problems.add("step " + i + " flush: sent " + f.sent + " left " + f.left + ", Python " + want);
                }
            } else if (call.equals("add")) {
                r = ops.addTask((String) s.get("title"), num(s.get("imp")), num(s.get("urg")), s.get("expected_at"),
                        s.get("created_at"), "Created.", (String) s.get("task_id"));
            } else if (call.equals("move")) {
                r = ops.moveTask(ref(ids, s.get("id")), num(s.get("imp")), num(s.get("urg")), s.get("line") == null ? "" : (String) s.get("line"));
            } else if (call.equals("set_fields")) {
                String title = s.containsKey("title") ? (String) s.get("title") : null;
                Object exp = s.containsKey("expected_at") ? s.get("expected_at") : TaskOps.UNCHANGED;
                r = ops.setFields(ref(ids, s.get("id")), title, exp, s.get("line") == null ? "" : (String) s.get("line"));
            } else if (call.equals("append_history")) {
                r = ops.appendHistory(ref(ids, s.get("id")), (String) s.get("line"), (String) s.get("key"));
            } else if (call.equals("set_done")) {
                r = ops.setDone(ref(ids, s.get("id")), Boolean.TRUE.equals(s.get("done")));
            } else if (call.equals("delete")) {
                r = ops.deleteTask(ref(ids, s.get("id")));
            } else if (call.equals("escalate")) {
                r = ops.escalateTask(ref(ids, s.get("id")), num(s.get("urg")), (String) s.get("key"), (String) s.get("line"));
            } else {
                throw new IllegalStateException("unknown call " + call);
            }
            if (r != null) {
                boolean ok = Boolean.TRUE.equals(want.get("ok"));
                // The Python run says task_id '' for a refused move or add that never got an id; Java keeps the id it was given.
                // Everything else (ok, state, and the id of every accepted operation) must be identical.
                if (r.ok != ok || !r.state.equals(want.get("state"))
                        || (ok && !r.taskId.equals(want.get("task_id")))) {
                    problems.add("step " + i + " " + call + ": Java " + r + ", Python " + want);
                }
            }
            ids.add(r == null ? "" : r.taskId);
        }
        cloud.online = true;
    }

    @Test
    public void everyStepAndTheFinalTreeAreTheSameAsPython() {
        Map<String, Object> golden = MiniJson.map(MiniJson.resource("ops_golden.json"));
        MemoryTreeCloud cloud = new MemoryTreeCloud(new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return 1793700000000L;
            }
        });
        TaskOps[] ops = new TaskOps[1];
        List<String> problems = new ArrayList<>();
        runFirst(golden, cloud, ops, problems);
        assertTrue(problems.toString(), problems.isEmpty());
        assertEquals(MiniJson.map(golden.get("tree")), cloud.tree);
        assertEquals(num(golden.get("pending")), ops[0].pendingCount());
        assertEquals(num(golden.get("rejected")), ops[0].status().rejected);
        assertEquals(golden.get("state"), ops[0].status().state);
    }

    @Test
    public void everyWriteOfTheScriptIsAcceptedByTheRulesCopy() {
        Map<String, Object> golden = MiniJson.map(MiniJson.resource("ops_golden.json"));
        RulesCloud cloud = new RulesCloud(new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return 1793700000000L;
            }
        });
        TaskOps[] ops = new TaskOps[1];
        List<String> problems = new ArrayList<>();
        runFirst(golden, cloud, ops, problems);
        assertTrue(problems.toString(), problems.isEmpty());
        assertTrue("nothing was refused: " + cloud.denied, cloud.denied.isEmpty());
        assertTrue("the rules copy really looked at the writes", cloud.checked >= 20);
        assertEquals(0, ops[0].status().rejected);
        assertEquals(MiniJson.map(golden.get("tree")), cloud.tree);
    }
}
