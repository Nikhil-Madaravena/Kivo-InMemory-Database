package dev.kivo.protocol;

import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Turns a {@link RespValue} into RESP2 bytes. The mirror image of {@link RespParser}. */
public final class RespWriter {
    private static final byte[] CRLF = {'\r', '\n'};

    private RespWriter() {}

    public static void write(RespValue v, ByteArrayOutputStream out) {
        if (v instanceof SimpleString s) {
            line('+', s.value(), out);
        } else if (v instanceof ErrorReply e) {
            line('-', e.message(), out);
        } else if (v instanceof IntegerReply i) {
            line(':', Long.toString(i.value()), out);
        } else if (v instanceof BulkString b) {
            if (b.isNull()) {
                line('$', "-1", out);
            } else {
                line('$', Integer.toString(b.value().length), out);
                out.writeBytes(b.value());
                out.writeBytes(CRLF);
            }
        } else if (v instanceof RespArray a) {
            if (a.isNull()) {
                line('*', "-1", out);
            } else {
                line('*', Integer.toString(a.items().size()), out);
                for (RespValue item : a.items()) {
                    write(item, out);
                }
            }
        } else {
            // Unreachable: RespValue is sealed and every permitted type is handled above.
            throw new IllegalStateException("unknown RespValue: " + v);
        }
    }

    /** Type byte, text, CRLF. ISO-8859-1 so key names echoed in errors round-trip byte for byte. */
    private static void line(char type, String text, ByteArrayOutputStream out) {
        out.write(type);
        out.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(CRLF);
    }
}
