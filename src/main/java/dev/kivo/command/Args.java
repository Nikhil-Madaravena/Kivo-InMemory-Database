package dev.kivo.command;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Pattern;

/** Helpers for turning raw argument bytes into keys and numbers. */
final class Args {
    private static final Pattern FLOAT = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

    private Args() {}

    /** Bytes to key. ISO-8859-1 maps each byte to one char, so any binary key round-trips. */
    static String str(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    static String lower(byte[] b) {
        return str(b).toLowerCase(Locale.ROOT);
    }

    /**
     * Parses a 64-bit integer the strict way Redis does: optional '-', then digits,
     * no '+', no spaces, no leading zeros ("007"), no "-0". Empty if invalid or out of range.
     */
    static OptionalLong parseLong(byte[] b) {
        String s = str(b);
        if (s.equals("0")) {
            return OptionalLong.of(0);
        }
        int i = s.startsWith("-") ? 1 : 0;
        if (i >= s.length() || s.charAt(i) < '1' || s.charAt(i) > '9') {
            return OptionalLong.empty();
        }
        for (int j = i + 1; j < s.length(); j++) {
            if (s.charAt(j) < '0' || s.charAt(j) > '9') {
                return OptionalLong.empty();
            }
        }
        try {
            return OptionalLong.of(Long.parseLong(s));
        } catch (NumberFormatException tooBig) {
            return OptionalLong.empty();
        }
    }

    /** Like {@link #parseLong} but replies "value is not an integer or out of range" on failure. */
    static long longArg(byte[] b) {
        OptionalLong v = parseLong(b);
        if (v.isEmpty()) {
            throw new CommandError(Errors.NOT_AN_INTEGER);
        }
        return v.getAsLong();
    }

    /** Index arguments (LRANGE etc.) must fit an int in practice; clamp huge values. */
    static int indexArg(byte[] b) {
        long v = longArg(b);
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, v));
    }

    /** Redis float syntax: decimal or exponent, plus inf/+inf/-inf. NaN is rejected. */
    static double doubleArg(byte[] b) {
        String s = str(b).toLowerCase(Locale.ROOT);
        switch (s) {
            case "inf", "+inf", "infinity", "+infinity":
                return Double.POSITIVE_INFINITY;
            case "-inf", "-infinity":
                return Double.NEGATIVE_INFINITY;
            default:
                if (!FLOAT.matcher(s).matches()) {
                    throw new CommandError(Errors.NOT_A_FLOAT);
                }
                return Double.parseDouble(s);
        }
    }

    /** Score formatting close to Redis: "1" not "1.0", "inf", "1.5", "1e+20". */
    static String formatDouble(double d) {
        if (Double.isInfinite(d)) {
            return d > 0 ? "inf" : "-inf";
        }
        if (d == Math.rint(d) && Math.abs(d) < 1e17) {
            return Long.toString((long) d);
        }
        String s = Double.toString(d);
        int e = s.indexOf('E');
        if (e < 0) {
            return s;
        }
        String mant = s.substring(0, e);
        if (mant.endsWith(".0")) {
            mant = mant.substring(0, mant.length() - 2);
        }
        String exp = s.substring(e + 1);
        return mant + "e" + (exp.startsWith("-") ? exp : "+" + exp);
    }

    static boolean is(byte[] arg, String word) {
        return str(arg).equalsIgnoreCase(word);
    }
}
