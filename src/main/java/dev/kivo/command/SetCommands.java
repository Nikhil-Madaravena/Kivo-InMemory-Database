package dev.kivo.command;

import static dev.kivo.command.CommandRegistry.WRITE;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Hamt;
import dev.kivo.store.KivoObject.SetObj;
import dev.kivo.store.KivoDb;
import dev.kivo.store.Keyspace;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** Sets, stored as a persistent HAMT of member -> TRUE. */
final class SetCommands {
    private SetCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("sadd", -3, WRITE, SetCommands::sadd);
        r.register("srem", -3, WRITE, SetCommands::srem);
        r.register("smembers", 2, (a, ks) -> {
            List<RespValue> out = new ArrayList<>();
            members(ks, Args.str(a.get(1))).forEach((m, t) -> out.add(Types.bulk(m)));
            return new RespArray(out);
        });
        r.register("sismember", 3, (a, ks) ->
                new IntegerReply(members(ks, Args.str(a.get(1))).containsKey(Args.str(a.get(2))) ? 1 : 0));
        r.register("scard", 2, (a, ks) -> new IntegerReply(members(ks, Args.str(a.get(1))).size()));
        r.register("spop", -2, WRITE, SetCommands::spop);
    }

    private static Hamt<String, Boolean> members(Keyspace ks, String key) {
        SetObj s = Types.set(ks, key);
        return s == null ? Hamt.empty() : s.members();
    }

    private static RespValue sadd(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        Hamt<String, Boolean> m = members(ks, key);
        long added = 0;
        for (int i = 2; i < args.size(); i++) {
            Hamt<String, Boolean> next = m.put(Args.str(args.get(i)), Boolean.TRUE);
            if (next.size() != m.size()) {
                added++;
            }
            m = next;
        }
        if (added > 0) {
            Types.store(ks, key, new SetObj(m));
        }
        return new IntegerReply(added);
    }

    private static RespValue srem(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        Hamt<String, Boolean> m = members(ks, key);
        long removed = 0;
        for (int i = 2; i < args.size(); i++) {
            Hamt<String, Boolean> next = m.remove(Args.str(args.get(i)));
            if (next != m) {
                removed++;
                m = next;
            }
        }
        if (removed > 0) {
            Types.store(ks, key, new SetObj(m));
        }
        return new IntegerReply(removed);
    }

    /**
     * SPOP key [count]. Random, so replaying the command would pick different members:
     * it logs "SREM key <the members it picked>" instead.
     */
    private static RespValue spop(List<byte[]> args, Keyspace ks) {
        if (args.size() > 3) {
            return Errors.SYNTAX;
        }
        String key = Args.str(args.get(1));
        boolean withCount = args.size() == 3;
        long count = 1;
        if (withCount) {
            count = Args.longArg(args.get(2));
            if (count < 0) {
                return new RespValue.ErrorReply("ERR value is out of range, must be positive");
            }
        }
        Hamt<String, Boolean> m = members(ks, key);
        List<String> picked = new ArrayList<>();
        while (picked.size() < count && !m.isEmpty()) {
            String p = m.randomKey(ThreadLocalRandom.current());
            picked.add(p);
            m = m.remove(p);
        }
        if (!picked.isEmpty()) {
            Types.store(ks, key, new SetObj(m));
            if (ks instanceof KivoDb db) {
                List<byte[]> srem = new ArrayList<>();
                srem.add(Args.bytes("SREM"));
                srem.add(args.get(1));
                picked.forEach(p -> srem.add(Args.bytes(p)));
                db.logInstead(List.of(srem));
            }
        }
        if (!withCount) {
            return picked.isEmpty() ? RespValue.NULL_BULK : Types.bulk(picked.get(0));
        }
        List<RespValue> out = new ArrayList<>();
        picked.forEach(p -> out.add(Types.bulk(p)));
        return new RespArray(out);
    }
}
