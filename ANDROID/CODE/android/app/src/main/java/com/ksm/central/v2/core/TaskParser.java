package com.ksm.central.v2.core;

import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns the model's structured "task :- ..." text into tasks: the Java twin of {@code AIAssistant.parse_tasks}. Bad blocks are skipped, never thrown. */
public final class TaskParser {
    private static final int F = Pattern.CASE_INSENSITIVE | RegexFlags.UNICODE_CLASS | Pattern.UNICODE_CASE;
    private static final Pattern SPLIT = Pattern.compile("(?=task\\s?:-)", F);
    private static final Pattern STARTS = Pattern.compile("^\\s*task\\s?:-", F);
    private static final Pattern TITLE = Pattern.compile("task\\s?:-[ \\t]*(.*)", F);
    private static final Pattern IMP = Pattern.compile("importance\\s*:-\\s*\\[?\\s*(\\d+)", F);
    private static final Pattern URG = Pattern.compile("urgency\\s*:-\\s*\\[?\\s*(\\d+)", F);
    private static final Pattern E_DATE = Pattern.compile("expected completion date\\s*:-[ \\t]*(.*)", F);
    private static final Pattern E_TIME = Pattern.compile("expected completion time\\s*:-[ \\t]*(.*)", F);
    private static final Pattern REASON = Pattern.compile("reasoning\\s*:-[ \\t]*(.*)", F);
    private static final Pattern HM = Pattern.compile("^\\d{1,2}:\\d{2}$", F);
    private static final Pattern STAMP = Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2}) (\\d{1,2}):(\\d{1,2}):(\\d{1,2})$", F);

    private TaskParser() {
    }

    /** Strips whitespace and the [ ] / quotes a model sometimes echoes from the format template. */
    static String clean(String value) {
        String s = PyValue.strip(value);
        int a = 0;
        int b = s.length();
        while (a < b && "[]\"'".indexOf(s.charAt(a)) >= 0) {
            a++;
        }
        while (b > a && "[]\"'".indexOf(s.charAt(b - 1)) >= 0) {
            b--;
        }
        return PyValue.strip(s.substring(a, b));
    }

    /** {@code date time} as Python keeps it, or null when it is not a real date and time (accepts HH:MM, and 1-digit month, day, hour). */
    static String normalizeExpected(String dateStr, String timeStr) {
        String d = clean(dateStr);
        String t = clean(timeStr);
        if (HM.matcher(t).matches()) {
            t += ":00";
        }
        String candidate = d + " " + t;
        return toDateTime(candidate) == null ? null : candidate;
    }

    /** The real date and time in a {@code Y-M-D H:M:S} text (digits may be unpadded), or null. */
    public static LocalDateTime toDateTime(String text) {
        Matcher m = STAMP.matcher(text);
        if (!m.matches()) {
            return null;
        }
        try {
            return LocalDateTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                    Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)));
        } catch (DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    private static int clamp(String digits) {
        BigInteger v = new BigInteger(digits.replaceAll("\\D", "").isEmpty() ? digits : toAscii(digits));
        if (v.compareTo(BigInteger.valueOf(3)) > 0) {
            return 3;
        }
        return v.compareTo(BigInteger.ONE) < 0 ? 1 : v.intValue();
    }

    private static String toAscii(String digits) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            sb.append(Character.digit(digits.charAt(i), 10));
        }
        return sb.toString();
    }

    public static List<ParsedTask> parse(String structured) {
        List<ParsedTask> out = new ArrayList<>();
        String text = structured == null ? "" : structured;
        if (text.toLowerCase(java.util.Locale.ROOT).contains("duplicate_detected")) {
            return out;
        }
        for (String block : SPLIT.split(text)) {
            if (!STARTS.matcher(block).find()) {
                continue;
            }
            Matcher title = TITLE.matcher(block);
            Matcher imp = IMP.matcher(block);
            Matcher urg = URG.matcher(block);
            Matcher date = E_DATE.matcher(block);
            Matcher time = E_TIME.matcher(block);
            if (!(title.find() && imp.find() && urg.find() && date.find() && time.find())) {
                continue;
            }
            Matcher reason = REASON.matcher(block);
            String reasoning = reason.find() ? PyValue.strip(reason.group(1)) : "";
            String name = clean(title.group(1));
            String at = normalizeExpected(date.group(1), time.group(1));
            if (name.isEmpty() || at == null) {
                continue;
            }
            out.add(new ParsedTask(name, clamp(imp.group(1)), clamp(urg.group(1)), at, reasoning));
        }
        return out;
    }
}
