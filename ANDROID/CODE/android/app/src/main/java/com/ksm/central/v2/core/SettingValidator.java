package com.ksm.central.v2.core;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks and tidies one raw value, with the same rules and the same messages as the desktop's
 * {@code validate_value} and {@code mask_secret}. Never throws. The unit test replays 1,679 answers
 * that the Python code gave.
 * <p>
 * Differences on purpose: (1) FIREBASE_AUTH_PASSWORD (phone only) needs 6 characters, may contain spaces and is not trimmed;
 * (2) numbers such as "nan", "inf", "1_000" are refused (Python accepts some of them).
 */
public final class SettingValidator {
    private static final Set<String> TRUE_WORDS = new HashSet<>(Arrays.asList("1", "true", "yes", "on"));
    private static final Set<String> FALSE_WORDS = new HashSet<>(Arrays.asList("0", "false", "no", "off", ""));
    private static final Set<String> NOT_EMPTY_KEYS = new HashSet<>(Arrays.asList(
            "ASSISTANT_NAME", "USER_NAME", "SCREEN_MODEL_ID", "GROQ_MODEL_ID", "GEMINI_MODEL_ID", "DATA_FILE_NAME"));
    private static final Pattern INT_RE = Pattern.compile("^[+-]?[0-9]+$");
    private static final Pattern FLOAT_RE = Pattern.compile("^[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?$");

    private SettingValidator() {
    }

    /** Safe-to-show version of a secret: first 4 and last 4 characters only for long keys. */
    public static String maskSecret(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (value.length() < 12) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < value.length(); i++) {
                sb.append('\u2022');
            }
            return sb.toString();
        }
        return value.substring(0, 4) + "\u2026" + value.substring(value.length() - 4);
    }

    public static Validation validate(SettingDef defn, String raw) {
        String kind = defn.kind;
        if (SettingDef.KIND_SECRET.equals(kind) && SettingDefs.FIREBASE_AUTH_PASSWORD.equals(defn.key)) {
            return validatePassword(raw);
        }
        String value = raw == null ? "" : pyStrip(raw);
        switch (kind) {
            case SettingDef.KIND_SECRET:
                return validateSecret(defn, value);
            case SettingDef.KIND_BOOL: {
                String low = value.toLowerCase(Locale.ROOT);
                if (TRUE_WORDS.contains(low)) {
                    return Validation.ok("true");
                }
                if (FALSE_WORDS.contains(low)) {
                    return Validation.ok("false");
                }
                return Validation.fail("Use true or false.");
            }
            case SettingDef.KIND_INT:
            case SettingDef.KIND_FLOAT:
                return validateNumber(defn, value);
            case SettingDef.KIND_CHOICE:
                for (String choice : defn.choices) {
                    if (choice.equalsIgnoreCase(value)) {
                        return Validation.ok(choice);
                    }
                }
                return Validation.fail("Pick one of: " + String.join(", ", defn.choices) + ".");
            case SettingDef.KIND_URL:
                return validateUrl(value);
            case SettingDef.KIND_PATH:
                return Validation.ok(value);
            default:
                return validateText(defn, value);
        }
    }

    private static Validation validatePassword(String raw) {
        String value = raw == null ? "" : raw;
        if (value.isEmpty()) {
            return Validation.fail("Type the password, or use Delete to remove the stored one.");
        }
        if (value.length() < 6) {
            return Validation.fail("Firebase passwords need at least 6 characters.");
        }
        return Validation.ok(value);
    }

    private static Validation validateSecret(SettingDef defn, String value) {
        if (value.isEmpty()) {
            return Validation.fail("Paste a key, or use Delete to remove the stored one.");
        }
        for (int i = 0; i < value.length(); i++) {
            if (isPythonSpace(value.charAt(i))) {
                return Validation.fail("A key cannot contain spaces or line breaks. Check the paste.");
            }
        }
        if (value.length() < 8) {
            return Validation.fail("That is too short to be an API key.");
        }
        String warning = "";
        if ("GROQ_API_KEY".equals(defn.key) && !value.startsWith("gsk_")) {
            warning = "Groq keys usually start with 'gsk_'. Saved anyway; use Test to check it.";
        }
        if ("GEMINI_API_KEY".equals(defn.key) && !value.startsWith("AIza")) {
            warning = "Gemini keys usually start with 'AIza'. Saved anyway; use Test to check it.";
        }
        return Validation.ok(value, warning);
    }

    private static Validation validateNumber(SettingDef defn, String value) {
        boolean isInt = SettingDef.KIND_INT.equals(defn.kind);
        double num;
        String shown;
        if (isInt) {
            if (!INT_RE.matcher(value).matches()) {
                return Validation.fail("Must be a number.");
            }
            long n;
            try {
                n = Long.parseLong(value.startsWith("+") ? value.substring(1) : value);
            } catch (NumberFormatException e) {
                return Validation.fail("Must be a number.");
            }
            num = (double) n;
            shown = Long.toString(n);
        } else {
            if (!FLOAT_RE.matcher(value).matches()) {
                return Validation.fail("Must be a number.");
            }
            try {
                num = Double.parseDouble(value);
            } catch (NumberFormatException e) {
                return Validation.fail("Must be a number.");
            }
            if (Double.isNaN(num) || Double.isInfinite(num)) {
                return Validation.fail("Must be a number.");
            }
            shown = Double.toString(num);
        }
        if (defn.minimum != null && num < defn.minimum) {
            return Validation.fail("Must be at least " + formatG(defn.minimum) + ".");
        }
        if (defn.maximum != null && num > defn.maximum) {
            return Validation.fail("Must be at most " + formatG(defn.maximum) + ".");
        }
        return Validation.ok(shown);
    }

    private static Validation validateUrl(String value) {
        if (value.isEmpty()) {
            return Validation.ok("");
        }
        String low = value.toLowerCase(Locale.ROOT);
        if (!(low.startsWith("https://") || low.startsWith("http://"))) {
            return Validation.fail("Must start with https://");
        }
        String warning = "";
        if (!value.contains("firebaseio.com") && !value.contains("firebasedatabase.app")) {
            warning = "This does not look like a Firebase Realtime Database URL.";
        }
        return Validation.ok(value, warning);
    }

    private static Validation validateText(SettingDef defn, String value) {
        if (NOT_EMPTY_KEYS.contains(defn.key) && value.isEmpty()) {
            return Validation.fail("This cannot be empty. Use Reset to go back to the default.");
        }
        if ("DATA_FILE_NAME".equals(defn.key) && (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0)) {
            return Validation.fail("Give a file name only, not a path.");
        }
        if (value.codePointCount(0, value.length()) > 300) {
            return Validation.fail("Too long (300 characters at most).");
        }
        return Validation.ok(value);
    }

    /** Python's str.strip(): String.strip() needs Android 13, so it is done by hand. */
    static String pyStrip(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && isPythonSpace(s.charAt(a))) {
            a++;
        }
        while (b > a && isPythonSpace(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }

    /** Python's str.strip() and str.isspace() treat these characters as white space. */
    private static boolean isPythonSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085' || (c >= '\u001c' && c <= '\u001f');
    }

    /** Python's {@code f"{x:g}"} for the limits we use (whole numbers, or short decimals). */
    static String formatG(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString((long) d);
        }
        return Double.toString(d);
    }
}
