package dev.kivo.command;

import dev.kivo.store.History.Version;
import dev.kivo.store.KivoDb;
import java.util.Locale;

/**
 * Parses a time argument and finds the version current at that time.
 * Accepts "-30s" / "-5m" / "-2h" / "-1d" / "-500ms" (relative to now), "now",
 * an absolute Unix time in ms, or "@lsn".
 */
record TimeSpec(Version version, long atMs) {

    static TimeSpec resolve(String arg, KivoDb db) {
        long now = db.nowMs();
        String s = arg.toLowerCase(Locale.ROOT);
        if (s.startsWith("@")) {
            long lsn = Args.longArg(Args.bytes(s.substring(1)));
            Version v = db.history().byLsn(lsn);
            if (v == null) {
                throw new CommandError("ERR version @" + lsn + " is not in history");
            }
            return new TimeSpec(v, v.timeMs());
        }
        long at;
        if (s.equals("now")) {
            at = now;
        } else if (s.startsWith("-")) {
            at = now - parseDuration(s.substring(1));
        } else {
            at = Args.longArg(Args.bytes(s));
        }
        if (at > now) {
            throw new CommandError("ERR time is in the future");
        }
        Version v = db.history().atTime(at);
        if (v == null) {
            throw new CommandError("ERR time is before the oldest kept version (history retention)");
        }
        return new TimeSpec(v, at);
    }

    static long parseDuration(String s) {
        int i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i))) {
            i++;
        }
        if (i == 0) {
            throw new CommandError("ERR invalid time '" + s + "'");
        }
        long n;
        try {
            n = Long.parseLong(s.substring(0, i));
        } catch (NumberFormatException e) {
            throw new CommandError("ERR invalid time '" + s + "'");
        }
        long unit = switch (s.substring(i)) {
            case "ms" -> 1;
            case "s", "" -> 1000;
            case "m" -> 60_000;
            case "h" -> 3_600_000;
            case "d" -> 86_400_000;
            default -> throw new CommandError("ERR invalid time unit in '" + s + "' (use ms, s, m, h or d)");
        };
        try {
            return Math.multiplyExact(n, unit);
        } catch (ArithmeticException e) {
            throw new CommandError("ERR invalid time '" + s + "'");
        }
    }
}
