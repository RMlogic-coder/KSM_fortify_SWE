package com.ksm.central.v2.core;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Time rules of the data layout (guide section 3, item 2), the Java twin of {@code utc_text} in {@code cloud_tasks.py}
 * and the time helpers of {@code cloud_sync.py} / {@code data_store.py}.
 * <ul>
 * <li>Every stored time is UTC text {@code YYYY-MM-DDTHH:MM:SSZ}.</li>
 * <li>Old text without a zone is read as India time (UTC+05:30).</li>
 * <li>Local time is only for display.</li>
 * </ul>
 * Java 8 APIs only.
 */
public final class TimeUtil {
    /** The owner's zone: old stored times without "Z" are read as this. */
    public static final ZoneOffset IST = ZoneOffset.ofHoursMinutes(5, 30);

    private static final DateTimeFormatter UTC_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter LOCAL_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern UTC_TEXT = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$");
    // Python's strptime("%Y-%m-%d %H:%M:%S") accepts one or two digits for month, day, hour, minute and second.
    private static final Pattern OLD_TEXT = Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2})\\s+(\\d{1,2}):(\\d{1,2}):(\\d{1,2})$");

    private TimeUtil() {
    }

    /**
     * Any time value as UTC text, or null when it cannot be read.
     * <ul>
     * <li>{@link Instant}, {@link ZonedDateTime}, {@link OffsetDateTime}: converted to UTC;</li>
     * <li>{@link LocalDateTime} (no zone): read in {@code localZone} (the phone's zone), then converted to UTC;</li>
     * <li>text ending in "Z": kept after a calendar check; other text (date and time, with "T" or a space): the old format,
     * read as India time. Only the first 19 characters count (a fraction or an offset after them is ignored, as in Python).</li>
     * </ul>
     */
    public static String utcText(Object value, ZoneId localZone) {
        try {
            if (value instanceof Instant) {
                return format((Instant) value);
            }
            if (value instanceof ZonedDateTime) {
                return format(((ZonedDateTime) value).toInstant());
            }
            if (value instanceof OffsetDateTime) {
                return format(((OffsetDateTime) value).toInstant());
            }
            if (value instanceof LocalDateTime) {
                return format(((LocalDateTime) value).atZone(localZone == null ? ZoneId.systemDefault() : localZone).toInstant());
            }
            String text = PyValue.strip(String.valueOf(value));
            if (UTC_TEXT.matcher(text).matches()) {
                LocalDateTime.parse(text, UTC_FORMAT);       // rejects 2026-13-45T...
                return text;
            }
            String cut = text.replace('T', ' ');
            if (cut.length() > 19) {
                cut = cut.substring(0, 19);
            }
            Matcher m = OLD_TEXT.matcher(cut);
            if (!m.matches()) {
                return null;
            }
            int year = Integer.parseInt(m.group(1));
            if (year < 1) {
                return null;                              // Python's datetime has no year 0
            }
            LocalDateTime ldt = LocalDateTime.of(year, Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)),
                    Integer.parseInt(m.group(6)));
            Instant at = ldt.toInstant(IST);
            return at.atOffset(ZoneOffset.UTC).getYear() < 1 ? null : format(at);
        } catch (java.time.DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    public static String utcText(Object value) {
        return utcText(value, ZoneId.systemDefault());
    }

    /** {@code 2026-11-03T18:29:59Z} for an instant (fractions are cut). */
    public static String format(Instant when) {
        return UTC_FORMAT.format(when.atOffset(ZoneOffset.UTC));
    }

    /** UTC text for a time in milliseconds since 1970. */
    public static String formatMs(long ms) {
        return format(Instant.ofEpochSecond(Math.floorDiv(ms, 1000L)));
    }

    /** Reads strict UTC text ({@code ...Z}) into an instant, or null (no old-format fallback: this is for stored values). */
    public static Instant parseUtc(Object value) {
        if (!(value instanceof String)) {
            return null;
        }
        String text = (String) value;
        if (!UTC_TEXT.matcher(text).matches()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text, UTC_FORMAT).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Stored UTC text as {@code YYYY-MM-DD HH:MM:SS} in {@code zone}; "" when it cannot be read (display only). */
    public static String localText(Object utc, ZoneId zone) {
        Instant at = parseUtc(utc);
        return at == null ? "" : LOCAL_FORMAT.format(at.atZone(zone));
    }

    /** A millisecond time as {@code YYYY-MM-DD HH:MM:SS} in {@code zone}; "" when it cannot be read. */
    public static String localTextFromMs(Object ms, ZoneId zone) {
        Long n = PyValue.toInt(ms);
        if (n == null) {
            return "";
        }
        try {
            return LOCAL_FORMAT.format(Instant.ofEpochMilli(n).atZone(zone));
        } catch (java.time.DateTimeException e) {
            return "";
        }
    }
}
