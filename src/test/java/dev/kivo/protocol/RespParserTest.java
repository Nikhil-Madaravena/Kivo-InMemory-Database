package dev.kivo.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class RespParserTest {

    private static final int MAX_BULK = 64 * 1024 * 1024;
    private static final String SET_CMD = "*3\r\n$3\r\nSET\r\n$4\r\nname\r\n$3\r\nnik\r\n";

    private final RespParser parser = new RespParser(MAX_BULK);

    private static ByteBuffer buf(String s) {
        return ByteBuffer.wrap(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static BulkString bulk(String s) {
        return new BulkString(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static RespArray cmd(String... words) {
        return new RespArray(Arrays.stream(words).map(RespParserTest::bulk).map(b -> (RespValue) b).toList());
    }

    @Test void parsesCommandArray() throws Exception {
        ByteBuffer b = buf(SET_CMD);
        assertThat(parser.tryParse(b)).isEqualTo(cmd("SET", "name", "nik"));
        assertThat(b.position()).isEqualTo(b.limit());
    }

    @Test void returnsNullWhenIncomplete() throws Exception {
        ByteBuffer b = buf("*3\r\n$3\r\nSE");
        assertThat(parser.tryParse(b)).isNull();
        assertThat(b.position()).isZero();
    }

    @Test void emptyBufferReturnsNull() throws Exception {
        assertThat(parser.tryParse(buf(""))).isNull();
    }

    /** Simulates TCP delivering the command in two reads, split at every possible byte. */
    @Test void everySplitPointWorks() throws Exception {
        byte[] all = SET_CMD.getBytes(StandardCharsets.ISO_8859_1);
        for (int split = 1; split < all.length; split++) {
            ByteBuffer b = ByteBuffer.allocate(all.length);
            b.put(all, 0, split).flip();                       // first read arrives
            assertThat(parser.tryParse(b)).as("split at %d", split).isNull();
            assertThat(b.position()).as("split at %d", split).isZero();

            b.compact().put(all, split, all.length - split).flip(); // second read appended
            assertThat(parser.tryParse(b)).as("split at %d", split).isEqualTo(cmd("SET", "name", "nik"));
            assertThat(b.hasRemaining()).isFalse();
        }
    }

    @Test void twoCommandsInOneBuffer() throws Exception {
        ByteBuffer b = buf("*1\r\n$4\r\nPING\r\n*1\r\n$4\r\nPING\r\n");
        assertThat(parser.tryParse(b)).isEqualTo(cmd("PING"));
        assertThat(parser.tryParse(b)).isEqualTo(cmd("PING"));
        assertThat(parser.tryParse(b)).isNull();
    }

    @Test void oneAndAHalfCommands() throws Exception {
        ByteBuffer b = buf("*1\r\n$4\r\nPING\r\n*1\r\n$4\r\nPI");
        assertThat(parser.tryParse(b)).isEqualTo(cmd("PING"));
        int afterFirst = b.position();
        assertThat(parser.tryParse(b)).isNull();
        assertThat(b.position()).isEqualTo(afterFirst);
    }

    @Test void bulkMayContainCrlf() throws Exception {
        assertThat(parser.tryParse(buf("*1\r\n$4\r\na\r\nb\r\n"))).isEqualTo(new RespArray(List.of(bulk("a\r\nb"))));
    }

    @Test void emptyBulk() throws Exception {
        assertThat(parser.tryParse(buf("$0\r\n\r\n"))).isEqualTo(bulk(""));
    }

    @Test void nullBulk() throws Exception {
        assertThat(parser.tryParse(buf("$-1\r\n"))).isEqualTo(RespValue.NULL_BULK);
    }

    @Test void nullArray() throws Exception {
        assertThat(parser.tryParse(buf("*-1\r\n"))).isEqualTo(RespValue.NULL_ARRAY);
    }

    @Test void simpleErrorAndInteger() throws Exception {
        ByteBuffer b = buf("+OK\r\n-ERR boom\r\n:-42\r\n");
        assertThat(parser.tryParse(b)).isEqualTo(new SimpleString("OK"));
        assertThat(parser.tryParse(b)).isEqualTo(new ErrorReply("ERR boom"));
        assertThat(parser.tryParse(b)).isEqualTo(new IntegerReply(-42));
    }

    @Test void inlineCommand() throws Exception {
        assertThat(parser.tryParse(buf("PING hello\r\n"))).isEqualTo(cmd("PING", "hello"));
    }

    @Test void inlineCommandBareLfAndExtraSpaces() throws Exception {
        assertThat(parser.tryParse(buf("  SET   k\tv \n"))).isEqualTo(cmd("SET", "k", "v"));
    }

    @Test void inlineIncomplete() throws Exception {
        ByteBuffer b = buf("PING hel");
        assertThat(parser.tryParse(b)).isNull();
        assertThat(b.position()).isZero();
    }

    @Test void blankInlineLineIsEmptyArray() throws Exception {
        assertThat(parser.tryParse(buf("\r\n"))).isEqualTo(new RespArray(List.of()));
    }

    @Test void rejectsHugeBulkLength() {
        assertThatThrownBy(() -> parser.tryParse(buf("*1\r\n$99999999999\r\n")))
                .isInstanceOf(ProtocolException.class)
                .hasMessage("Protocol error: invalid bulk length");
    }

    @Test void rejectsNegativeBulkLength() {
        assertThatThrownBy(() -> parser.tryParse(buf("$-2\r\n")))
                .hasMessage("Protocol error: invalid bulk length");
    }

    @Test void rejectsNonNumericBulkLength() {
        assertThatThrownBy(() -> parser.tryParse(buf("$abc\r\n")))
                .hasMessage("Protocol error: invalid bulk length");
    }

    @Test void respectsConfiguredBulkLimit() {
        assertThatThrownBy(() -> new RespParser(4).tryParse(buf("$5\r\nhello\r\n")))
                .hasMessage("Protocol error: invalid bulk length");
    }

    @Test void rejectsHugeArrayLength() {
        assertThatThrownBy(() -> parser.tryParse(buf("*99999999\r\n")))
                .isInstanceOf(ProtocolException.class)
                .hasMessage("Protocol error: invalid multibulk length");
    }

    @Test void rejectsBadTypeByte() {
        assertThatThrownBy(() -> parser.tryParse(buf("*1\r\n!x\r\n")))
                .isInstanceOf(ProtocolException.class)
                .hasMessage("Protocol error: invalid type byte '!'");
    }

    @Test void badTypeByteIsEscapedInMessage() {
        assertThatThrownBy(() -> parser.tryParse(buf("*1\r\n\r\n")))
                .hasMessage("Protocol error: invalid type byte '\\x0d'");
    }

    @Test void rejectsMissingCrlfAfterBulk() {
        assertThatThrownBy(() -> parser.tryParse(buf("$3\r\nnikXY")))
                .hasMessage("Protocol error: expected CRLF after bulk string");
    }

    @Test void rejectsEndlessLineWithoutCrlf() {
        String noNewline = "x".repeat(RespParser.MAX_LINE_BYTES + 1);
        assertThatThrownBy(() -> parser.tryParse(buf(noNewline)))
                .hasMessage("Protocol error: too big inline request");
        assertThatThrownBy(() -> parser.tryParse(buf("*" + "1".repeat(RespParser.MAX_LINE_BYTES + 1))))
                .hasMessage("Protocol error: too big mbulk count string");
    }

    @Test void rejectsDeepNesting() {
        String deep = "*1\r\n".repeat(RespParser.MAX_DEPTH + 1);
        assertThatThrownBy(() -> parser.tryParse(buf(deep)))
                .hasMessage("Protocol error: nesting too deep");
    }

    @Test void protocolErrorBecomesRedisReply() {
        assertThat(new ProtocolException("invalid bulk length").toErrorReply())
                .isEqualTo(new ErrorReply("ERR Protocol error: invalid bulk length"));
    }
}
