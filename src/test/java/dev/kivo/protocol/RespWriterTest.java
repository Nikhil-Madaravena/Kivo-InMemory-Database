package dev.kivo.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class RespWriterTest {

    private static String bytes(RespValue v) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RespWriter.write(v, out);
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    @Test void simpleString() { assertThat(bytes(new SimpleString("OK"))).isEqualTo("+OK\r\n"); }
    @Test void error()        { assertThat(bytes(new ErrorReply("ERR boom"))).isEqualTo("-ERR boom\r\n"); }
    @Test void integer()      { assertThat(bytes(new IntegerReply(-42))).isEqualTo(":-42\r\n"); }
    @Test void bulk()         { assertThat(bytes(new BulkString("nik".getBytes()))).isEqualTo("$3\r\nnik\r\n"); }
    @Test void emptyBulk()    { assertThat(bytes(new BulkString(new byte[0]))).isEqualTo("$0\r\n\r\n"); }
    @Test void nullBulk()     { assertThat(bytes(RespValue.NULL_BULK)).isEqualTo("$-1\r\n"); }
    @Test void nullArray()    { assertThat(bytes(RespValue.NULL_ARRAY)).isEqualTo("*-1\r\n"); }
    @Test void array()        { assertThat(bytes(new RespArray(List.of(new IntegerReply(1), new BulkString("a".getBytes())))))
                                  .isEqualTo("*2\r\n:1\r\n$1\r\na\r\n"); }

    @Test void bulkIsBinarySafe() {
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) all[i] = (byte) i;
        String out = bytes(new BulkString(all));
        assertThat(out).startsWith("$256\r\n").endsWith("\r\n").hasSize(6 + 256 + 2);
    }

    @Test void writeThenParseRoundTrips() throws Exception {
        RespValue v = new RespArray(List.of(
                new SimpleString("OK"), new ErrorReply("ERR x"), new IntegerReply(Long.MIN_VALUE),
                new BulkString("a\r\nb".getBytes()), RespValue.NULL_BULK, RespValue.NULL_ARRAY,
                new RespArray(List.of())));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RespWriter.write(v, out);
        ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
        assertThat(new RespParser(1024).tryParse(buf)).isEqualTo(v);
        assertThat(buf.hasRemaining()).isFalse();
    }

    @Test void bulkEqualityComparesContents() {
        assertThat(new BulkString("hi".getBytes())).isEqualTo(new BulkString("hi".getBytes()));
        assertThat(new BulkString("hi".getBytes()).hashCode()).isEqualTo(Arrays.hashCode("hi".getBytes()));
        assertThat(new BulkString("hi".getBytes())).isNotEqualTo(RespValue.NULL_BULK);
    }
}
