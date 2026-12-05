package dev.kivo.command;

import static dev.kivo.command.CommandRegistry.WRITE;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Entry;
import dev.kivo.store.KivoObject.Str;
import dev.kivo.store.Keyspace;
import dev.kivo.store.WrongTypeException;
import java.util.ArrayList;
import java.util.List;

/** GET, SET, GETDEL, MGET, MSET, INCR, DECR, INCRBY, DECRBY, APPEND, STRLEN. */
final class StringCommands {
    private StringCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("get", 2, StringCommands::get);
        r.register("set", -3, WRITE, StringCommands::set);
        r.register("getdel", 2, WRITE, StringCommands::getdel);
        r.register("mget", -2, StringCommands::mget);
        r.register("mset", -3, WRITE, StringCommands::mset);
        r.register("incr", 2, WRITE, (a, ks) -> incrBy(ks, Args.str(a.get(1)), 1));
        r.register("decr", 2, WRITE, (a, ks) -> incrBy(ks, Args.str(a.get(1)), -1));
        r.register("incrby", 3, WRITE, (a, ks) -> incrBy(ks, Args.str(a.get(1)), Args.longArg(a.get(2))));
        r.register("decrby", 3, WRITE, StringCommands::decrby);
        r.register("append", 3, WRITE, StringCommands::append);
        r.register("strlen", 2, (a, ks) -> {
            byte[] v = ks.get(Args.str(a.get(1)));
            return new IntegerReply(v == null ? 0 : v.length);
        });
    }

    private static RespValue get(List<byte[]> args, Keyspace ks) {
        byte[] v = ks.get(Args.str(args.get(1)));
        return v == null ? RespValue.NULL_BULK : new BulkString(v);
    }

    /**
     * SET key value [NX | XX] [GET] [EX s | PX ms | EXAT unix-s | PXAT unix-ms | KEEPTTL].
     * Options are all parsed and validated before anything is written, so a bad option
     * leaves the key unchanged.
     */
    private static RespValue set(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        boolean nx = false;
        boolean xx = false;
        boolean get = false;
        boolean keepTtl = false;
        String expiryKind = null;
        long expiresAt = Keyspace.NO_EXPIRY;
        long now = ks.nowMs();

        for (int i = 3; i < args.size(); i++) {
            String opt = Args.lower(args.get(i));
            switch (opt) {
                case "nx" -> nx = true;
                case "xx" -> xx = true;
                case "get" -> get = true;
                case "keepttl" -> keepTtl = true;
                case "ex", "px", "exat", "pxat" -> {
                    if (expiryKind != null || i + 1 >= args.size()) {
                        return Errors.SYNTAX;
                    }
                    expiryKind = opt;
                    long n = Args.longArg(args.get(++i));
                    if (n <= 0) {
                        return Errors.invalidExpire("set");
                    }
                    boolean seconds = opt.equals("ex") || opt.equals("exat");
                    if (seconds && n > Long.MAX_VALUE / 1000) {
                        return Errors.invalidExpire("set");
                    }
                    long ms = seconds ? n * 1000 : n;
                    boolean relative = opt.equals("ex") || opt.equals("px");
                    if (relative && ms > Long.MAX_VALUE - now) {
                        return Errors.invalidExpire("set");
                    }
                    expiresAt = relative ? now + ms : ms;
                }
                default -> {
                    return Errors.SYNTAX;
                }
            }
        }
        if ((nx && xx) || (keepTtl && expiryKind != null)) {
            return Errors.SYNTAX;
        }

        Entry old = ks.entry(key);
        RespValue oldReply = RespValue.NULL_BULK;
        if (get && old != null) {
            if (!(old.value() instanceof Str s)) {
                throw new WrongTypeException();
            }
            oldReply = new BulkString(s.value());
        }
        if ((nx && old != null) || (xx && old == null)) {
            return get ? oldReply : RespValue.NULL_BULK;
        }
        if (keepTtl && old != null) {
            expiresAt = old.expiresAtMs();
        }
        ks.set(key, args.get(2), expiresAt);
        return get ? oldReply : RespValue.OK;
    }

    private static RespValue getdel(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        byte[] v = ks.get(key);
        if (v == null) {
            return RespValue.NULL_BULK;
        }
        ks.delete(key);
        return new BulkString(v);
    }

    /** MGET: missing keys and keys of another type both read as nil (no WRONGTYPE). */
    private static RespValue mget(List<byte[]> args, Keyspace ks) {
        List<RespValue> out = new ArrayList<>(args.size() - 1);
        for (int i = 1; i < args.size(); i++) {
            Entry e = ks.entry(Args.str(args.get(i)));
            out.add(e != null && e.value() instanceof Str s ? new BulkString(s.value()) : RespValue.NULL_BULK);
        }
        return new RespArray(out);
    }

    private static RespValue mset(List<byte[]> args, Keyspace ks) {
        if (args.size() % 2 != 1) {
            return Errors.wrongArity("mset");
        }
        for (int i = 1; i < args.size(); i += 2) {
            ks.set(Args.str(args.get(i)), args.get(i + 1), Keyspace.NO_EXPIRY);
        }
        return RespValue.OK;
    }

    private static RespValue decrby(List<byte[]> args, Keyspace ks) {
        long by = Args.longArg(args.get(2));
        if (by == Long.MIN_VALUE) {
            return new RespValue.ErrorReply("ERR decrement would overflow");
        }
        return incrBy(ks, Args.str(args.get(1)), -by);
    }

    /** Shared by INCR/DECR/INCRBY/DECRBY. Missing = 0; value must be a strict integer; TTL kept. */
    static RespValue incrBy(Keyspace ks, String key, long by) {
        Entry e = ks.entry(key);
        long current = 0;
        if (e != null) {
            if (!(e.value() instanceof Str s)) {
                throw new WrongTypeException();
            }
            current = Args.parseLong(s.value()).orElseThrow(() -> new CommandError(Errors.NOT_AN_INTEGER));
        }
        long next;
        try {
            next = Math.addExact(current, by);
        } catch (ArithmeticException overflow) {
            return Errors.OVERFLOW;
        }
        // Redis INCR edits in place, so an existing expiry survives.
        ks.set(key, Args.bytes(Long.toString(next)), e == null ? Keyspace.NO_EXPIRY : e.expiresAtMs());
        return new IntegerReply(next);
    }

    private static RespValue append(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        Entry e = ks.entry(key);
        byte[] old = new byte[0];
        if (e != null) {
            if (!(e.value() instanceof Str s)) {
                throw new WrongTypeException();
            }
            old = s.value();
        }
        byte[] add = args.get(2);
        byte[] joined = new byte[old.length + add.length];
        System.arraycopy(old, 0, joined, 0, old.length);
        System.arraycopy(add, 0, joined, old.length, add.length);
        ks.set(key, joined, e == null ? Keyspace.NO_EXPIRY : e.expiresAtMs());
        return new IntegerReply(joined.length);
    }
}
