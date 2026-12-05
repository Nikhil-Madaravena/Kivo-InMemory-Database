package dev.kivo.command;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Entry;
import dev.kivo.store.KivoObject;
import dev.kivo.store.KivoObject.HashObj;
import dev.kivo.store.KivoObject.ListObj;
import dev.kivo.store.KivoObject.SetObj;
import dev.kivo.store.KivoObject.Str;
import dev.kivo.store.KivoObject.ZSetObj;
import dev.kivo.store.Keyspace;
import dev.kivo.store.WrongTypeException;
import java.util.ArrayList;
import java.util.List;

/** Typed access to keys, and the "empty collection means no key" rule. */
final class Types {
    private Types() {}

    static HashObj hash(Keyspace ks, String key) {
        return as(ks.entry(key), HashObj.class);
    }

    static SetObj set(Keyspace ks, String key) {
        return as(ks.entry(key), SetObj.class);
    }

    static ListObj list(Keyspace ks, String key) {
        return as(ks.entry(key), ListObj.class);
    }

    static ZSetObj zset(Keyspace ks, String key) {
        return as(ks.entry(key), ZSetObj.class);
    }

    private static <T extends KivoObject> T as(Entry e, Class<T> type) {
        if (e == null) {
            return null;
        }
        if (!type.isInstance(e.value())) {
            throw new WrongTypeException();
        }
        return type.cast(e.value());
    }

    /**
     * Stores an updated value, keeping the key's current expiry. An empty collection deletes
     * the key instead, as in Redis (there is no such thing as an empty hash/set/list/zset key).
     */
    static void store(Keyspace ks, String key, KivoObject value) {
        boolean empty = (value instanceof HashObj h && h.fields().isEmpty())
                || (value instanceof SetObj s && s.members().isEmpty())
                || (value instanceof ListObj l && l.items().isEmpty())
                || (value instanceof ZSetObj z && z.size() == 0);
        if (empty) {
            ks.delete(key);
            return;
        }
        long exp = ks.expiresAt(key);
        ks.put(key, value, exp == Keyspace.MISSING ? Keyspace.NO_EXPIRY : exp);
    }

    static BulkString bulk(String s) {
        return new BulkString(Args.bytes(s));
    }

    /** A whole value as RESP, for HISTORY and the admin API. */
    static RespValue render(KivoObject v) {
        List<RespValue> out = new ArrayList<>();
        if (v instanceof Str s) {
            return new BulkString(s.value());
        } else if (v instanceof HashObj h) {
            h.fields().forEach((f, val) -> {
                out.add(bulk(f));
                out.add(new BulkString(val));
            });
        } else if (v instanceof SetObj s) {
            s.members().forEach((m, t) -> out.add(bulk(m)));
        } else if (v instanceof ListObj l) {
            l.items().forEach(b -> out.add(new BulkString(b)));
        } else if (v instanceof ZSetObj z) {
            for (KivoObject.ZEntry e : z.order().toList()) {
                out.add(bulk(e.member()));
                out.add(bulk(Args.formatDouble(e.score())));
            }
        }
        return new RespArray(out);
    }
}
