package dev.kivo.store;

import java.util.Comparator;

/**
 * The whole database at one moment: every key, plus an index of keys by expiry time.
 * Immutable; a write produces a new Root that shares almost everything with the old one.
 */
public record Root(Hamt<String, Entry> keys, PSortedSet<ExpiryKey> expiries) {

    /** Expiry index element, ordered by time then key, so the next key to expire is first(). */
    public record ExpiryKey(long atMs, String key) {
        static final Comparator<ExpiryKey> ORDER =
                Comparator.comparingLong(ExpiryKey::atMs).thenComparing(ExpiryKey::key);
    }

    public static final Root EMPTY = new Root(Hamt.empty(), PSortedSet.empty(ExpiryKey.ORDER));

    /** Raw lookup: ignores expiry. */
    public Entry get(String key) {
        return keys.get(key);
    }

    public int size() {
        return keys.size();
    }

    public Root put(String key, Entry e) {
        Entry old = keys.get(key);
        PSortedSet<ExpiryKey> exp = expiries;
        if (old != null && old.expiresAtMs() != Keyspace.NO_EXPIRY) {
            exp = exp.remove(new ExpiryKey(old.expiresAtMs(), key));
        }
        if (e.expiresAtMs() != Keyspace.NO_EXPIRY) {
            exp = exp.add(new ExpiryKey(e.expiresAtMs(), key));
        }
        return new Root(keys.put(key, e), exp);
    }

    public Root remove(String key) {
        Entry old = keys.get(key);
        if (old == null) {
            return this;
        }
        PSortedSet<ExpiryKey> exp = expiries;
        if (old.expiresAtMs() != Keyspace.NO_EXPIRY) {
            exp = exp.remove(new ExpiryKey(old.expiresAtMs(), key));
        }
        return new Root(keys.remove(key), exp);
    }
}
