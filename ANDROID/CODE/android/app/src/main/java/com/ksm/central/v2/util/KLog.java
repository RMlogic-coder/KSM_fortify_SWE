package com.ksm.central.v2.util;

import android.os.Handler;
import android.os.Looper;

import com.ksm.central.v2.core.LogLevel;
import com.ksm.central.v2.core.LogScrubber;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The app's log: a ring buffer for the Debug screen plus a rotating file {@code ksm.log}. Every line passes the
 * scrubber first, so a saved key (or key-shaped text) never reaches the buffer or the file.
 * Line format follows the desktop: {@code time | LEVEL | tag | message}.
 */
public final class KLog {
    /** One line in the buffer. */
    public static final class Entry {
        public final long seq;
        public final long time;
        public final LogLevel level;
        public final String tag;
        public final String msg;

        Entry(long seq, long time, LogLevel level, String tag, String msg) {
            this.seq = seq;
            this.time = time;
            this.level = level;
            this.tag = tag;
            this.msg = msg;
        }

        public String format() {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(time))
                    + " | " + level.padded() + " | " + tag + " | " + msg;
        }
    }

    public interface Listener {
        void onLogChanged();
    }

    /** Where the scrubber gets the saved secrets from. */
    public interface SecretSource {
        Collection<String> secrets();
    }

    private static final int MAX_ENTRIES = 2000;
    private static final long MAX_FILE_BYTES = 1_000_000L;

    private static final ArrayDeque<Entry> BUFFER = new ArrayDeque<>();
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService FILE_IO = Executors.newSingleThreadExecutor();
    private static final Object LOCK = new Object();

    private static long counter = 0;
    private static LogLevel minLevel = LogLevel.DEBUG;
    private static File logFile;
    private static SecretSource secretSource;
    private static boolean notifyPending = false;

    private KLog() {
    }

    public static void init(File dir) {
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        logFile = new File(dir, "ksm.log");
    }

    public static File getLogFile() {
        return logFile;
    }

    public static void setSecretSource(SecretSource source) {
        secretSource = source;
    }

    public static void setMinLevel(String name) {
        minLevel = LogLevel.fromName(name);
    }

    public static String redact(String text) {
        Collection<String> secrets = null;
        try {
            secrets = secretSource == null ? null : secretSource.secrets();
        } catch (RuntimeException e) {
            // redaction must never break logging
        }
        return LogScrubber.redact(text, secrets);
    }

    public static void addListener(Listener l) {
        LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    public static void d(String tag, String msg) {
        log(LogLevel.DEBUG, tag, msg, null);
    }

    public static void i(String tag, String msg) {
        log(LogLevel.INFO, tag, msg, null);
    }

    public static void w(String tag, String msg) {
        log(LogLevel.WARNING, tag, msg, null);
    }

    public static void e(String tag, String msg) {
        log(LogLevel.ERROR, tag, msg, null);
    }

    public static void e(String tag, String msg, Throwable t) {
        log(LogLevel.ERROR, tag, msg, t);
    }

    public static void w(String tag, String msg, Throwable t) {
        log(LogLevel.WARNING, tag, msg, t);
    }

    private static void log(LogLevel level, String tag, String msg, Throwable t) {
        if (level.rank < minLevel.rank) {
            return;
        }
        String text = msg == null ? "" : msg;
        if (t != null) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            text = text + "\n" + sw.toString().trim();
        }
        final Entry entry;
        synchronized (LOCK) {
            entry = new Entry(++counter, System.currentTimeMillis(), level, tag, redact(text));
            BUFFER.addLast(entry);
            while (BUFFER.size() > MAX_ENTRIES) {
                BUFFER.removeFirst();
            }
        }
        writeToFile(entry.format());
        notifyListeners();
    }

    /** A copy of the buffer, oldest first. */
    public static List<Entry> snapshot() {
        synchronized (LOCK) {
            return new ArrayList<>(BUFFER);
        }
    }

    public static void clearBuffer() {
        synchronized (LOCK) {
            BUFFER.clear();
        }
        notifyListeners();
    }

    private static void notifyListeners() {
        synchronized (LOCK) {
            if (notifyPending) {
                return;
            }
            notifyPending = true;
        }
        MAIN.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (LOCK) {
                    notifyPending = false;
                }
                for (Listener l : LISTENERS) {
                    l.onLogChanged();
                }
            }
        }, 150);
    }

    private static void writeToFile(final String line) {
        final File f = logFile;
        if (f == null) {
            return;
        }
        FILE_IO.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (f.length() > MAX_FILE_BYTES) {
                        File old = new File(f.getParentFile(), "ksm.log.1");
                        //noinspection ResultOfMethodCallIgnored
                        old.delete();
                        //noinspection ResultOfMethodCallIgnored
                        f.renameTo(old);
                    }
                    try (FileOutputStream out = new FileOutputStream(f, true)) {
                        out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                } catch (Exception ignored) {
                    // logging must never crash the app
                }
            }
        });
    }
}
