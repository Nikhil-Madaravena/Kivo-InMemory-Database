package dev.kivo.store;

/**
 * The database: key to value, plus an optional expiry time per key.
 *
 * <p>Commands only talk to this interface. Phase 1 implements it with a {@code HashMap};
 * phase 2 swaps in the persistent HAMT (for time travel) and every command and test
 * stays the same.
 *
 * <p>Expiry rule for every method: a key whose expiry time is {@code <= now} does not
 * exist. Implementations remove it when they notice (lazy expiry).
 *
 * <p>Not thread-safe by design: only the event-loop thread calls it.
 */
public interface Keyspace {
    /** Means "this key never expires", both as an argument and as a return value. */
    long NO_EXPIRY = -1;
    /** Returned by {@link #expiresAt} when the key does not exist. */
    long MISSING = -2;

    /** The value, or {@code null} if the key is missing or expired. */
    byte[] get(String key);

    /** Insert or replace. {@code expiresAtMs} is Unix ms, or {@link #NO_EXPIRY}. */
    void set(String key, byte[] value, long expiresAtMs);

    /** @return true if a live key was removed. */
    boolean delete(String key);

    boolean exists(String key);

    /** Expiry time in Unix ms, {@link #NO_EXPIRY}, or {@link #MISSING}. */
    long expiresAt(String key);

    /**
     * Change only the expiry of an existing key ({@link #NO_EXPIRY} removes it).
     * @return false if the key is missing.
     */
    boolean setExpiresAt(String key, long expiresAtMs);

    /** Number of stored keys. May include expired keys nobody has touched yet (like Redis DBSIZE). */
    int size();
}
