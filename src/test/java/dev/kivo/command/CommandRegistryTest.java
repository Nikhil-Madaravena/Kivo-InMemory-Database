package dev.kivo.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.kivo.protocol.ProtocolException;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import dev.kivo.store.HashMapKeyspace;
import dev.kivo.store.Keyspace;
import dev.kivo.store.ManualClock;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class CommandRegistryTest {

    private final ManualClock clock = new ManualClock(1_000_000);
    private final Keyspace ks = new HashMapKeyspace(clock);
    private final CommandRegistry registry = CommandRegistry.defaults();

    private static BulkString bulk(String s) {
        return new BulkString(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private RespValue run(String... words) throws ProtocolException {
        List<RespValue> items = Arrays.stream(words).map(w -> (RespValue) bulk(w)).toList();
        return registry.dispatch(new RespArray(items), ks);
    }

    // ---- from the plan ----
    @Test void pong()            throws Exception { assertThat(run("PING")).isEqualTo(new SimpleString("PONG")); }
    @Test void echo()            throws Exception { assertThat(run("ECHO", "hi")).isEqualTo(bulk("hi")); }
    @Test void caseInsensitive() throws Exception { assertThat(run("ping")).isEqualTo(new SimpleString("PONG")); }
    @Test void setThenGet()      throws Exception { run("SET", "k", "v"); assertThat(run("GET", "k")).isEqualTo(bulk("v")); }
    @Test void getMissing()      throws Exception { assertThat(run("GET", "nope")).isEqualTo(RespValue.NULL_BULK); }
    @Test void delCountsRemoved()throws Exception { run("SET", "a", "1"); assertThat(run("DEL", "a", "b")).isEqualTo(new IntegerReply(1)); }
    @Test void existsCounts()    throws Exception { run("SET", "a", "1"); assertThat(run("EXISTS", "a", "a", "b")).isEqualTo(new IntegerReply(2)); }
    @Test void incrFromMissing() throws Exception { assertThat(run("INCR", "n")).isEqualTo(new IntegerReply(1)); }
    @Test void incrNotInteger()  throws Exception { run("SET", "n", "x"); assertThat(run("INCR", "n")).isEqualTo(new ErrorReply("ERR value is not an integer or out of range")); }
    @Test void incrOverflow()    throws Exception { run("SET", "n", "9223372036854775807"); assertThat(run("INCR", "n")).isEqualTo(new ErrorReply("ERR increment or decrement would overflow")); }
    @Test void unknownCommand()  throws Exception { assertThat(run("FOO", "a")).isEqualTo(new ErrorReply("ERR unknown command 'FOO', with args beginning with: 'a' ")); }
    @Test void wrongArity()      throws Exception { assertThat(run("GET")).isEqualTo(new ErrorReply("ERR wrong number of arguments for 'get' command")); }
    @Test void commandStub()     throws Exception { assertThat(run("COMMAND", "DOCS")).isEqualTo(new RespArray(List.of())); }

    // ---- extra edge cases ----
    @Test void pingWithMessage() throws Exception { assertThat(run("PING", "yo")).isEqualTo(bulk("yo")); }
    @Test void pingTooManyArgs() throws Exception { assertThat(run("PING", "a", "b")).isEqualTo(new ErrorReply("ERR wrong number of arguments for 'ping' command")); }
    @Test void arityErrorIsLowercase() throws Exception { assertThat(run("ECHO")).isEqualTo(new ErrorReply("ERR wrong number of arguments for 'echo' command")); }
    @Test void unknownCommandNoArgs()  throws Exception { assertThat(run("FOO")).isEqualTo(new ErrorReply("ERR unknown command 'FOO', with args beginning with: ")); }

    @Test void unknownCommandStripsCrlf() throws Exception {
        assertThat(run("FO\r\nO")).isEqualTo(new ErrorReply("ERR unknown command 'FO  O', with args beginning with: "));
    }

    @Test void unknownCommandTruncatesLongArgs() throws Exception {
        ErrorReply e = (ErrorReply) run("FOO", "x".repeat(500), "y");
        assertThat(e.message()).endsWith("'" + "x".repeat(128) + "' ").doesNotContain("y");
    }

    @Test void delSameKeyTwiceCountsOnce() throws Exception {
        run("SET", "a", "1");
        assertThat(run("DEL", "a", "a")).isEqualTo(new IntegerReply(1));
    }

    @Test void setOverwrites() throws Exception {
        run("SET", "k", "v");
        assertThat(run("SET", "k", "w")).isEqualTo(RespValue.OK);
        assertThat(run("GET", "k")).isEqualTo(bulk("w"));
    }

    @Test void setUnknownOptionIsSyntaxError() throws Exception {
        assertThat(run("SET", "k", "v", "BOGUS")).isEqualTo(new ErrorReply("ERR syntax error"));
        assertThat(run("GET", "k")).isEqualTo(RespValue.NULL_BULK);
    }

    @Test void incrSequenceAndNegative() throws Exception {
        run("SET", "n", "-2");
        assertThat(run("INCR", "n")).isEqualTo(new IntegerReply(-1));
        assertThat(run("INCR", "n")).isEqualTo(new IntegerReply(0));
        assertThat(run("GET", "n")).isEqualTo(bulk("0"));
    }

    @Test void incrIsStrictLikeRedis() throws Exception {
        for (String bad : List.of("007", "+5", " 5", "5 ", "-0", "", "-", "1.5", "99999999999999999999")) {
            run("SET", "n", bad);
            assertThat(run("INCR", "n")).as("value '%s'", bad)
                    .isEqualTo(new ErrorReply("ERR value is not an integer or out of range"));
        }
    }

    @Test void incrKeepsTtl() throws Exception {
        ks.set("n", "5".getBytes(), clock.nowMs() + 1000);
        run("INCR", "n");
        assertThat(ks.expiresAt("n")).isEqualTo(clock.nowMs() + 1000);
    }

    @Test void worksUnderTurkishLocale() throws Exception {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertThat(run("INCR", "n")).isEqualTo(new IntegerReply(1));
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test void nonBulkArgumentIsProtocolError() {
        RespArray req = new RespArray(List.of(bulk("GET"), new IntegerReply(1)));
        assertThatThrownBy(() -> registry.dispatch(req, ks))
                .isInstanceOf(ProtocolException.class)
                .hasMessage("Protocol error: expected '$', got ':'");
    }

    @Test void duplicateRegistrationRejected() {
        assertThatThrownBy(() -> registry.register("GET", 2, (a, k) -> RespValue.OK))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
