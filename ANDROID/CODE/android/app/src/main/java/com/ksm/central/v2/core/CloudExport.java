package com.ksm.central.v2.core;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * EXPORT CLOUD DATA (phase A19): everything the online copy keeps (tasks, audits, scans, chats) as one JSON text. The Java twin of
 * {@code SyncEngine.export_all} plus the payload of {@code WebAPI.export_cloud_data}. Download only: it reads, never writes. Saved keys
 * are removed from all text. Nothing partial: if any read fails the result is an error and no text. Never throws.
 */
public final class CloudExport {
    public static final int SCHEMA_VERSION = 1;
    private static final Pattern SEGMENT = Pattern.compile("^[A-Za-z0-9_\\-:@+~]+$");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** The outcome: {@code ok} with {@code text}, {@code counts} and a suggested {@code fileName}, or an {@code error}. */
    public static final class Result {
        public final boolean ok;
        public final String error;
        public final String text;
        public final String fileName;
        public final Map<String, Integer> counts;

        Result(boolean ok, String error, String text, String fileName, Map<String, Integer> counts) {
            this.ok = ok;
            this.error = error;
            this.text = text;
            this.fileName = fileName;
            this.counts = counts;
        }
    }

    private CloudExport() {
    }

    public static Result run(CloudStore cloud, Redactor redactor, Clock clock) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("tasks", mapOrEmpty(cloud.get("ksm/tasks")));
            data.put("audits", mapOrEmpty(cloud.get(RecordSync.AUDIT_ROOT)));
            data.put("scans", mapOrEmpty(cloud.get(RecordSync.SCAN_ROOT)));
            Map<String, Object> chats = new LinkedHashMap<>();
            List<String> ids = new ArrayList<>();
            for (String k : cloud.keys(ChatSync.CHAT_ROOT)) {
                if (SEGMENT.matcher(k).matches()) {
                    ids.add(k);
                }
            }
            Collections.sort(ids);
            for (String sid : ids) {
                Object raw = cloud.get(ChatSync.CHAT_ROOT + "/" + sid);
                if (raw instanceof Map) {
                    chats.put(sid, raw);
                }
            }
            data.put("chats", chats);
            Object clean = redact(data, redactor == null ? Redactor.NONE : redactor);
            Map<String, Object> payload = new LinkedHashMap<>();
            LocalDateTime now = LocalDateTime.now(clock);
            payload.put("schema", (long) SCHEMA_VERSION);
            payload.put("exported_at", now.format(STAMP));
            payload.putAll(asMap(clean));
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : asMap(clean).entrySet()) {
                counts.put(e.getKey(), asMap(e.getValue()).size());
            }
            return new Result(true, "", Json.stringify(payload), "ksm-cloud-export-" + now.format(FILE_STAMP) + ".json", counts);
        } catch (Exception e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            return new Result(false, (redactor == null ? m : redactor.redact(m)).isEmpty() ? "Export failed." : (redactor == null ? m : redactor.redact(m)),
                    "", "", Collections.<String, Integer>emptyMap());
        }
    }

    private static Map<String, Object> mapOrEmpty(Object v) {
        return v instanceof Map ? asMap(v) : new LinkedHashMap<String, Object>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        return v instanceof Map ? (Map<String, Object>) v : new LinkedHashMap<String, Object>();
    }

    /** The twin of redact_values: every text inside the value goes through the redactor. */
    static Object redact(Object v, Redactor r) {
        if (v instanceof String) {
            return r.redact((String) v);
        }
        if (v instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                out.put(String.valueOf(e.getKey()), redact(e.getValue(), r));
            }
            return out;
        }
        if (v instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<?>) v) {
                out.add(redact(o, r));
            }
            return out;
        }
        return v;
    }
}
