package dev.kivo.persistence;

import dev.kivo.command.CommandRegistry;
import dev.kivo.protocol.ProtocolException;
import dev.kivo.protocol.RespParser;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.History.Version;
import dev.kivo.store.KivoDb;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.nio.file.Path;
import java.util.List;

/**
 * Replays AOF records into the database. Each record is re-run with "now" set to its recorded
 * time, so relative expiries (EXPIRE k 10) and history times come out exactly as before.
 *
 * <p>A crash can leave a half-written record at the very end of the newest segment. That
 * tail is detected (incomplete or unparsable) and cut off. Damage anywhere else is an error.
 */
public final class AofLoader {
    private AofLoader() {}

    /** Result of a replay. */
    public record Result(int records, long lastLsn, long truncatedBytes) {}

    public static Result replay(Path dir, KivoDb db, CommandRegistry registry, long afterLsn) throws IOException {
        List<Segments.Segment> segs = Segments.list(dir);
        RespParser parser = new RespParser(Integer.MAX_VALUE - 16);
        int records = 0;
        long truncated = 0;
        for (int s = 0; s < segs.size(); s++) {
            Path path = segs.get(s).path();
            boolean last = s == segs.size() - 1;
            ByteBuffer buf = ByteBuffer.wrap(Files.readAllBytes(path));
            while (buf.hasRemaining()) {
                int start = buf.position();
                RespValue v;
                try {
                    v = parser.tryParse(buf);
                } catch (ProtocolException e) {
                    v = null;
                }
                if (v == null) {
                    if (!last) {
                        throw new IOException(path + " is damaged at byte " + start);
                    }
                    truncated = buf.limit() - start;
                    System.err.println("kivo: cutting " + truncated + " bytes of torn record from " + path);
                    try (FileChannel ch = FileChannel.open(path, StandardOpenOption.WRITE)) {
                        ch.truncate(start);
                        ch.force(true);
                    }
                    break;
                }
                long lsn = apply(v, db, registry, afterLsn, path);
                if (lsn > 0) {
                    records++;
                }
            }
        }
        return new Result(records, db.current().lsn(), truncated);
    }

    /** @return the lsn applied, or 0 if the record was skipped (already in the snapshot). */
    private static long apply(RespValue v, KivoDb db, CommandRegistry registry, long afterLsn, Path path) throws IOException {
        if (!(v instanceof RespArray rec) || rec.isNull() || rec.items().size() != 3
                || !(rec.items().get(0) instanceof IntegerReply lsnR)
                || !(rec.items().get(1) instanceof IntegerReply timeR)
                || !(rec.items().get(2) instanceof RespArray cmds)) {
            throw new IOException(path + " contains a malformed record");
        }
        long lsn = lsnR.value();
        if (lsn <= afterLsn) {
            return 0;
        }
        if (db.current().lsn() == 0 && db.current().timeMs() == 0) {
            // Fresh log, no snapshot: the empty database starts at the first record's time, not 1970.
            db.restoreBase(new Version(0, timeR.value(), db.current().root()));
        }
        long expected = db.current().lsn() + 1;
        if (lsn != expected) {
            throw new IOException(path + ": expected lsn " + expected + " but found " + lsn);
        }
        db.setReplayTime(timeR.value());
        try {
            for (RespValue c : cmds.items()) {
                registry.execute(CommandRegistry.toArgs((RespArray) c), db);
            }
            Version committed = db.commit();
            if (committed == null || committed.lsn() != lsn) {
                throw new IOException("replay diverged at lsn " + lsn);
            }
        } catch (ProtocolException e) {
            throw new IOException(path + " contains a malformed command at lsn " + lsn, e);
        } finally {
            db.clearReplayTime();
        }
        return lsn;
    }
}
