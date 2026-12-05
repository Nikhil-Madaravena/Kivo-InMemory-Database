package dev.kivo.command;

import java.nio.charset.StandardCharsets;
import java.util.OptionalLong;

/** Small helpers for turning raw argument bytes into keys and numbers. */
final class Args {
    private Args() {}

    /** Bytes to key. ISO-8859-1 maps each byte to one char, so any binary key round-trips. */
    static String str(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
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
            return OptionalLong.empty(); // empty, "-", "+5", " 5", "007", "-0"
        }
        for (int j = i + 1; j < s.length(); j++) {
            if (s.charAt(j) < '0' || s.charAt(j) > '9') {
                return OptionalLong.empty();
            }
        }
        try {
            return OptionalLong.of(Long.parseLong(s)); // only fails now on overflow
        } catch (NumberFormatException tooBig) {
            return OptionalLong.empty();
        }
    }
}
