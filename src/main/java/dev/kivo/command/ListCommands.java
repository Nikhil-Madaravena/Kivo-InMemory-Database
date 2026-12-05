package dev.kivo.command;

import static dev.kivo.command.CommandRegistry.WRITE;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.KivoObject.ListObj;
import dev.kivo.store.Keyspace;
import dev.kivo.store.PList;
import java.util.ArrayList;
import java.util.List;

/** Lists, stored as a persistent implicit treap (O(log n) push/pop/index at either end or the middle). */
final class ListCommands {
    private ListCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("lpush", -3, WRITE, (a, ks) -> push(a, ks, true));
        r.register("rpush", -3, WRITE, (a, ks) -> push(a, ks, false));
        r.register("lpop", -2, WRITE, (a, ks) -> pop(a, ks, true));
        r.register("rpop", -2, WRITE, (a, ks) -> pop(a, ks, false));
        r.register("llen", 2, (a, ks) -> new IntegerReply(items(ks, Args.str(a.get(1))).size()));
        r.register("lrange", 4, ListCommands::lrange);
        r.register("lindex", 3, ListCommands::lindex);
        r.register("lset", 4, WRITE, ListCommands::lset);
    }

    private static PList<byte[]> items(Keyspace ks, String key) {
        ListObj l = Types.list(ks, key);
        return l == null ? PList.empty() : l.items();
    }

    private static RespValue push(List<byte[]> args, Keyspace ks, boolean left) {
        String key = Args.str(args.get(1));
        PList<byte[]> l = items(ks, key);
        for (int i = 2; i < args.size(); i++) {
            l = left ? l.pushFront(args.get(i)) : l.pushBack(args.get(i));
        }
        Types.store(ks, key, new ListObj(l));
        return new IntegerReply(l.size());
    }

    /** LPOP/RPOP key [count]: without count a bulk (or nil); with count an array (or null array). */
    private static RespValue pop(List<byte[]> args, Keyspace ks, boolean left) {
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
        PList<byte[]> l = items(ks, key);
        if (l.isEmpty()) {
            return withCount ? RespValue.NULL_ARRAY : RespValue.NULL_BULK;
        }
        List<RespValue> out = new ArrayList<>();
        while (out.size() < count && !l.isEmpty()) {
            int idx = left ? 0 : l.size() - 1;
            out.add(new BulkString(l.get(idx)));
            l = l.removeAt(idx);
        }
        if (!out.isEmpty()) {
            Types.store(ks, key, new ListObj(l));
        }
        return withCount ? new RespArray(out) : out.get(0);
    }

    /** Negative indexes count from the end: -1 is the last element. */
    private static int normalize(int idx, int size) {
        return idx < 0 ? size + idx : idx;
    }

    private static RespValue lrange(List<byte[]> args, Keyspace ks) {
        PList<byte[]> l = items(ks, Args.str(args.get(1)));
        int n = l.size();
        int from = Math.max(0, normalize(Args.indexArg(args.get(2)), n));
        int to = Math.min(n - 1, normalize(Args.indexArg(args.get(3)), n));
        List<RespValue> out = new ArrayList<>();
        if (from <= to) {
            for (byte[] b : l.range(from, to)) {
                out.add(new BulkString(b));
            }
        }
        return new RespArray(out);
    }

    private static RespValue lindex(List<byte[]> args, Keyspace ks) {
        PList<byte[]> l = items(ks, Args.str(args.get(1)));
        int i = normalize(Args.indexArg(args.get(2)), l.size());
        return i < 0 || i >= l.size() ? RespValue.NULL_BULK : new BulkString(l.get(i));
    }

    private static RespValue lset(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        ListObj obj = Types.list(ks, key);
        if (obj == null) {
            return Errors.NO_SUCH_KEY;
        }
        int i = normalize(Args.indexArg(args.get(2)), obj.items().size());
        if (i < 0 || i >= obj.items().size()) {
            return Errors.INDEX_OUT_OF_RANGE;
        }
        Types.store(ks, key, new ListObj(obj.items().set(i, args.get(3))));
        return RespValue.OK;
    }
}
