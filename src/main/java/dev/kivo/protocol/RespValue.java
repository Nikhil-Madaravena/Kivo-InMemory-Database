package dev.kivo.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * One RESP2 value. There are exactly five kinds on the wire, so there are exactly
 * five implementations, and {@code sealed} lets the compiler hold us to that.
 *
 * <pre>
 *   +OK\r\n                 SimpleString   short text, no CR/LF allowed
 *   -ERR boom\r\n           ErrorReply     like SimpleString, but means "failed"
 *   :42\r\n                 IntegerReply   signed 64-bit
 *   $3\r\nnik\r\n           BulkString     length-prefixed bytes (binary safe); $-1 = null
 *   *2\r\n...\r\n           RespArray      count, then that many values; *-1 = null
 * </pre>
 */
public sealed interface RespValue
        permits RespValue.SimpleString, RespValue.ErrorReply, RespValue.IntegerReply,
                RespValue.BulkString, RespValue.RespArray {

    /** {@code +OK\r\n} — the most common reply, so share one instance. */
    SimpleString OK = new SimpleString("OK");

    /** {@code $-1\r\n} — what GET returns for a missing key ("(nil)" in redis-cli). */
    BulkString NULL_BULK = new BulkString(null);

    /** {@code *-1\r\n} — the null array. */
    RespArray NULL_ARRAY = new RespArray(null);

    /** Simple string: a single line of text. Must not contain CR or LF. */
    record SimpleString(String value) implements RespValue {
        public SimpleString {
            requireSingleLine(value, "SimpleString");
        }
    }

    /** Error reply. The message starts with an error code, e.g. "ERR ..." or "WRONGTYPE ...". */
    record ErrorReply(String message) implements RespValue {
        public ErrorReply {
            requireSingleLine(message, "ErrorReply");
        }
    }

    /** Integer reply, e.g. the result of INCR, DEL or TTL. */
    record IntegerReply(long value) implements RespValue {}

    /**
     * Bulk string: raw bytes with a length prefix, so it may contain anything,
     * including "\r\n". {@code value == null} is the null bulk string ({@code $-1}).
     *
     * <p>Records compare array fields by reference, so equals/hashCode/toString are
     * overridden to compare and print the contents.
     */
    record BulkString(byte[] value) implements RespValue {
        public boolean isNull() {
            return value == null;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof BulkString other && Arrays.equals(value, other.value);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(value);
        }

        @Override
        public String toString() {
            return value == null
                    ? "BulkString[null]"
                    : "BulkString[" + new String(value, StandardCharsets.ISO_8859_1) + "]";
        }
    }

    /**
     * Array of values. Every client command arrives as an array of bulk strings.
     * {@code items == null} is the null array ({@code *-1}).
     */
    record RespArray(List<RespValue> items) implements RespValue {
        public RespArray {
            // Immutable copy so nobody can change a value after it is built.
            // (List.copyOf rejects null elements, which is what we want too.)
            items = items == null ? null : List.copyOf(items);
        }

        public boolean isNull() {
            return items == null;
        }
    }

    private static void requireSingleLine(String s, String kind) {
        if (s == null) {
            throw new IllegalArgumentException(kind + " must not be null");
        }
        if (s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0) {
            throw new IllegalArgumentException(kind + " must not contain CR or LF: " + s);
        }
    }
}
