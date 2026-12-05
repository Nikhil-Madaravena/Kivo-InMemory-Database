package dev.kivo.command;

import static dev.kivo.command.CommandRegistry.WRITE;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import dev.kivo.store.Entry;
import dev.kivo.store.Keyspace;
import java.util.ArrayList;
import java.util.List;

/** Commands that work on any key: DEL EXISTS TYPE KEYS DBSIZE FLUSHALL and the expiry family. */
final class KeyCommands {
    private KeyCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("del", -2, WRITE, KeyCommands::del);
        r.register("unlink", -2, WRITE, KeyCommands::del);
        r.register("exists", -2, KeyCommands::exists);
        r.register("type", 2, KeyCommands::type);
        r.register("keys", 2, KeyCommands::keys);
        r.register("dbsize", 1, (a, ks) -> new IntegerReply(ks.size()));
        r.register("flushall", -1, WRITE, KeyCommands::flush);
        r.register("flushdb", -1, WRITE, KeyCommands::flush);
        r.register("expire", -3, WRITE, (a, ks) -> expire(a, ks, 1000, false));
        r.register("pexpire", -3, WRITE, (a, ks) -> expire(a, ks, 1, false));
        r.register("expireat", -3, WRITE, (a, ks) -> expire(a, ks, 1000, true));
        r.register("pexpireat", -3, WRITE, (a, ks) -> expire(a, ks, 1, true));
        r.register("ttl", 2, (a, ks) -> ttl(a, ks, false));
        r.register("pttl", 2, (a, ks) -> ttl(a, ks, true));
        r.register("persist", 2, WRITE, KeyCommands::persist);
    }

    /** DEL k1 k2 ... -> how many existed. "DEL a a" counts a once. */
    private static RespValue del(List<byte[]> args, Keyspace ks) {
        long removed = 0;
        for (int i = 1; i < args.size(); i++) {
            if (ks.delete(Args.str(args.get(i)))) {
                removed++;
            }
        }
        return new IntegerReply(removed);
    }

    /** EXISTS k1 k2 ... -> how many exist. "EXISTS a a" counts a twice, same as Redis. */
    private static RespValue exists(List<byte[]> args, Keyspace ks) {
        long found = 0;
        for (int i = 1; i < args.size(); i++) {
            if (ks.exists(Args.str(args.get(i)))) {
                found++;
            }
        }
        return new IntegerReply(found);
    }

    private static RespValue type(List<byte[]> args, Keyspace ks) {
        Entry e = ks.entry(Args.str(args.get(1)));
        return new SimpleString(e == null ? "none" : e.value().typeName());
    }

    private static RespValue keys(List<byte[]> args, Keyspace ks) {
        String pattern = Args.str(args.get(1));
        List<RespValue> out = new ArrayList<>();
        ks.forEachLive((k, e) -> {
            if (Glob.matches(pattern, k)) {
                out.add(Types.bulk(k));
            }
        });
        return new RespArray(out);
    }

    private static RespValue flush(List<byte[]> args, Keyspace ks) {
        if (args.size() > 2 || (args.size() == 2 && !Args.is(args.get(1), "sync") && !Args.is(args.get(1), "async"))) {
            return Errors.SYNTAX;
        }
        ks.clear();
        return RespValue.OK;
    }

    /**
     * EXPIRE/PEXPIRE/EXPIREAT/PEXPIREAT key time [NX | XX | GT | LT].
     * A time that is already in the past deletes the key (and still replies 1), like Redis.
     */
    private static RespValue expire(List<byte[]> args, Keyspace ks, long unitMs, boolean absolute) {
        String name = Args.lower(args.get(0));
        String key = Args.str(args.get(1));
        long n = Args.longArg(args.get(2));
        boolean nx = false, xx = false, gt = false, lt = false;
        for (int i = 3; i < args.size(); i++) {
            switch (Args.lower(args.get(i))) {
                case "nx" -> nx = true;
                case "xx" -> xx = true;
                case "gt" -> gt = true;
                case "lt" -> lt = true;
                default -> {
                    return new RespValue.ErrorReply("ERR Unsupported option " + Args.str(args.get(i)));
                }
            }
        }
        if ((nx && (xx || gt || lt)) || (gt && lt)) {
            return new RespValue.ErrorReply("ERR NX and XX, GT or LT options at the same time are not compatible");
        }
        long now = ks.nowMs();
        long at;
        try {
            long ms = Math.multiplyExact(n, unitMs);
            at = absolute ? ms : Math.addExact(now, ms);
        } catch (ArithmeticException overflow) {
            return Errors.invalidExpire(name);
        }
        Entry e = ks.entry(key);
        if (e == null) {
            return new IntegerReply(0);
        }
        long cur = e.expiresAtMs();
        boolean hasTtl = cur != Keyspace.NO_EXPIRY;
        // For GT/LT, "no expiry" counts as an infinite TTL.
        if ((nx && hasTtl) || (xx && !hasTtl) || (gt && (!hasTtl || at <= cur)) || (lt && hasTtl && at >= cur)) {
            return new IntegerReply(0);
        }
        if (at <= now) {
            ks.delete(key);
        } else {
            ks.setExpiresAt(key, at);
        }
        return new IntegerReply(1);
    }

    /** -2 missing, -1 no expiry, else remaining time (TTL rounds to the nearest second, like Redis). */
    private static RespValue ttl(List<byte[]> args, Keyspace ks, boolean millis) {
        long at = ks.expiresAt(Args.str(args.get(1)));
        if (at < 0) {
            return new IntegerReply(at);
        }
        long left = Math.max(0, at - ks.nowMs());
        return new IntegerReply(millis ? left : (left + 500) / 1000);
    }

    private static RespValue persist(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        if (ks.expiresAt(key) < 0) {
            return new IntegerReply(0);
        }
        ks.setExpiresAt(key, Keyspace.NO_EXPIRY);
        return new IntegerReply(1);
    }
}
