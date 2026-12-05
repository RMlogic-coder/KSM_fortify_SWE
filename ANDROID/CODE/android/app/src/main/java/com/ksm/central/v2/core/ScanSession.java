package com.ksm.central.v2.core;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/** The scan workflow of the desktop's WebAPI (start_screen_scan, _run_screen_scan) for a phone image: one scan at a time, text result or error, a text-only online copy. */
public final class ScanSession {
    public interface Listener {
        void onScanChanged();
    }

    /** What the status line shows about the last good scan. */
    public static final class Meta {
        public final String model;
        public final int origWidth;
        public final int origHeight;
        public final int sentWidth;
        public final int sentHeight;
        public final double kb;
        public final double apiSeconds;

        Meta(String model, ScanImage i, double apiSeconds) {
            this.model = model;
            this.origWidth = i.origWidth;
            this.origHeight = i.origHeight;
            this.sentWidth = i.sentWidth;
            this.sentHeight = i.sentHeight;
            this.kb = Math.round(i.jpeg.length / 1024.0 * 10.0) / 10.0;
            this.apiSeconds = apiSeconds;
        }
    }

    /** Phone scans are recorded as monitor 1 (the one and only screen), like the desktop's primary. */
    public static final int PHONE_MONITOR = 1;

    private final ScanEngine engine;
    private final SettingsRepository settings;
    private final Executor executor;
    private final Redactor redactor;
    private final RecordSync records;            // null = not kept online
    private final Object lock = new Object();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private ScanImage image;
    private String stage = "idle";
    private String text = "";
    private String error = "";
    private Meta meta;
    private boolean running;

    public ScanSession(ScanEngine engine, SettingsRepository settings, Executor executor, Redactor redactor, RecordSync records) {
        this.engine = engine;
        this.settings = settings;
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
            l.onScanChanged();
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

    public String stage() {
        synchronized (lock) {
            return stage;
        }
    }

    public String text() {
        synchronized (lock) {
            return text;
        }
    }

    public String error() {
        synchronized (lock) {
            return error;
        }
    }

    public Meta meta() {
        synchronized (lock) {
            return meta;
        }
    }

    /** The image chosen for the next scan (or null). */
    public ScanImage image() {
        synchronized (lock) {
            return image;
        }
    }

    /** Chooses the image (gallery, camera or share sheet); refused while a scan runs. */
    public boolean setImage(ScanImage i) {
        synchronized (lock) {
            if (running) {
                return false;
            }
            image = i;
            error = "";
        }
        changed();
        return true;
    }

    /** Scans the chosen image: false when there is no image, no key, or a scan already runs ("A scan is already running."). */
    public boolean start(final String question) {
        final ScanImage img;
        synchronized (lock) {
            if (running || image == null || !engine.available()) {
                return false;
            }
            running = true;
            stage = "asking AI";
            error = "";
            img = image;
        }
        changed();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                perform(img, question == null ? "" : question);
            }
        });
        return true;
    }

    private void perform(ScanImage img, String question) {
        long t0 = System.nanoTime();
        try {
            String answer = engine.analyze(img.jpeg, question);
            double secs = Math.round((System.nanoTime() - t0) / 1e9 * 100.0) / 100.0;
            String model = settings.get("SCREEN_MODEL_ID");
            synchronized (lock) {
                text = answer;
                error = "";
                meta = new Meta(model, img, secs);
            }
            if (records != null) {
                try {
                    records.recordScan(question, answer, PHONE_MONITOR, model);   // text only: the image is never passed on
                } catch (RuntimeException e) {
                    // the online copy must never break the scan
                }
            }
        } catch (RuntimeException e) {
            String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            synchronized (lock) {
                error = redactor.redact(m);
            }
        } finally {
            synchronized (lock) {
                running = false;
                stage = "idle";
            }
            changed();
        }
    }
}
