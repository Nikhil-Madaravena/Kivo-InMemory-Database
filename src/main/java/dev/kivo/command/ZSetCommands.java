package dev.kivo.command;

import static dev.kivo.command.CommandRegistry.WRITE;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.KivoObject.ZEntry;
import dev.kivo.store.KivoObject.ZSetObj;
import dev.kivo.store.Keyspace;
import java.util.ArrayList;
import java.util.List;

/**
 * Sorted sets: a HAMT member -> score for O(1)-ish lookups plus a persistent treap ordered by
 * (score, member) for ranks and ranges.
 */
final class ZSetCommands {
    private ZSetCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("zadd", -4, WRITE, ZSetCommands::zadd);
        r.register("zrem", -3, WRITE, ZSetCommands::zrem);
        r.register("zscore", 3, (a, ks) -> {
            Double s = zset(ks, Args.str(a.get(1))).scores().get(Args.str(a.get(2)));
            return s == null ? RespValue.NULL_BULK : Types.bulk(Args.formatDouble(s));
        });
        r.register("zcard", 2, (a, ks) -> new IntegerReply(zset(ks, Args.str(a.get(1))).size()));
        r.register("zincrby", 4, WRITE, ZSetCommands::zincrby);
        r.register("zrank", 3, ZSetCommands::zrank);
        r.register("zrange", -4, ZSetCommands::zrange);
        r.register("zrangebyscore", -4, ZSetCommands::zrangebyscore);
    }

    private static ZSetObj zset(Keyspace ks, String key) {
        ZSetObj z = Types.zset(ks, key);
        return z == null ? ZSetObj.EMPTY : z;
    }

    /** ZADD key [NX | XX] [CH] score member [score member ...] */
    private static RespValue zadd(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        boolean nx = false, xx = false, ch = false;
        int i = 2;
        for (; i < args.size(); i++) {
            String o = Args.lower(args.get(i));
            if (o.equals("nx")) nx = true;
            else if (o.equals("xx")) xx = true;
            else if (o.equals("ch")) ch = true;
            else break;
        }
        int rest = args.size() - i;
        if (rest == 0 || rest % 2 != 0) {
            return Errors.SYNTAX;
        }
        if (nx && xx) {
            return new ErrorReply("ERR XX and NX options at the same time are not compatible");
        }
        // Parse every score first: one bad score must leave the set untouched.
        double[] scores = new double[rest / 2];
        for (int j = 0; j < scores.length; j++) {
            scores[j] = Args.doubleArg(args.get(i + 2 * j));
        }
        ZSetObj z = zset(ks, key);
        long added = 0;
        long changed = 0;
        for (int j = 0; j < scores.length; j++) {
            String member = Args.str(args.get(i + 2 * j + 1));
            Double old = z.scores().get(member);
            if ((nx && old != null) || (xx && old == null)) {
                continue;
            }
            if (old == null) {
                added++;
            } else if (old != scores[j]) {
                changed++;
            }
            z = z.put(member, scores[j]);
        }
        Types.store(ks, key, z);
        return new IntegerReply(ch ? added + changed : added);
    }

    private static RespValue zrem(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        ZSetObj z = zset(ks, key);
        long removed = 0;
        for (int i = 2; i < args.size(); i++) {
            ZSetObj next = z.remove(Args.str(args.get(i)));
            if (next != z) {
                removed++;
                z = next;
            }
        }
        if (removed > 0) {
            Types.store(ks, key, z);
        }
        return new IntegerReply(removed);
    }

    private static RespValue zincrby(List<byte[]> args, Keyspace ks) {
        String key = Args.str(args.get(1));
        double by = Args.doubleArg(args.get(2));
        String member = Args.str(args.get(3));
        ZSetObj z = zset(ks, key);
        Double old = z.scores().get(member);
        double next = (old == null ? 0 : old) + by;
        if (Double.isNaN(next)) {
            return new ErrorReply("ERR resulting score is not a number (NaN)");
        }
        Types.store(ks, key, z.put(member, next));
        return Types.bulk(Args.formatDouble(next));
    }

    private static RespValue zrank(List<byte[]> args, Keyspace ks) {
        ZSetObj z = zset(ks, Args.str(args.get(1)));
        String member = Args.str(args.get(2));
        Double s = z.scores().get(member);
        return s == null ? RespValue.NULL_BULK : new IntegerReply(z.order().rank(new ZEntry(s, member)));
    }

    /** ZRANGE key start stop [WITHSCORES] (by index; negative counts from the end). */
    private static RespValue zrange(List<byte[]> args, Keyspace ks) {
        boolean withScores = false;
        for (int i = 4; i < args.size(); i++) {
            if (Args.is(args.get(i), "withscores")) {
                withScores = true;
            } else {
                return Errors.SYNTAX;
            }
        }
        ZSetObj z = zset(ks, Args.str(args.get(1)));
        int n = z.size();
        int from = Args.indexArg(args.get(2));
        int to = Args.indexArg(args.get(3));
        from = Math.max(0, from < 0 ? n + from : from);
        to = Math.min(n - 1, to < 0 ? n + to : to);
        List<ZEntry> picked = from <= to ? z.order().range(from, to) : List.of();
        return reply(picked, withScores);
    }

    /** ZRANGEBYSCORE key min max [WITHSCORES] [LIMIT offset count]; "(" makes a bound exclusive. */
    private static RespValue zrangebyscore(List<byte[]> args, Keyspace ks) {
        String minArg = Args.str(args.get(2));
        String maxArg = Args.str(args.get(3));
        boolean minEx = minArg.startsWith("(");
        boolean maxEx = maxArg.startsWith("(");
        double min = Args.doubleArg(Args.bytes(minEx ? minArg.substring(1) : minArg));
        double max = Args.doubleArg(Args.bytes(maxEx ? maxArg.substring(1) : maxArg));
        boolean withScores = false;
        long offset = 0;
        long limit = -1;
        for (int i = 4; i < args.size(); i++) {
            if (Args.is(args.get(i), "withscores")) {
                withScores = true;
            } else if (Args.is(args.get(i), "limit") && i + 2 < args.size()) {
                offset = Args.longArg(args.get(i + 1));
                limit = Args.longArg(args.get(i + 2));
                i += 2;
            } else {
                return Errors.SYNTAX;
            }
        }
        ZSetObj z = zset(ks, Args.str(args.get(1)));
        List<ZEntry> picked = new ArrayList<>();
        long[] skip = {offset};
        long lim = limit;
        if (offset >= 0) {
            // Start at the first entry with score >= min; "" sorts before every member.
            z.order().forEachFrom(new ZEntry(min, ""), e -> {
                if (e.score() > max || (maxEx && e.score() == max)) {
                    return false;
                }
                if (minEx && e.score() == min) {
                    return true;
                }
                if (skip[0] > 0) {
                    skip[0]--;
                    return true;
                }
                if (lim >= 0 && picked.size() >= lim) {
                    return false;
                }
                picked.add(e);
                return true;
            });
        }
        return reply(picked, withScores);
    }

    private static RespValue reply(List<ZEntry> entries, boolean withScores) {
        List<RespValue> out = new ArrayList<>();
        for (ZEntry e : entries) {
            out.add(Types.bulk(e.member()));
            if (withScores) {
                out.add(Types.bulk(Args.formatDouble(e.score())));
            }
        }
        return new RespArray(out);
    }
}
