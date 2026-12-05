package com.ksm.central.v2.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;
import java.util.Map;

/**
 * Proves the Java copy of the task rules ({@link TaskRules}) gives the same answer as the REAL rules simulator on the 76
 * recorded cases (every write TaskOps makes, plus deliberately bad variants).
 */
public class TaskRulesTest {
    @Test
    public void agreesWithTheRealRulesSimulatorOnEveryRecordedCase() {
        List<Object> cases = MiniJson.list(MiniJson.resource("rules_cases.json"));
        assertTrue(cases.size() >= 70);
        int allowed = 0;
        for (Object o : cases) {
            Map<String, Object> c = MiniJson.map(o);
            Map<String, Object> tree = c.get("tree") == null ? null : MiniJson.map(c.get("tree"));
            String why = TaskRules.check(tree, MiniJson.map(c.get("updates")));
            boolean want = Boolean.TRUE.equals(c.get("allowed"));
            assertEquals("case '" + c.get("label") + "' (real rules: " + c.get("reason") + "; Java said: " + why + ")", want, why == null);
            if (want) {
                allowed++;
            }
        }
        assertTrue("the fixture holds both kinds", allowed > 20 && allowed < cases.size() - 20);
    }

    @Test
    public void aWriteWithoutTheServerClockIsRefused() {
        Map<String, Object> tree = MiniJson.map(MiniJson.parse(
                "{\"ksm\":{\"tasks\":{\"a\":{\"title\":\"T\",\"imp\":1,\"urg\":1,\"created_at\":\"2026-11-01T00:00:00Z\",\"updated_at\":5}}}}"));
        Map<String, Object> u = MiniJson.map(MiniJson.parse("{\"ksm/tasks/a/title\":\"x\"}"));
        assertNotNull(TaskRules.check(tree, u));
        Map<String, Object> ok = MiniJson.map(MiniJson.parse("{\"ksm/tasks/a/title\":\"x\",\"ksm/tasks/a/updated_at\":{\".sv\":\"timestamp\"}}"));
        assertNull(TaskRules.check(tree, ok));
    }

    @Test
    public void writesOutsideTasksAreNotJudgedHere() {
        Map<String, Object> u = MiniJson.map(MiniJson.parse("{\"ksm/meta/schema\":2}"));
        assertNull(TaskRules.check(null, u));
    }
}
