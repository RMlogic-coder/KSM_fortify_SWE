package com.ksm.central.v2.core;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** The matrix as the AI gets it: the Java twin of {@code json.dumps(all_tasks(), indent=2)} (ASCII-escaped, local times). */
public final class MatrixJson {
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    private MatrixJson() {
    }

    public static String of(List<MatrixCard> cards, ZoneId zone) {
        if (cards.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < cards.size(); i++) {
            MatrixCard c = cards.get(i);
            sb.append("  {\n");
            field(sb, "id", q(c.id), true);
            field(sb, "title", q(c.title), true);
            field(sb, "imp", String.valueOf(c.imp), true);
            field(sb, "urg", String.valueOf(c.urg), true);
            field(sb, "created_at", q(local(c.createdUtc, zone)), true);
            field(sb, "expected_at", q(local(c.dueUtc, zone)), true);
            if (c.history.isEmpty()) {
                sb.append("    \"history\": []\n");
            } else {
                sb.append("    \"history\": [\n");
                for (int h = 0; h < c.history.size(); h++) {
                    sb.append("      ").append(q(c.history.get(h))).append(h + 1 < c.history.size() ? ",\n" : "\n");
                }
                sb.append("    ]\n");
            }
            sb.append(i + 1 < cards.size() ? "  },\n" : "  }\n");
        }
        return sb.append("]").toString();
    }

    private static void field(StringBuilder sb, String key, String value, boolean comma) {
        sb.append("    \"").append(key).append("\": ").append(value).append(comma ? ",\n" : "\n");
    }

    private static String local(String utc, ZoneId zone) {
        try {
            return LOCAL.format(Instant.parse(utc).atZone(zone));
        } catch (RuntimeException e) {
            return utc == null ? "" : utc;
        }
    }

    private static String q(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (ch < 0x20 || ch > 0x7e) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.append('"').toString();
    }
}
