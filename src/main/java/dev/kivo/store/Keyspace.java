package dev.kivo.store;

import java.util.function.BiConsumer;

/**
 * The database as commands see it: key to {@link Entry} (value + expiry).
 *
 * <p>Expiry rule for every method: a key whose expiry time is {@code <= nowMs()} does not exist.
 * {@link #nowMs()} is "now" for the live database and the requested moment for a time-travel
 * view, so every read command works in the past unchanged.
 *
 * <p>Not thread-safe by design: only the event-loop thread calls it.
 */
public interface Keyspace {
    /** Means "this key never expires", both as an argument and as a return value. */
    long NO_EXPIRY = -1;
    /** Returned by {@link #expiresAt} when the key does not exist. */
    long MISSING = -2;

    /** The time at which expiry is judged (and that relative expiries are computed from). */
    long nowMs();

    /** The live entry, or {@code null} if the key is missing or expired. */
    Entry entry(String key);

    /** Insert or replace. {@code expiresAtMs} is Unix ms, or {@link #NO_EXPIRY}. */
    void put(String key, KivoObject value, long expiresAtMs);

    /** @return true if a live key was removed. */
    boolean delete(String key);

    /**
     * Change only the expiry of an existing key ({@link #NO_EXPIRY} removes it).
     * @return false if the key is missing.
     */
    boolean setExpiresAt(String key, long expiresAtMs);

    /** Number of stored keys. May include expired keys nobody has touched yet (like Redis DBSIZE). */
    int size();

    /** Visits every live key. */
    void forEachLive(BiConsumer<String, Entry> action);

    /** Removes every key. */
    void clear();

    // ---- string conveniences --------------------------------------------------------------

    /** The string value, {@code null} if missing; throws {@link WrongTypeException} for other types. */
    default byte[] get(String key) {
        Entry e = entry(key);
        if (e == null) {
            return null;
        }
        if (e.value() instanceof KivoObject.Str s) {
            return s.value();
        }
        throw new WrongTypeException();
    }

    default void set(String key, byte[] value, long expiresAtMs) {
        put(key, new KivoObject.Str(value), expiresAtMs);
    }

    default boolean exists(String key) {
        return entry(key) != null;
    }

    /** Expiry time in Unix ms, {@link #NO_EXPIRY}, or {@link #MISSING}. */
    default long expiresAt(String key) {
        Entry e = entry(key);
        return e == null ? MISSING : e.expiresAtMs();
    }
}
