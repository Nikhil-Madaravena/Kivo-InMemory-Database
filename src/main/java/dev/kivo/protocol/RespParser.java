package dev.kivo.protocol;

import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Incremental RESP2 parser.
 *
 * <p>{@link #tryParse} either returns one complete value and moves the buffer past it,
 * or returns {@code null} ("not enough bytes yet") and leaves the buffer exactly as it was.
 * Every helper below follows the same rule: return {@code null} as soon as a byte it needs
 * is missing, and the caller passes that {@code null} straight up.
 *
 * <p>It never allocates based on a length the client claims; lengths are checked
 * against limits first, and data is copied only once all of it is in the buffer.
 */
public final class RespParser {
    /** Same as Redis: at most 1,048,576 items in one array. */
    public static final int MAX_ARRAY_LENGTH = 1024 * 1024;
    /** Same as Redis: a line (inline command or length header) may not exceed 64 KiB. */
    public static final int MAX_LINE_BYTES = 64 * 1024;
    /** Client commands are flat arrays; deep nesting can only be an attack on our stack. */
    public static final int MAX_DEPTH = 8;

    private final int maxBulkBytes;

    public RespParser(int maxBulkBytes) {
        if (maxBulkBytes < 0) {
            throw new IllegalArgumentException("maxBulkBytes must be >= 0");
        }
        this.maxBulkBytes = maxBulkBytes;
    }

    /**
     * @param buf in read mode (position = first unread byte, limit = end of data)
     * @return one value, or {@code null} if {@code buf} does not yet hold a complete one
     * @throws ProtocolException if the bytes can never become valid RESP
     */
    public RespValue tryParse(ByteBuffer buf) throws ProtocolException {
        if (!buf.hasRemaining()) {
            return null;
        }
        int start = buf.position();
        RespValue v = isTypeByte(buf.get(start)) ? parseValue(buf, 0) : parseInline(buf);
        if (v == null) {
            buf.position(start); // incomplete: un-read everything, try again when more bytes arrive
        }
        return v;
    }

    // ---- typed values -------------------------------------------------------------------

    private RespValue parseValue(ByteBuffer buf, int depth) throws ProtocolException {
        if (!buf.hasRemaining()) {
            return null;
        }
        byte type = buf.get();
        return switch (type) {
            case '+' -> parseSimpleString(buf);
            case '-' -> parseError(buf);
            case ':' -> parseInteger(buf);
            case '$' -> parseBulk(buf);
            case '*' -> parseArray(buf, depth);
            default -> throw new ProtocolException("invalid type byte '" + printable(type) + "'");
        };
    }

    private static RespValue parseSimpleString(ByteBuffer buf) throws ProtocolException {
        String line = readLine(buf, "too big simple string");
        return line == null ? null : new SimpleString(singleLine(line));
    }

    private static RespValue parseError(ByteBuffer buf) throws ProtocolException {
        String line = readLine(buf, "too big error string");
        return line == null ? null : new ErrorReply(singleLine(line));
    }

    private static RespValue parseInteger(ByteBuffer buf) throws ProtocolException {
        String line = readLine(buf, "too big integer");
        return line == null ? null : new IntegerReply(parseLong(line, "invalid integer"));
    }

    private RespValue parseBulk(ByteBuffer buf) throws ProtocolException {
        String line = readLine(buf, "too big bulk count string");
        if (line == null) {
            return null;
        }
        long len = parseLong(line, "invalid bulk length");
        if (len == -1) {
            return RespValue.NULL_BULK;
        }
        if (len < 0 || len > maxBulkBytes) {
            throw new ProtocolException("invalid bulk length"); // checked BEFORE any allocation
        }
        int n = (int) len;
        if (buf.remaining() < (long) n + 2) {
            return null; // data (plus its CRLF) not fully here yet
        }
        byte[] data = new byte[n];
        buf.get(data);
        if (buf.get() != '\r' || buf.get() != '\n') {
            throw new ProtocolException("expected CRLF after bulk string");
        }
        return new BulkString(data);
    }

    private RespValue parseArray(ByteBuffer buf, int depth) throws ProtocolException {
        if (depth >= MAX_DEPTH) {
            throw new ProtocolException("nesting too deep");
        }
        String line = readLine(buf, "too big mbulk count string");
        if (line == null) {
            return null;
        }
        long count = parseLong(line, "invalid multibulk length");
        if (count == -1) {
            return RespValue.NULL_ARRAY;
        }
        if (count < 0 || count > MAX_ARRAY_LENGTH) {
            throw new ProtocolException("invalid multibulk length");
        }
        // Don't trust count for capacity either: "*1000000" with no items would cost 4 MB up front.
        List<RespValue> items = new ArrayList<>((int) Math.min(count, 16));
        for (long i = 0; i < count; i++) {
            RespValue item = parseValue(buf, depth + 1);
            if (item == null) {
                return null;
            }
            items.add(item);
        }
        return new RespArray(items);
    }

    // ---- inline commands ("PING hello\r\n", what you get from telnet / nc) ----------------

    private static RespValue parseInline(ByteBuffer buf) throws ProtocolException {
        int from = buf.position();
        int nl = indexOf(buf, from, (byte) '\n');
        if (nl < 0) {
            if (buf.limit() - from > MAX_LINE_BYTES) {
                throw new ProtocolException("too big inline request");
            }
            return null;
        }
        // Accept "\r\n" and a bare "\n", like Redis does for inline commands.
        int end = (nl > from && buf.get(nl - 1) == '\r') ? nl - 1 : nl;
        if (end - from > MAX_LINE_BYTES) {
            throw new ProtocolException("too big inline request");
        }
        List<RespValue> args = new ArrayList<>();
        int i = from;
        while (i < end) {
            while (i < end && isSpace(buf.get(i))) {
                i++;
            }
            int wordStart = i;
            while (i < end && !isSpace(buf.get(i))) {
                i++;
            }
            if (i > wordStart) {
                byte[] word = new byte[i - wordStart];
                buf.get(wordStart, word); // absolute get: does not move position
                args.add(new BulkString(word));
            }
        }
        buf.position(nl + 1);
        return new RespArray(args); // a blank line gives an empty array; the server ignores it
    }

    // ---- helpers --------------------------------------------------------------------------

    /**
     * Reads up to the next CRLF and moves past it. Returns null if no CRLF yet.
     * Throws if the line is already longer than any legal line could be, so a client
     * that never sends CRLF cannot make us buffer forever.
     */
    private static String readLine(ByteBuffer buf, String tooBigDetail) throws ProtocolException {
        int from = buf.position();
        int cr = indexOfCrlf(buf, from);
        if (cr < 0) {
            if (buf.limit() - from > MAX_LINE_BYTES) {
                throw new ProtocolException(tooBigDetail);
            }
            return null;
        }
        if (cr - from > MAX_LINE_BYTES) {
            throw new ProtocolException(tooBigDetail);
        }
        byte[] bytes = new byte[cr - from];
        buf.get(bytes);
        buf.position(cr + 2);
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static int indexOfCrlf(ByteBuffer buf, int from) {
        for (int i = from; i + 1 < buf.limit(); i++) {
            if (buf.get(i) == '\r' && buf.get(i + 1) == '\n') {
                return i;
            }
        }
        return -1;
    }

    private static int indexOf(ByteBuffer buf, int from, byte b) {
        for (int i = from; i < buf.limit(); i++) {
            if (buf.get(i) == b) {
                return i;
            }
        }
        return -1;
    }

    private static long parseLong(String s, String errorDetail) throws ProtocolException {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new ProtocolException(errorDetail);
        }
    }

    /** "+a\rb\r\n" reaches here as "a\rb"; a lone CR/LF is not legal in a simple string. */
    private static String singleLine(String s) throws ProtocolException {
        if (s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0) {
            throw new ProtocolException("unexpected CR or LF in line");
        }
        return s;
    }

    private static boolean isTypeByte(byte b) {
        return b == '+' || b == '-' || b == ':' || b == '$' || b == '*';
    }

    private static boolean isSpace(byte b) {
        return b == ' ' || b == '\t';
    }

    /** Never echo a raw control byte into an error reply: "\r\n" there would forge a second reply. */
    private static String printable(byte b) {
        int u = b & 0xff;
        return (u >= 0x20 && u < 0x7f) ? String.valueOf((char) u) : String.format("\\x%02x", u);
    }
}
