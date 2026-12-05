package dev.kivo.command;

import static dev.kivo.command.Harness.bulk;
import static org.assertj.core.api.Assertions.assertThat;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import org.junit.jupiter.api.Test;

class ExpiryCommandsTest {
    private final Harness h = new Harness();

    @Test void setEx() {
        h.run("SET", "k", "v", "EX", "10");
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(10));
        h.clock.advance(9_999);
        assertThat(h.run("GET", "k")).isEqualTo(bulk("v"));
        h.clock.advance(1);
        assertThat(h.run("GET", "k")).isEqualTo(RespValue.NULL_BULK);
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(-2));
    }

    @Test void setPx() {
        h.run("SET", "k", "v", "PX", "1500");
        assertThat(h.run("PTTL", "k")).isEqualTo(new IntegerReply(1500));
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(2)); // 1.5 s rounds to 2, like Redis
    }

    @Test void setExatPxat() {
        h.run("SET", "a", "v", "PXAT", Long.toString(h.clock.nowMs() + 300));
        assertThat(h.run("PTTL", "a")).isEqualTo(new IntegerReply(300));
        h.run("SET", "b", "v", "EXAT", Long.toString(h.clock.nowMs() / 1000 + 5));
        assertThat(h.run("TTL", "b")).isEqualTo(new IntegerReply(5));
    }

    @Test void setNx() {
        assertThat(h.run("SET", "k", "v", "NX")).isEqualTo(RespValue.OK);
        assertThat(h.run("SET", "k", "w", "NX")).isEqualTo(RespValue.NULL_BULK);
        assertThat(h.run("GET", "k")).isEqualTo(bulk("v"));
    }

    @Test void setXx() {
        assertThat(h.run("SET", "k", "v", "XX")).isEqualTo(RespValue.NULL_BULK);
        h.run("SET", "k", "v");
        assertThat(h.run("SET", "k", "w", "XX")).isEqualTo(RespValue.OK);
        assertThat(h.run("GET", "k")).isEqualTo(bulk("w"));
    }

    @Test void setGetAndKeepTtl() {
        h.run("SET", "k", "v", "EX", "100");
        assertThat(h.run("SET", "k", "w", "GET", "KEEPTTL")).isEqualTo(bulk("v"));
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(100));
    }

    @Test void setOverwritesTtl() {
        h.run("SET", "k", "v", "EX", "10");
        h.run("SET", "k", "w");
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(-1));
    }

    @Test void ttlMissing() {
        assertThat(h.run("TTL", "nope")).isEqualTo(new IntegerReply(-2));
        assertThat(h.run("PTTL", "nope")).isEqualTo(new IntegerReply(-2));
    }

    @Test void expireAndPersist() {
        h.run("SET", "k", "v");
        assertThat(h.run("EXPIRE", "k", "5")).isEqualTo(new IntegerReply(1));
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(5));
        assertThat(h.run("PERSIST", "k")).isEqualTo(new IntegerReply(1));
        assertThat(h.run("PERSIST", "k")).isEqualTo(new IntegerReply(0));
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(-1));
        assertThat(h.run("EXPIRE", "missing", "5")).isEqualTo(new IntegerReply(0));
    }

    @Test void pexpireAndAbsolute() {
        h.run("SET", "k", "v");
        h.run("PEXPIRE", "k", "250");
        assertThat(h.run("PTTL", "k")).isEqualTo(new IntegerReply(250));
        h.run("PEXPIREAT", "k", Long.toString(h.clock.nowMs() + 400));
        assertThat(h.run("PTTL", "k")).isEqualTo(new IntegerReply(400));
        h.run("EXPIREAT", "k", Long.toString(h.clock.nowMs() / 1000 + 7));
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(7));
    }

    @Test void expireInThePastDeletes() {
        h.run("SET", "k", "v");
        assertThat(h.run("EXPIRE", "k", "-1")).isEqualTo(new IntegerReply(1));
        assertThat(h.run("EXISTS", "k")).isEqualTo(new IntegerReply(0));
    }

    @Test void expireOptions() {
        h.run("SET", "k", "v");
        assertThat(h.run("EXPIRE", "k", "10", "XX")).isEqualTo(new IntegerReply(0));
        assertThat(h.run("EXPIRE", "k", "10", "NX")).isEqualTo(new IntegerReply(1));
        assertThat(h.run("EXPIRE", "k", "5", "GT")).isEqualTo(new IntegerReply(0));
        assertThat(h.run("EXPIRE", "k", "50", "GT")).isEqualTo(new IntegerReply(1));
        assertThat(h.run("EXPIRE", "k", "20", "LT")).isEqualTo(new IntegerReply(1));
        assertThat(h.run("TTL", "k")).isEqualTo(new IntegerReply(20));
    }

    @Test void badExpiry() {
        h.run("SET", "k", "old");
        assertThat(h.run("SET", "k", "v", "EX", "0")).isEqualTo(new ErrorReply("ERR invalid expire time in 'set' command"));
        assertThat(h.run("SET", "k", "v", "EX", "-5")).isEqualTo(new ErrorReply("ERR invalid expire time in 'set' command"));
        assertThat(h.run("SET", "k", "v", "EX", "abc")).isEqualTo(new ErrorReply("ERR value is not an integer or out of range"));
        assertThat(h.run("SET", "k", "v", "EX", "99999999999999999")).isEqualTo(new ErrorReply("ERR invalid expire time in 'set' command"));
        assertThat(h.run("SET", "k", "v", "EX", "10", "PX", "5")).isEqualTo(new ErrorReply("ERR syntax error"));
        assertThat(h.run("SET", "k", "v", "NX", "XX")).isEqualTo(new ErrorReply("ERR syntax error"));
        assertThat(h.run("GET", "k")).isEqualTo(bulk("old"));
    }

    @Test void incrKeepsTtl() {
        h.run("SET", "n", "1", "EX", "100");
        h.run("INCR", "n");
        assertThat(h.run("TTL", "n")).isEqualTo(new IntegerReply(100));
    }

    @Test void activeExpiryRemovesWithoutReads() {
        for (int i = 0; i < 1000; i++) {
            h.run("SET", "k" + i, "v", "EX", "1");
        }
        for (int i = 0; i < 1000; i++) {
            h.run("SET", "live" + i, "v");
        }
        h.clock.advance(2_000);
        assertThat(h.db.size()).isEqualTo(2000);
        while (h.db.activeExpire(100) > 0) {
            // keep sweeping
        }
        assertThat(h.db.size()).isEqualTo(1000);
        assertThat(h.run("DBSIZE")).isEqualTo(new IntegerReply(1000));
    }

    @Test void activeExpiryCreatesNoHistoryEntry() {
        h.run("SET", "k", "v", "EX", "1");
        long lsn = h.db.current().lsn();
        h.clock.advance(2_000);
        assertThat(h.db.activeExpire(100)).isEqualTo(1);
        assertThat(h.db.current().lsn()).isEqualTo(lsn);
    }
}
