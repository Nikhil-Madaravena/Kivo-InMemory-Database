package dev.kivo.persistence;

import dev.kivo.command.CommandRegistry;
import dev.kivo.store.History.Version;
import dev.kivo.store.KivoDb;
import dev.kivo.store.Root;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Durability, start to finish.
 *
 * <p>Startup: load the snapshot (the database at the start of the retention window), then replay
 * every AOF record after it. That rebuilds both the data and the history inside the window.
 *
 * <p>Running: the AOF writer logs each commit; a background thread periodically snapshots the
 * OLDEST version still in history and deletes AOF segments that snapshot now covers.
 */
public final class Persistence implements Closeable {
    private final Path dir;
    private final KivoDb db;
    private final CommandRegistry registry;
    private final String fsync;
    private final long segmentBytes;
    private final long snapshotIntervalMs;
    private AofWriter aof;
    private ScheduledExecutorService snapshotter;
    private long lastSnapshotLsn = -1;
    private AofLoader.Result loadResult;

    public Persistence(Path dir, KivoDb db, CommandRegistry registry, String fsync, long segmentBytes, long snapshotIntervalMs) {
        this.dir = dir;
        this.db = db;
        this.registry = registry;
        this.fsync = fsync;
        this.segmentBytes = segmentBytes;
        this.snapshotIntervalMs = snapshotIntervalMs;
    }

    /** Restores the database from disk. Call before the server accepts clients. */
    public AofLoader.Result load() throws IOException {
        Files.createDirectories(dir);
        Version snap = SnapshotFile.read(dir);
        if (snap != null) {
            db.restoreBase(snap);
            lastSnapshotLsn = snap.lsn();
        } else {
            // Empty database "since the beginning of time", so replayed records keep their own times.
            db.restoreBase(new Version(0, 0, Root.EMPTY));
        }
        loadResult = AofLoader.replay(dir, db, registry, snap == null ? 0 : snap.lsn());
        if (db.current().lsn() == 0 && db.current().timeMs() == 0) {
            db.restoreBase(new Version(0, db.nowMs(), Root.EMPTY)); // nothing on disk at all
        }
        return loadResult;
    }

    public AofLoader.Result loadResult() {
        return loadResult;
    }

    /** Starts logging new commits and the periodic snapshot. */
    public void start() throws IOException {
        aof = new AofWriter(dir, fsync, segmentBytes, db.current().lsn() + 1);
        db.addListener(aof);
        snapshotter = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "kivo-snapshot");
            t.setDaemon(true);
            return t;
        });
        snapshotter.scheduleWithFixedDelay(() -> {
            try {
                snapshotNow();
            } catch (IOException | RuntimeException e) {
                System.err.println("kivo: snapshot failed: " + e);
            }
        }, snapshotIntervalMs, snapshotIntervalMs, TimeUnit.MILLISECONDS);
    }

    /** Snapshots the oldest retained version (if newer than the last one) and prunes the AOF. */
    public synchronized long snapshotNow() throws IOException {
        Version base = db.history().oldest();
        if (base.lsn() > lastSnapshotLsn) {
            SnapshotFile.write(dir, base);
            lastSnapshotLsn = base.lsn();
            if (aof != null) {
                aof.deleteCoveredSegments(base.lsn());
            }
        }
        return lastSnapshotLsn;
    }

    public String aofError() {
        return aof == null ? null : aof.lastError();
    }

    @Override
    public void close() throws IOException {
        if (snapshotter != null) {
            snapshotter.shutdownNow();
        }
        if (aof != null) {
            db.removeListener(aof);
            aof.close();
        }
    }
}
