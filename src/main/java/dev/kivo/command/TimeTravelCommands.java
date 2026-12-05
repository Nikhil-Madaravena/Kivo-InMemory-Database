package dev.kivo.command;

import static dev.kivo.command.CommandRegistry.ADMIN;
import static dev.kivo.command.CommandRegistry.WRITE;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Diffs;
import dev.kivo.store.Entry;
import dev.kivo.store.EntryCodec;
import dev.kivo.store.Hamt;
import dev.kivo.store.History.Version;
import dev.kivo.store.KivoDb;
import dev.kivo.store.Keyspace;
import dev.kivo.store.Root;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * HISTORY, ROLLBACK, DIFF (AT lives in the RequestHandler because it wraps another command).
 *
 * <p>ROLLBACK depends on history, which a restarted server may not have in full, so it logs
 * its result as raw per-key effects ({@code KIVOAPPLY key [entry]}) rather than as itself.
 */
final class TimeTravelCommands {
    static final String APPLY = "kivoapply";

    private TimeTravelCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("history", -2, ADMIN, TimeTravelCommands::history);
        r.register("rollback", -2, WRITE | ADMIN, TimeTravelCommands::rollback);
        r.register("diff", 3, ADMIN, TimeTravelCommands::diff);
        r.register(APPLY, -2, WRITE | ADMIN, TimeTravelCommands::apply);
    }

    static KivoDb db(Keyspace ks) {
        if (ks instanceof KivoDb db) {
            return db;
        }
        throw new CommandError("ERR time travel is not available here");
    }

    /** HISTORY key [LIMIT n] -> [[lsn, timeMs, value-or-nil], ...], oldest first. */
    private static RespValue history(List<byte[]> args, Keyspace ks) {
        KivoDb db = db(ks);
        String key = Args.str(args.get(1));
        long limit = Long.MAX_VALUE;
        if (args.size() == 4 && Args.is(args.get(2), "limit")) {
            limit = Args.longArg(args.get(3));
            if (limit < 0) {
                return Errors.NOT_AN_INTEGER;
            }
        } else if (args.size() != 2) {
            return Errors.SYNTAX;
        }
        List<Long> lsns = db.changesOf(key);
        int start = (int) Math.max(0, lsns.size() - Math.min(limit, lsns.size()));
        List<RespValue> out = new ArrayList<>();
        for (long lsn : lsns.subList(start, lsns.size())) {
            Version v = db.history().byLsn(lsn);
            if (v == null) {
                continue;
            }
            Entry e = v.root().get(key);
            out.add(new RespArray(List.of(
                    new IntegerReply(v.lsn()),
                    new IntegerReply(v.timeMs()),
                    e == null || e.isExpired(v.timeMs()) ? RespValue.NULL_BULK : Types.render(e.value()))));
        }
        return new RespArray(out);
    }

    /** ROLLBACK <time>  |  ROLLBACK KEY <key> <time> */
    private static RespValue rollback(List<byte[]> args, Keyspace ks) {
        KivoDb db = db(ks);
        if (args.size() == 4 && Args.is(args.get(1), "key")) {
            String key = Args.str(args.get(2));
            TimeSpec t = TimeSpec.resolve(Args.str(args.get(3)), db);
            Entry past = t.version().root().get(key);
            if (past != null && past.isExpired(db.nowMs())) {
                past = null; // restoring an entry that would be expired right now = no key
            }
            db.applyRaw(key, past);
            db.logInstead(List.of(applyEffect(key, past)));
            return RespValue.OK;
        }
        if (args.size() != 2) {
            return Errors.SYNTAX;
        }
        TimeSpec t = TimeSpec.resolve(Args.str(args.get(1)), db);
        Root target = t.version().root();
        List<List<byte[]>> effects = new ArrayList<>();
        Hamt.diff(db.workingRoot().keys(), target.keys(), (k, before, after) -> effects.add(applyEffect(k, after)));
        db.replaceRoot(target);
        db.logInstead(effects);
        return RespValue.OK;
    }

    private static List<byte[]> applyEffect(String key, Entry e) {
        List<byte[]> cmd = new ArrayList<>(3);
        cmd.add(Args.bytes("KIVOAPPLY"));
        cmd.add(Args.bytes(key));
        if (e != null) {
            cmd.add(EntryCodec.encode(e));
        }
        return cmd;
    }

    /** Internal: KIVOAPPLY key [encoded-entry]; sets or removes a key exactly. Used by AOF replay. */
    private static RespValue apply(List<byte[]> args, Keyspace ks) {
        if (args.size() > 3) {
            return Errors.SYNTAX;
        }
        KivoDb db = db(ks);
        db.applyRaw(Args.str(args.get(1)), args.size() == 3 ? EntryCodec.decode(args.get(2)) : null);
        return RespValue.OK;
    }

    /** DIFF t1 t2 -> [[key, "added" | "removed" | "changed"], ...] */
    private static RespValue diff(List<byte[]> args, Keyspace ks) {
        KivoDb db = db(ks);
        TimeSpec a = TimeSpec.resolve(Args.str(args.get(1)), db);
        TimeSpec b = TimeSpec.resolve(Args.str(args.get(2)), db);
        Map<String, String> changes = Diffs.visible(a.version().root(), a.atMs(), b.version().root(), b.atMs());
        List<RespValue> out = new ArrayList<>();
        changes.forEach((k, kind) -> out.add(new RespArray(List.of(Types.bulk(k), Types.bulk(kind)))));
        return new RespArray(out);
    }
}
