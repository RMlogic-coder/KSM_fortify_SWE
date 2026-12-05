package com.ksm.central.v2.data;

import com.ksm.central.v2.util.KLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The saved copy of the tasks on the phone (one JSON file). It is only a starting picture for airplane mode and a fast start:
 * it is NEVER uploaded, and the first live snapshot from Firebase replaces it. Written to a temporary file first, so a crash in
 * the middle never leaves a half-written copy.
 */
public final class TaskCacheFile {
    private static final String TAG = "TaskCache";
    private final File file;

    public TaskCacheFile(File file) {
        this.file = file;
    }

    /** The saved text, or null when there is no copy (or it cannot be read at all). */
    public synchronized String read() {
        if (!file.exists()) {
            return null;
        }
        try (InputStream in = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            KLog.w(TAG, "The saved task copy could not be read: " + e.getClass().getSimpleName());
            return "";
        }
    }

    /** Keeps a damaged copy under another name, so the next start begins clean. */
    public synchronized void setAside() {
        File aside = new File(file.getParentFile(), file.getName() + ".corrupt");
        //noinspection ResultOfMethodCallIgnored
        file.renameTo(aside);
    }

    public synchronized void write(String text) {
        File dir = file.getParentFile();
        if (dir != null && !dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File tmp = new File(dir, file.getName() + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                if (!tmp.renameTo(file)) {
                    KLog.w(TAG, "The task copy could not be saved (rename failed)");
                }
            }
        } catch (IOException e) {
            KLog.w(TAG, "The task copy could not be saved: " + e.getClass().getSimpleName());
        }
    }
}
