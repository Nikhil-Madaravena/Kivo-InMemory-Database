package dev.kivo.store;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Plain mutable {@link HashMap} keyspace, no history. Phase 1 ran on it; now it serves as the
 * simple reference model that tests compare the time-travel store against.
 */
public final class HashMapKeyspace implements Keyspace {
    private final Map<String, Entry> map = new HashMap<>();
    private final Clock clock;

    public HashMapKeyspace(Clock clock) {
        this.clock = clock;
    }

    /** The one place that reads the map: expired entries are removed on the spot (lazy expiry). */
    private Entry live(String key) {
        Entry e = map.get(key);
        if (e != null && e.isExpired(clock.nowMs())) {
            map.remove(key);
            return null;
        }
        return e;
    }

    @Override
    public long nowMs() {
        return clock.nowMs();
    }

    @Override
    public Entry entry(String key) {
        return live(key);
    }

    @Override
    public void put(String key, KivoObject value, long expiresAtMs) {
        map.put(key, new Entry(value, expiresAtMs));
    }

    @Override
    public boolean delete(String key) {
        return live(key) != null && map.remove(key) != null;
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

    @Override
    public void forEachLive(BiConsumer<String, Entry> action) {
        long now = clock.nowMs();
        for (Map.Entry<String, Entry> e : new ArrayList<>(map.entrySet())) {
            if (!e.getValue().isExpired(now)) {
                action.accept(e.getKey(), e.getValue());
            }
        }
    }

    @Override
    public void clear() {
        map.clear();
    }
}
