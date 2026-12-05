package com.ksm.central.v2.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * A fake cloud that checks every task write against the rules ({@link TaskRules}) before applying it, like the real server.
 * A write the rules refuse is recorded in {@code denied}, is NOT applied, and throws a {@link CloudException} of kind
 * REJECTED (the Python fake raises a plain CloudError there; Java tells the two apart, see {@link TaskOps}).
 */
final class RulesCloud extends MemoryTreeCloud {
    final List<String> denied = new ArrayList<>();
    int checked;

    RulesCloud(LongSupplier clock) {
        super(clock);
    }

    private void allow(Map<String, Object> updates) {
        checked++;
        String why = TaskRules.check(tree, updates);
        if (why != null) {
            denied.add(why);
            throw new CloudException(CloudException.Kind.REJECTED, "permission_denied");
        }
    }

    @Override
    public synchronized void update(String path, Map<String, Object> mapping) {
        check();
        Map<String, Object> abs = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : mapping.entrySet()) {
            abs.put(stripEnd(path) + "/" + e.getKey(), e.getValue());
        }
        allow(abs);
        super.update(path, mapping);
    }

    @Override
    public synchronized TxResult transaction(String path, final TxFunction fn) {
        check();
        Object node = node(path);
        Object neu;
        try {
            neu = fn.apply(node == null ? null : PyValue.copy(node));
        } catch (TransactionAbort a) {
            return new TxResult(false, node == null ? null : PyValue.copy(node));
        }
        Map<String, Object> w = new LinkedHashMap<>();
        w.put(path, neu);
        allow(w);
        final Object chosen = neu;
        return super.transaction(path, new TxFunction() {
            @Override
            public Object apply(Object current) {
                return chosen;
            }
        });
    }
}
