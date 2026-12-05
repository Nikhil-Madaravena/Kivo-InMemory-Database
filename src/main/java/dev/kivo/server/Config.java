package dev.kivo.server;

/**
 * Server settings.
 *
 * @param dir               data directory for the AOF and snapshots; {@code null} = no persistence
 * @param appendFsync       "always", "everysec" or "no"
 * @param adminPort         HTTP admin API + GUI port; -1 = disabled, 0 = any free port
 */
public record Config(
        String host,
        int port,
        int maxBulkBytes,
        int tickMs,
        long retentionMs,
        int maxHistoryEntries,
        String dir,
        String appendFsync,
        long snapshotIntervalMs,
        long aofSegmentBytes,
        int adminPort) {

    /** Defaults for running the real server. */
    public static Config defaults() {
        return new Config("127.0.0.1", 6379, 64 * 1024 * 1024, 100,
                15 * 60_000L, 1_000_000, "data", "everysec", 60_000L, 64L * 1024 * 1024, 7379);
    }

    /** In-memory only, no admin port, OS-chosen port: what tests want. */
    public static Config forTests() {
        return defaults().withPort(0).withDir(null).withAdminPort(-1);
    }

    public Config withPort(int v) {
        return new Config(host, v, maxBulkBytes, tickMs, retentionMs, maxHistoryEntries, dir, appendFsync, snapshotIntervalMs, aofSegmentBytes, adminPort);
    }

    public Config withHost(String v) {
        return new Config(v, port, maxBulkBytes, tickMs, retentionMs, maxHistoryEntries, dir, appendFsync, snapshotIntervalMs, aofSegmentBytes, adminPort);
    }

    public Config withTickMs(int v) {
        return new Config(host, port, maxBulkBytes, v, retentionMs, maxHistoryEntries, dir, appendFsync, snapshotIntervalMs, aofSegmentBytes, adminPort);
    }

    public Config withRetentionMs(long v) {
        return new Config(host, port, maxBulkBytes, tickMs, v, maxHistoryEntries, dir, appendFsync, snapshotIntervalMs, aofSegmentBytes, adminPort);
    }

    public Config withMaxHistoryEntries(int v) {
        return new Config(host, port, maxBulkBytes, tickMs, retentionMs, v, dir, appendFsync, snapshotIntervalMs, aofSegmentBytes, adminPort);
    }

    public Config withDir(String v) {
        return new Config(host, port, maxBulkBytes, tickMs, retentionMs, maxHistoryEntries, v, appendFsync, snapshotIntervalMs, aofSegmentBytes, adminPort);
    }

    public Config withAppendFsync(String v) {
        if (!v.equals("always") && !v.equals("everysec") && !v.equals("no")) {
            throw new IllegalArgumentException("appendfsync must be always, everysec or no");
        }
        return new Config(host, port, maxBulkBytes, tickMs, retentionMs, maxHistoryEntries, dir, v, snapshotIntervalMs, aofSegmentBytes, adminPort);
    }

    public Config withSnapshotIntervalMs(long v) {
        return new Config(host, port, maxBulkBytes, tickMs, retentionMs, maxHistoryEntries, dir, appendFsync, v, aofSegmentBytes, adminPort);
    }

    public Config withAofSegmentBytes(long v) {
        return new Config(host, port, maxBulkBytes, tickMs, retentionMs, maxHistoryEntries, dir, appendFsync, snapshotIntervalMs, v, adminPort);
    }

    public Config withAdminPort(int v) {
        return new Config(host, port, maxBulkBytes, tickMs, retentionMs, maxHistoryEntries, dir, appendFsync, snapshotIntervalMs, aofSegmentBytes, v);
    }
}
