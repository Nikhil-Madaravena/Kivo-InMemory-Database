package dev.kivo.store;

import java.util.function.BiConsumer;

/**
 * A read-only keyspace over one immutable {@link Root}, with expiry judged at {@code atMs}.
 * This is how {@code AT <time> GET k} works: the normal GET code runs against a past root.
 * Safe to use from any thread, because the root never changes.
 */
public final class RootView implements Keyspace {
    private final Root root;
    private final long atMs;

    public RootView(Root root, long atMs) {
        this.root = root;
        this.atMs = atMs;
    }

    public Root root() {
        return root;
    }

    @Override
    public long nowMs() {
        return atMs;
    }

    @Override
    public Entry entry(String key) {
        Entry e = root.get(key);
        return e == null || e.isExpired(atMs) ? null : e;
    }

    @Override
    public int size() {
        return root.size();
    }

    @Override
    public void forEachLive(BiConsumer<String, Entry> action) {
        root.keys().forEach((k, e) -> {
            if (!e.isExpired(atMs)) {
                action.accept(k, e);
            }
        });
    }

    @Override
    public void put(String key, KivoObject value, long expiresAtMs) {
        throw readOnly();
    }

    @Override
    public boolean delete(String key) {
        throw readOnly();
    }

    @Override
    public boolean setExpiresAt(String key, long expiresAtMs) {
        throw readOnly();
    }

    @Override
    public void clear() {
        throw readOnly();
    }

    private static IllegalStateException readOnly() {
        return new IllegalStateException("read-only view of a past root");
    }
}
