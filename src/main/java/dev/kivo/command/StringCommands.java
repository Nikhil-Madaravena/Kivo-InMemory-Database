package dev.kivo.command;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.store.Keyspace;
import java.util.List;
import java.util.OptionalLong;

/** GET, SET, DEL, EXISTS, INCR. */
final class StringCommands {
    private StringCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("get", 2, StringCommands::get);
        r.register("set", -3, StringCommands::set);
        r.register("del", -2, StringCommands::del);
        r.register("exists", -2, StringCommands::exists);
        r.register("incr", 2, StringCommands::incr);
    }

    private static RespValue get(List<byte[]> args, Keyspace ks) {
        byte[] v = ks.get(Args.str(args.get(1)));
        return v == null ? RespValue.NULL_BULK : new BulkString(v);
    }

    /** SET key value. A plain SET also clears any old expiry. Options (EX, PX, NX) come in Task 5. */
    private static RespValue set(List<byte[]> args, Keyspace ks) {
        if (args.size() != 3) {
            // Better to refuse "SET k v EX 10" than to silently store it without the expiry.
            return Errors.SYNTAX;
        }
        ks.set(Args.str(args.get(1)), args.get(2), Keyspace.NO_EXPIRY);
        return RespValue.OK;
    }

    /** DEL k1 k2 ... -> how many existed. "DEL a a" counts a once: the second delete finds nothing. */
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

    /** INCR key: missing counts as 0; the value must be a strict integer; the TTL is kept. */
    private static RespValue incr(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        byte[] old = ks.get(key);
        long current = 0;
        if (old != null) {
            OptionalLong parsed = Args.parseLong(old);
            if (parsed.isEmpty()) {
                return Errors.NOT_AN_INTEGER;
            }
            current = parsed.getAsLong();
        }
        if (current == Long.MAX_VALUE) {
            return Errors.OVERFLOW;
        }
        long next = current + 1;
        // Redis INCR edits the value in place, so an existing expiry survives.
        // (expiresAt is MISSING for a new key; store that as NO_EXPIRY.)
        long expiry = ks.expiresAt(key);
        ks.set(key, Args.bytes(Long.toString(next)), expiry == Keyspace.MISSING ? Keyspace.NO_EXPIRY : expiry);
        return new IntegerReply(next);
    }
}
