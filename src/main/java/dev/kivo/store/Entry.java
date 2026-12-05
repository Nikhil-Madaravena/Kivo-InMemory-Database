package dev.kivo.store;

/** What the keyspace stores per key: the value and when it expires (Unix ms, or -1). */
public record Entry(KivoObject value, long expiresAtMs) {
    public boolean isExpired(long nowMs) {
        return expiresAtMs != Keyspace.NO_EXPIRY && expiresAtMs <= nowMs;
    }
}
