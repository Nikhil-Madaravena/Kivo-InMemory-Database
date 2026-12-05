package dev.kivo.admin;

import java.nio.charset.StandardCharsets;

/** Just enough JSON writing for the admin API (zero dependencies). */
final class Json {
    private Json() {}

    static String str(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    /** Kivo keys/values are raw bytes held as ISO-8859-1 strings; show them as UTF-8 text. */
    static String text(byte[] raw) {
        return str(new String(raw, StandardCharsets.UTF_8));
    }

    static String key(String isoKey) {
        return text(isoKey.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** Inverse of {@link #key}: text typed in the GUI -> internal key string. */
    static String fromText(String utf8) {
        return new String(utf8.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    static String num(double d) {
        if (Double.isInfinite(d)) {
            return d > 0 ? "\"inf\"" : "\"-inf\"";
        }
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d);
    }
}
