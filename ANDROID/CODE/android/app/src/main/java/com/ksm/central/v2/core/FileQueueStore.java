package com.ksm.central.v2.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The waiting task operations in ONE JSON file, the twin of the queue file of the desktop's {@code TaskOps}
 * ({@code {"version": 1, "ops": [...], "rejected": N}}). It survives closing the app and a restart of the phone.
 * <ul>
 * <li>Every save writes a temporary file in the same folder, forces it to disk and renames it over the real file, so a crash in
 * the middle never leaves half a file.</li>
 * <li>A file that cannot be read is moved aside as {@code <name>.corrupt-<yyyyMMdd-HHmmss>} (never deleted, so nothing is lost
 * silently); the queue then starts empty and {@link #problem()} says so, for the log.</li>
 * <li>An entry without {@code op} and {@code id} is skipped, as on the desktop.</li>
 * </ul>
 * Pure Java (java.io / java.nio.file), so it is tested on the JVM. Thread safe. It never throws.
 */
public final class FileQueueStore implements QueueStore {
    private final File file;
    private int rejected;
    private String problem = "";

    public FileQueueStore(File file) {
        this.file = file;
    }

    @Override
    public synchronized List<Map<String, Object>> load() {
        List<Map<String, Object>> out = new ArrayList<>();
        rejected = 0;
        problem = "";
        if (!file.exists()) {
            return out;
        }
        try {
            Object data = Json.parse(readAll());
            if (!(data instanceof Map)) {
                throw new IllegalArgumentException("unexpected shape");
            }
            Map<?, ?> m = (Map<?, ?>) data;
            Object ops = m.get("ops");
            if (ops != null && !(ops instanceof List)) {
                throw new IllegalArgumentException("ops is not a list");
            }
            if (ops instanceof List) {
                for (Object o : (List<?>) ops) {
                    if (o instanceof Map) {
                        Map<?, ?> op = (Map<?, ?>) o;
                        if (op.get("op") != null && op.get("id") != null && !"".equals(op.get("op")) && !"".equals(op.get("id"))) {
                            out.add(PyValue.copyMap(castMap(o)));
                        }
                    }
                }
            }
            Long r = PyValue.toInt(m.get("rejected"));
            rejected = r == null || r < 0 ? 0 : (int) Math.min(r, Integer.MAX_VALUE);
            return out;
        } catch (RuntimeException | IOException e) {
            out.clear();
            rejected = 0;
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            File aside = new File(file.getParentFile(), file.getName() + ".corrupt-" + stamp);
            boolean moved = file.renameTo(aside);
            problem = "The waiting-changes file could not be read (" + e.getClass().getSimpleName() + "); "
                    + (moved ? "it was kept as " + aside.getName() + " and " : "") + "the queue starts empty.";
            return out;
        }
    }

    @Override
    public synchronized int loadRejected() {
        return rejected;
    }

    /** Empty, or one sentence about a damaged file found by the last {@link #load()} (for the log). */
    public synchronized String problem() {
        return problem;
    }

    @Override
    public synchronized void save(List<Map<String, Object>> ops, int rejectedCount) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("version", (long) TaskOps.QUEUE_VERSION);
            payload.put("ops", new ArrayList<Object>(ops));
            payload.put("rejected", (long) rejectedCount);
            byte[] bytes = Json.stringify(payload).getBytes(StandardCharsets.UTF_8);
            File dir = file.getAbsoluteFile().getParentFile();
            if (dir != null && !dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File tmp = File.createTempFile(".ops-", ".tmp", dir);
            try {
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(bytes);
                    out.flush();
                    out.getFD().sync();
                }
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException | UnsupportedOperationException e) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                if (tmp.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
        } catch (IOException | RuntimeException e) {
            problem = "The waiting changes could not be saved (" + e.getClass().getSimpleName() + ").";
        }
    }

    private String readAll() throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object o) {
        return (Map<String, Object>) o;
    }
}
