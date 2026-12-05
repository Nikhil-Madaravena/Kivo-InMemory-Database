package dev.kivo.persistence;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespWriter;
import dev.kivo.store.History.Version;
import dev.kivo.store.KivoDb;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Append-only file. Every commit appends one record:
 * {@code *3 :lsn :timeMs *N [command...]} in plain RESP, so it is easy to read with any tool.
 *
 * <p>The event loop only does the {@code write} (into the OS page cache, fast). Making it
 * durable ({@code fsync}) happens per policy: after every record ("always"), once a second on a
 * background thread ("everysec", the default), or never ("no", the OS decides).
 *
 * <p>The log is split into segment files named by the first lsn they hold, so old segments can be
 * deleted whole once a snapshot covers them.
 */
public final class AofWriter implements KivoDb.CommitListener, Closeable {
    private final Path dir;
    private final String fsync;
    private final long segmentBytes;
    private final Object lock = new Object();
    private final ScheduledExecutorService syncer;
    private FileChannel channel;
    private long segmentSize;
    private boolean dirty;
    private volatile String lastError;

    /** Opens the newest segment for appending, or creates one starting at {@code nextLsn}. */
    public AofWriter(Path dir, String fsync, long segmentBytes, long nextLsn) throws IOException {
        this.dir = dir;
        this.fsync = fsync;
        this.segmentBytes = segmentBytes;
        List<Segments.Segment> existing = Segments.list(dir);
        Path path = existing.isEmpty() ? Segments.path(dir, nextLsn) : existing.get(existing.size() - 1).path();
        open(path);
        if (fsync.equals("everysec")) {
            syncer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "kivo-aof-fsync");
                t.setDaemon(true);
                return t;
            });
            syncer.scheduleAtFixedRate(this::syncIfDirty, 1, 1, TimeUnit.SECONDS);
        } else {
            syncer = null;
        }
    }

    private void open(Path path) throws IOException {
        channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        segmentSize = channel.size();
    }

    /** Last write error, or null. */
    public String lastError() {
        return lastError;
    }

    static byte[] encode(Version v, List<List<byte[]>> effects) {
        List<RespValue> cmds = new ArrayList<>(effects.size());
        for (List<byte[]> cmd : effects) {
            List<RespValue> parts = new ArrayList<>(cmd.size());
            for (byte[] b : cmd) {
                parts.add(new BulkString(b));
            }
            cmds.add(new RespArray(parts));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RespWriter.write(new RespArray(List.of(new IntegerReply(v.lsn()), new IntegerReply(v.timeMs()), new RespArray(cmds))), out);
        return out.toByteArray();
    }

    @Override
    public void onCommit(Version v, List<List<byte[]>> effects, Set<String> changedKeys) {
        byte[] record = encode(v, effects);
        synchronized (lock) {
            try {
                ByteBuffer buf = ByteBuffer.wrap(record);
                while (buf.hasRemaining()) {
                    channel.write(buf);
                }
                segmentSize += record.length;
                if (fsync.equals("always")) {
                    channel.force(false);
                } else {
                    dirty = true;
                }
                if (segmentSize >= segmentBytes) {
                    channel.force(false);
                    channel.close();
                    open(Segments.path(dir, v.lsn() + 1));
                }
                lastError = null;
            } catch (IOException e) {
                lastError = e.toString();
                System.err.println("kivo: AOF write failed: " + e);
            }
        }
    }

    private void syncIfDirty() {
        synchronized (lock) {
            if (!dirty) {
                return;
            }
            try {
                channel.force(false);
                dirty = false;
            } catch (IOException e) {
                lastError = e.toString();
                System.err.println("kivo: AOF fsync failed: " + e);
            }
        }
    }

    /**
     * Deletes segments whose every record is at or before {@code snapshotLsn}. A segment's
     * records end where the next segment starts, so segment i is covered when
     * start(i+1) - 1 <= snapshotLsn. The active (last) segment is never deleted.
     */
    public int deleteCoveredSegments(long snapshotLsn) throws IOException {
        synchronized (lock) {
            List<Segments.Segment> segs = Segments.list(dir);
            int deleted = 0;
            for (int i = 0; i + 1 < segs.size(); i++) {
                if (segs.get(i + 1).startLsn() - 1 <= snapshotLsn) {
                    Files.deleteIfExists(segs.get(i).path());
                    deleted++;
                }
            }
            return deleted;
        }
    }

    @Override
    public void close() throws IOException {
        if (syncer != null) {
            syncer.shutdownNow();
        }
        synchronized (lock) {
            channel.force(false);
            channel.close();
        }
    }
}
