package com.ksm.central.v2.core;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase A15: import of {@code .env} text, backup and restore of the settings, the Java twin of the desktop's
 * {@code import_pairs}, {@code parse_env_text}, {@code import_env_text}, {@code export_json} and {@code import_json}
 * (settings_store.py). A backup holds the saved NON-secret values only; secrets are never exported. Pure Java.
 */
public final class SettingsPorter {
    public static final int BACKUP_VERSION = 1;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** The desktop's SettingsError: a sentence for the person. */
    public static final class PorterException extends RuntimeException {
        public PorterException(String message) {
            super(message);
        }
    }

    /** What an import did: keys imported, skipped (already saved), and problems ("KEY: reason"). */
    public static final class Report {
        public final List<String> imported = new ArrayList<>();
        public final List<String> skipped = new ArrayList<>();
        public final List<String> problems = new ArrayList<>();
        public final List<String> restart = new ArrayList<>();
    }

    private final SettingsRepository repo;
    private final Clock clock;

    public SettingsPorter(SettingsRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    /** Used for .env text and for restoring a backup. Unknown keys and empty values are ignored. */
    public Report importPairs(Map<String, ?> pairs, boolean overwrite) {
        Report r = new Report();
        for (Map.Entry<String, ?> e : pairs.entrySet()) {
            SettingDef d = SettingDefs.find(e.getKey());
            if (d == null) {
                continue;
            }
            Object raw = e.getValue();
            String text = raw == null ? "" : raw instanceof String ? (String) raw : String.valueOf(raw);
            if (SettingValidator.pyStrip(text).isEmpty()) {
                continue;
            }
            if (repo.hasStored(e.getKey()) && !overwrite) {
                r.skipped.add(e.getKey());
                continue;
            }
            Validation v = repo.set(e.getKey(), text);
            if (v.ok) {
                r.imported.add(e.getKey());
                if (d.restart) {
                    r.restart.add(e.getKey());
                }
            } else {
                r.problems.add(e.getKey() + ": " + v.error);
            }
        }
        return r;
    }

    public Report importEnvText(String text, boolean overwrite) {
        Map<String, String> pairs = parseEnvText(text == null ? "" : text);
        boolean any = false;
        for (String k : pairs.keySet()) {
            if (SettingDefs.find(k) != null) {
                any = true;
            }
        }
        if (!any) {
            throw new PorterException("No KSM settings were found in that text. Expected lines like GROQ_API_KEY=...");
        }
        return importPairs(pairs, overwrite);
    }

    /** Backup text: saved normal settings only. Secrets are never exported (only their names). */
    public String exportJson() {
        Map<String, Object> values = new LinkedHashMap<>();
        List<Object> secrets = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (SettingDef d : SettingDefs.ALL) {
            keys.add(d.key);
        }
        java.util.Collections.sort(keys);
        for (String k : keys) {
            if (!repo.hasStored(k)) {
                continue;
            }
            if (SettingDefs.find(k).isSecret()) {
                secrets.add(k);
            } else {
                values.put(k, repo.get(k));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ksm_settings_backup", (long) BACKUP_VERSION);
        out.put("exported", LocalDateTime.now(clock).format(STAMP));
        out.put("values", values);
        out.put("secrets_set", secrets);
        out.put("note", "API keys are not included. Add them again after restoring.");
        return Json.stringify(out);
    }

    @SuppressWarnings("unchecked")
    public Report importJson(String text, boolean overwrite) {
        Object data;
        try {
            data = Json.parse(text);
        } catch (RuntimeException e) {
            throw new PorterException("That is not valid JSON (" + e.getMessage() + ").");
        }
        if (!(data instanceof Map) || !((Map<String, Object>) data).containsKey("ksm_settings_backup")) {
            throw new PorterException("That is not a KSM settings backup.");
        }
        Object vals = ((Map<String, Object>) data).get("values");
        Map<String, Object> pick = new LinkedHashMap<>();
        if (vals instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) vals).entrySet()) {
                SettingDef d = SettingDefs.find(e.getKey());
                if (d != null && !d.isSecret()) {
                    pick.put(e.getKey(), e.getValue());
                }
            }
        }
        return importPairs(pick, overwrite);
    }

    // ------------------------------------------------------------------ .env text (python-dotenv rules)

    /** KEY=value lines, {@code export KEY=value}, '..' and ".." quotes (also over several lines), # comments; KEY alone gives "". */
    public static Map<String, String> parseEnvText(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            int eol = text.indexOf('\n', i);
            if (eol < 0) {
                eol = n;
            }
            String line = text.substring(i, eol);
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                i = eol + 1;
                continue;
            }
            int p = 0;
            while (p < line.length() && Character.isWhitespace(line.charAt(p))) {
                p++;
            }
            if (line.startsWith("export", p) && p + 6 < line.length() && Character.isWhitespace(line.charAt(p + 6))) {
                p += 6;
                while (p < line.length() && Character.isWhitespace(line.charAt(p))) {
                    p++;
                }
            }
            int eq = line.indexOf('=', p);
            if (eq < 0) {
                String key = line.substring(p).trim();
                if (!key.isEmpty() && !key.startsWith("#")) {
                    out.put(key, "");
                }
                i = eol + 1;
                continue;
            }
            String key = line.substring(p, eq).trim();
            int v = i + eq + 1;
            while (v < n && (text.charAt(v) == ' ' || text.charAt(v) == '\t')) {
                v++;
            }
            if (key.isEmpty() || key.indexOf(' ') >= 0) {
                i = eol + 1;
                continue;
            }
            if (v < n && (text.charAt(v) == '\'' || text.charAt(v) == '"')) {
                char q = text.charAt(v);
                StringBuilder sb = new StringBuilder();
                int j = v + 1;
                boolean closed = false;
                while (j < n) {
                    char c = text.charAt(j);
                    if (c == '\\' && j + 1 < n) {
                        char x = text.charAt(j + 1);
                        if (q == '\'') {
                            if (x == '\\' || x == '\'') {
                                sb.append(x);
                                j += 2;
                                continue;
                            }
                        } else {
                            String m = "\\'\"abfnrtv";
                            String r = "\\'\"\u0007\b\f\n\r\t\u000b";
                            int k = m.indexOf(x);
                            if (k >= 0) {
                                sb.append(r.charAt(k));
                                j += 2;
                                continue;
                            }
                        }
                    }
                    if (c == q) {
                        closed = true;
                        break;
                    }
                    sb.append(c);
                    j++;
                }
                if (closed) {
                    out.put(key, sb.toString());
                    int e2 = text.indexOf('\n', j);
                    i = e2 < 0 ? n : e2 + 1;
                    continue;
                }
            }
            int e3 = text.indexOf('\n', v);
            if (e3 < 0) {
                e3 = n;
            }
            String val = text.substring(v, e3).replaceAll("\\r$", "");
            val = val.replaceFirst("\\s+#.*$", "").trim();
            out.put(key, val);
            i = e3 + 1;
        }
        return out;
    }
}
