package dev.kivo.persistence;

import dev.kivo.store.Entry;
import dev.kivo.store.EntryCodec;
import dev.kivo.store.History.Version;
import dev.kivo.store.Root;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

/**
 * One full database version on disk.
 * Format: "KIVOSNAP" | int format=1 | long lsn | long timeMs | int count |
 * count x (key, entry) | long CRC32 of everything before it.
 *
 * <p>Crash safety: written to a .tmp file, fsynced, then atomically renamed over the old one,
 * so a crash at any moment leaves either the old snapshot or the new one, never half of one.
 * Because roots are immutable, this runs on a background thread with no pause and no fork.
 */
public final class SnapshotFile {
    static final String NAME = "snapshot.kivo";
    private static final byte[] MAGIC = {'K', 'I', 'V', 'O', 'S', 'N', 'A', 'P'};

    private SnapshotFile() {}

    public static void write(Path dir, Version v) throws IOException {
        Path tmp = dir.resolve(NAME + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp.toFile())) {
            CRC32 crc = new CRC32();
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new CheckedOutputStream(fos, crc), 1 << 16));
            out.write(MAGIC);
            out.writeInt(1);
            out.writeLong(v.lsn());
            out.writeLong(v.timeMs());
            Root root = v.root();
            out.writeInt(root.size());
            for (String key : root.keys().keys()) {
                EntryCodec.writeString(out, key);
                EntryCodec.write(out, root.get(key));
            }
            out.flush();
            new DataOutputStream(fos).writeLong(crc.getValue()); // the checksum itself is not checksummed
            fos.getFD().sync();
        }
        Files.move(tmp, dir.resolve(NAME), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** @return the stored version, or null if there is no snapshot. */
    public static Version read(Path dir) throws IOException {
        Path p = dir.resolve(NAME);
        if (!Files.exists(p)) {
            return null;
        }
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(p), 1 << 16)) {
            CRC32 crc = new CRC32();
            DataInputStream in = new DataInputStream(new CheckedInputStream(raw, crc));
            byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!java.util.Arrays.equals(magic, MAGIC) || in.readInt() != 1) {
                throw new IOException(p + " is not a Kivo snapshot");
            }
            long lsn = in.readLong();
            long time = in.readLong();
            Root root = Root.EMPTY;
            for (int n = in.readInt(); n > 0; n--) {
                String key = EntryCodec.readString(in);
                Entry e = EntryCodec.read(in);
                root = root.put(key, e);
            }
            long expected = crc.getValue();
            long stored = new DataInputStream(raw).readLong();
            if (stored != expected) {
                throw new IOException(p + " is corrupted (checksum mismatch)");
            }
            return new Version(lsn, time, root);
        }
    }
}
