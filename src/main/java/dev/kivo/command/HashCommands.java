package dev.kivo.command;

import static dev.kivo.command.CommandRegistry.WRITE;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Hamt;
import dev.kivo.store.KivoObject.HashObj;
import dev.kivo.store.Keyspace;
import java.util.ArrayList;
import java.util.List;

/** Hashes, stored as a persistent HAMT of field -> value inside the key's entry. */
final class HashCommands {
    private HashCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("hset", -4, WRITE, HashCommands::hset);
        r.register("hmset", -4, WRITE, (a, ks) -> {
            RespValue res = hset(a, ks);
            return res instanceof ErrorReply ? res : RespValue.OK;
        });
        r.register("hsetnx", 4, WRITE, HashCommands::hsetnx);
        r.register("hget", 3, HashCommands::hget);
        r.register("hmget", -3, HashCommands::hmget);
        r.register("hdel", -3, WRITE, HashCommands::hdel);
        r.register("hgetall", 2, HashCommands::hgetall);
        r.register("hexists", 3, (a, ks) -> {
            HashObj h = Types.hash(ks, Args.str(a.get(1)));
            return new IntegerReply(h != null && h.fields().containsKey(Args.str(a.get(2))) ? 1 : 0);
        });
        r.register("hlen", 2, (a, ks) -> {
            HashObj h = Types.hash(ks, Args.str(a.get(1)));
            return new IntegerReply(h == null ? 0 : h.fields().size());
        });
        r.register("hkeys", 2, (a, ks) -> collect(ks, Args.str(a.get(1)), true, false));
        r.register("hvals", 2, (a, ks) -> collect(ks, Args.str(a.get(1)), false, true));
        r.register("hincrby", 4, WRITE, HashCommands::hincrby);
    }

    private static Hamt<String, byte[]> fields(Keyspace ks, String key) {
        HashObj h = Types.hash(ks, key);
        return h == null ? Hamt.empty() : h.fields();
    }

    private static RespValue hset(List<byte[]> args, Keyspace ks) {
        if (args.size() % 2 != 0) {
            return Errors.wrongArity(Args.lower(args.get(0)));
        }
        String key = Args.str(args.get(1));
        Hamt<String, byte[]> f = fields(ks, key);
        long added = 0;
        for (int i = 2; i < args.size(); i += 2) {
            String field = Args.str(args.get(i));
            if (!f.containsKey(field)) {
                added++;
            }
            f = f.put(field, args.get(i + 1));
        }
        Types.store(ks, key, new HashObj(f));
        return new IntegerReply(added);
    }

    private static RespValue hsetnx(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        Hamt<String, byte[]> f = fields(ks, key);
        String field = Args.str(args.get(2));
        if (f.containsKey(field)) {
            return new IntegerReply(0);
        }
        Types.store(ks, key, new HashObj(f.put(field, args.get(3))));
        return new IntegerReply(1);
    }

    private static RespValue hget(List<byte[]> args, Keyspace ks) {
        byte[] v = fields(ks, Args.str(args.get(1))).get(Args.str(args.get(2)));
        return v == null ? RespValue.NULL_BULK : new BulkString(v);
    }

    private static RespValue hmget(List<byte[]> args, Keyspace ks) {
        Hamt<String, byte[]> f = fields(ks, Args.str(args.get(1)));
        List<RespValue> out = new ArrayList<>();
        for (int i = 2; i < args.size(); i++) {
            byte[] v = f.get(Args.str(args.get(i)));
            out.add(v == null ? RespValue.NULL_BULK : new BulkString(v));
        }
        return new RespArray(out);
    }

    private static RespValue hdel(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        HashObj h = Types.hash(ks, key);
        if (h == null) {
            return new IntegerReply(0);
        }
        Hamt<String, byte[]> f = h.fields();
        long removed = 0;
        for (int i = 2; i < args.size(); i++) {
            Hamt<String, byte[]> next = f.remove(Args.str(args.get(i)));
            if (next != f) {
                removed++;
                f = next;
            }
        }
        if (removed > 0) {
            Types.store(ks, key, new HashObj(f));
        }
        return new IntegerReply(removed);
    }

    private static RespValue hgetall(List<byte[]> args, Keyspace ks) {
        return collect(ks, Args.str(args.get(1)), true, true);
    }

    private static RespValue collect(Keyspace ks, String key, boolean withFields, boolean withValues) {
        List<RespValue> out = new ArrayList<>();
        fields(ks, key).forEach((f, v) -> {
            if (withFields) {
                out.add(Types.bulk(f));
            }
            if (withValues) {
                out.add(new BulkString(v));
            }
        });
        return new RespArray(out);
    }

    private static RespValue hincrby(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        String field = Args.str(args.get(2));
        long by = Args.longArg(args.get(3));
        Hamt<String, byte[]> f = fields(ks, key);
        long cur = 0;
        byte[] old = f.get(field);
        if (old != null) {
            var parsed = Args.parseLong(old);
            if (parsed.isEmpty()) {
                return new ErrorReply("ERR hash value is not an integer");
            }
            cur = parsed.getAsLong();
        }
        long next;
        try {
            next = Math.addExact(cur, by);
        } catch (ArithmeticException e) {
            return Errors.OVERFLOW;
        }
        Types.store(ks, key, new HashObj(f.put(field, Args.bytes(Long.toString(next)))));
        return new IntegerReply(next);
    }
}
