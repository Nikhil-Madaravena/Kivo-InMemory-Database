package dev.kivo.store;

import dev.kivo.store.KivoObject.HashObj;
import dev.kivo.store.KivoObject.ListObj;
import dev.kivo.store.KivoObject.SetObj;
import dev.kivo.store.KivoObject.Str;
import dev.kivo.store.KivoObject.ZEntry;
import dev.kivo.store.KivoObject.ZSetObj;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Binary form of an {@link Entry}, used by snapshots and by logged rollback effects. */
public final class EntryCodec {
    private static final int STR = 0, HASH = 1, SET = 2, LIST = 3, ZSET = 4;

    private EntryCodec() {}

    public static byte[] encode(Entry e) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            write(out, e);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return bytes.toByteArray();
    }

    public static Entry decode(byte[] data) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            return read(in);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    public static void write(DataOutputStream out, Entry e) throws IOException {
        out.writeLong(e.expiresAtMs());
        KivoObject v = e.value();
        if (v instanceof Str s) {
            out.writeByte(STR);
            writeBytes(out, s.value());
        } else if (v instanceof HashObj h) {
            out.writeByte(HASH);
            out.writeInt(h.fields().size());
            IOException[] err = new IOException[1];
            h.fields().forEach((f, val) -> {
                try {
                    writeString(out, f);
                    writeBytes(out, val);
                } catch (IOException ex) {
                    err[0] = ex;
                }
            });
            if (err[0] != null) throw err[0];
        } else if (v instanceof SetObj s) {
            out.writeByte(SET);
            out.writeInt(s.members().size());
            for (String m : s.members().keys()) {
                writeString(out, m);
            }
        } else if (v instanceof ListObj l) {
            out.writeByte(LIST);
            out.writeInt(l.items().size());
            for (byte[] b : l.items().toList()) {
                writeBytes(out, b);
            }
        } else if (v instanceof ZSetObj z) {
            out.writeByte(ZSET);
            out.writeInt(z.size());
            for (ZEntry ze : z.order().toList()) {
                writeString(out, ze.member());
                out.writeDouble(ze.score());
            }
        }
    }

    public static Entry read(DataInputStream in) throws IOException {
        long exp = in.readLong();
        int type = in.readByte();
        KivoObject v;
        switch (type) {
            case STR -> v = new Str(readBytes(in));
            case HASH -> {
                Hamt<String, byte[]> f = Hamt.empty();
                for (int n = in.readInt(); n > 0; n--) {
                    f = f.put(readString(in), readBytes(in));
                }
                v = new HashObj(f);
            }
            case SET -> {
                Hamt<String, Boolean> m = Hamt.empty();
                for (int n = in.readInt(); n > 0; n--) {
                    m = m.put(readString(in), Boolean.TRUE);
                }
                v = new SetObj(m);
            }
            case LIST -> {
                PList<byte[]> l = PList.empty();
                for (int n = in.readInt(); n > 0; n--) {
                    l = l.pushBack(readBytes(in));
                }
                v = new ListObj(l);
            }
            case ZSET -> {
                ZSetObj z = ZSetObj.EMPTY;
                for (int n = in.readInt(); n > 0; n--) {
                    String m = readString(in);
                    z = z.put(m, in.readDouble());
                }
                v = z;
            }
            default -> throw new IOException("unknown value type " + type);
        }
        return new Entry(v, exp);
    }

    public static void writeBytes(DataOutputStream out, byte[] b) throws IOException {
        out.writeInt(b.length);
        out.write(b);
    }

    public static byte[] readBytes(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) {
            throw new IOException("negative length");
        }
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    public static void writeString(DataOutputStream out, String s) throws IOException {
        writeBytes(out, s.getBytes(StandardCharsets.ISO_8859_1));
    }

    public static String readString(DataInputStream in) throws IOException {
        return new String(readBytes(in), StandardCharsets.ISO_8859_1);
    }
}
