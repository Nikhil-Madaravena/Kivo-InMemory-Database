package dev.kivo.store;

import java.util.HashMap;
import java.util.Map;

/** Phase-1 keyspace: a plain mutable {@link HashMap}. Replaced by the HAMT in phase 2. */
public final class HashMapKeyspace implements Keyspace {

    /** What we store per key. The expiry lives next to the value so one lookup gets both. */
    private record Entry(byte[] value, long expiresAtMs) {
        boolean isExpired(long nowMs) {
            return expiresAtMs != NO_EXPIRY && expiresAtMs <= nowMs;
        }
    }

    private final Map<String, Entry> map = new HashMap<>();
    private final Clock clock;

    public HashMapKeyspace(Clock clock) {
        this.clock = clock;
    }

    /**
     * The one place that reads the map. Every public method goes through it, so no
     * method can forget the expiry check. An expired entry is removed on the spot.
     */
    private Entry live(String key) {
        Entry e = map.get(key);
        if (e != null && e.isExpired(clock.nowMs())) {
            map.remove(key);
            return null;
        }
        return e;
    }

    @Override
    public byte[] get(String key) {
        Entry e = live(key);
        return e == null ? null : e.value();
    }

    @Override
    public void set(String key, byte[] value, long expiresAtMs) {
        map.put(key, new Entry(value, expiresAtMs));
    }

    @Override
    public boolean delete(String key) {
        // live() first: deleting an already-expired key must report false, like Redis DEL -> 0.
        return live(key) != null && map.remove(key) != null;
    }

    @Override
    public boolean exists(String key) {
        return live(key) != null;
    }

    @Override
    public long expiresAt(String key) {
        Entry e = live(key);
        return e == null ? MISSING : e.expiresAtMs();
    }

    @Override
    public boolean setExpiresAt(String key, long expiresAtMs) {
        Entry e = live(key);
        if (e == null) {
            return false;
        }
        map.put(key, new Entry(e.value(), expiresAtMs));
        return true;
    }

    @Override
    public int size() {
        return map.size();
    }
}
