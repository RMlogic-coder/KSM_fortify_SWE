package com.ksm.central.v2.core;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.List;

/** The audit workflow of the desktop's WebAPI: one audit at a time, the result (or "[ERROR]: ...") kept as text, a finished audit queued for the online copy. */
public final class AuditSession {
    public interface Listener {
        void onAuditChanged();
    }

    private final AuditEngine engine;
    private final Supplier<String> matrixJson;
    private final Executor executor;
    private final Redactor redactor;
    private final RecordSync records;            // null = not kept online
    private final Object lock = new Object();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private String text = "";
    private boolean running;

    public AuditSession(AuditEngine engine, Supplier<String> matrixJson, Executor executor, Redactor redactor, RecordSync records) {
        this.engine = engine;
        this.matrixJson = matrixJson;
        this.executor = executor;
        this.redactor = redactor;
        this.records = records;
    }

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        for (Listener l : listeners) {
            l.onAuditChanged();
        }
    }

    public boolean available() {
        return engine.available();
    }

    public boolean isRunning() {
        synchronized (lock) {
            return running;
        }
    }

    /** The last result, or "" (an error starts with "[ERROR]: "). */
    public String text() {
        synchronized (lock) {
            return text;
        }
    }

    /** RUN FULL MATRIX AUDIT: false when no Gemini key is saved or an audit already runs. */
    public boolean start() {
        synchronized (lock) {
            if (!engine.available() || running) {
                return false;
            }
            running = true;
        }
        changed();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                perform();
            }
        });
        return true;
    }

    private void perform() {
        try {
            String result = engine.run(matrixJson.get());
            synchronized (lock) {
                text = result;
            }
            if (records != null) {
                try {
                    records.recordAudit(result);
                } catch (RuntimeException e) {
                    // the online copy must never break the audit
                }
            }
        } catch (RuntimeException e) {
            String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            synchronized (lock) {
                text = "[ERROR]: " + redactor.redact(m);
            }
        } finally {
            synchronized (lock) {
                running = false;
            }
            changed();
        }
    }
}
