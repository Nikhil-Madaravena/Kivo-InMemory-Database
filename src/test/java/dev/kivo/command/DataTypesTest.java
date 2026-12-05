package dev.kivo.command;

import static dev.kivo.command.Harness.bulk;
import static dev.kivo.command.Harness.bulks;
import static org.assertj.core.api.Assertions.assertThat;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DataTypesTest {
    private static final ErrorReply WRONGTYPE =
            new ErrorReply("WRONGTYPE Operation against a key holding the wrong kind of value");

    private final Harness h = new Harness();

    private static IntegerReply i(long v) {
        return new IntegerReply(v);
    }

    private static Set<RespValue> asSet(RespValue v) {
        return new HashSet<>(((RespArray) v).items());
    }

    // ---- strings ----
    @Test void stringExtras() {
        assertThat(h.run("APPEND", "s", "ab")).isEqualTo(i(2));
        assertThat(h.run("APPEND", "s", "cd")).isEqualTo(i(4));
        assertThat(h.run("STRLEN", "s")).isEqualTo(i(4));
        assertThat(h.run("INCRBY", "n", "10")).isEqualTo(i(10));
        assertThat(h.run("DECRBY", "n", "3")).isEqualTo(i(7));
        assertThat(h.run("DECR", "n")).isEqualTo(i(6));
        assertThat(h.run("MSET", "a", "1", "b", "2")).isEqualTo(RespValue.OK);
        assertThat(h.run("MGET", "a", "nope", "b")).isEqualTo(new RespArray(List.of(bulk("1"), RespValue.NULL_BULK, bulk("2"))));
        assertThat(h.run("MSET", "a")).isEqualTo(new ErrorReply("ERR wrong number of arguments for 'mset' command"));
        assertThat(h.run("GETDEL", "a")).isEqualTo(bulk("1"));
        assertThat(h.run("EXISTS", "a")).isEqualTo(i(0));
    }

    // ---- keys ----
    @Test void keysTypeFlush() {
        h.run("SET", "user:1", "a");
        h.run("SET", "user:2", "b");
        h.run("SET", "order:1", "c");
        h.run("LPUSH", "list", "x");
        assertThat(asSet(h.run("KEYS", "user:*"))).containsExactlyInAnyOrder(bulk("user:1"), bulk("user:2"));
        assertThat(asSet(h.run("KEYS", "*:[1]"))).containsExactlyInAnyOrder(bulk("user:1"), bulk("order:1"));
        assertThat(asSet(h.run("KEYS", "user:?"))).hasSize(2);
        assertThat(h.run("TYPE", "list")).isEqualTo(new SimpleString("list"));
        assertThat(h.run("TYPE", "user:1")).isEqualTo(new SimpleString("string"));
        assertThat(h.run("TYPE", "none")).isEqualTo(new SimpleString("none"));
        assertThat(h.run("DBSIZE")).isEqualTo(i(4));
        assertThat(h.run("FLUSHALL")).isEqualTo(RespValue.OK);
        assertThat(h.run("DBSIZE")).isEqualTo(i(0));
    }

    @Test void globMatching() {
        assertThat(Glob.matches("h?llo", "hello")).isTrue();
        assertThat(Glob.matches("h*llo", "heeeello")).isTrue();
        assertThat(Glob.matches("h[ae]llo", "hallo")).isTrue();
        assertThat(Glob.matches("h[^e]llo", "hello")).isFalse();
        assertThat(Glob.matches("h[a-b]llo", "hbllo")).isTrue();
        assertThat(Glob.matches("h\\*llo", "h*llo")).isTrue();
        assertThat(Glob.matches("h\\*llo", "hello")).isFalse();
        assertThat(Glob.matches("*", "")).isTrue();
    }

    // ---- hashes ----
    @Test void hashes() {
        assertThat(h.run("HSET", "u", "name", "nik", "age", "21")).isEqualTo(i(2));
        assertThat(h.run("HSET", "u", "age", "22")).isEqualTo(i(0));
        assertThat(h.run("HGET", "u", "age")).isEqualTo(bulk("22"));
        assertThat(h.run("HGET", "u", "nope")).isEqualTo(RespValue.NULL_BULK);
        assertThat(h.run("HLEN", "u")).isEqualTo(i(2));
        assertThat(h.run("HEXISTS", "u", "name")).isEqualTo(i(1));
        assertThat(asSet(h.run("HGETALL", "u"))).containsExactlyInAnyOrder(bulk("name"), bulk("nik"), bulk("age"), bulk("22"));
        assertThat(h.run("HMGET", "u", "name", "x")).isEqualTo(new RespArray(List.of(bulk("nik"), RespValue.NULL_BULK)));
        assertThat(h.run("HINCRBY", "u", "age", "3")).isEqualTo(i(25));
        assertThat(h.run("HINCRBY", "u", "name", "1")).isEqualTo(new ErrorReply("ERR hash value is not an integer"));
        assertThat(h.run("HSETNX", "u", "name", "x")).isEqualTo(i(0));
        assertThat(h.run("HDEL", "u", "name", "age", "nope")).isEqualTo(i(2));
        assertThat(h.run("EXISTS", "u")).isEqualTo(i(0)); // empty hash = no key
        assertThat(h.run("HSET", "u", "odd")).isEqualTo(new ErrorReply("ERR wrong number of arguments for 'hset' command"));
    }

    // ---- sets ----
    @Test void sets() {
        assertThat(h.run("SADD", "s", "a", "b", "a")).isEqualTo(i(2));
        assertThat(h.run("SCARD", "s")).isEqualTo(i(2));
        assertThat(h.run("SISMEMBER", "s", "a")).isEqualTo(i(1));
        assertThat(asSet(h.run("SMEMBERS", "s"))).containsExactlyInAnyOrder(bulk("a"), bulk("b"));
        assertThat(h.run("SREM", "s", "a", "zz")).isEqualTo(i(1));
        RespValue popped = h.run("SPOP", "s");
        assertThat(popped).isEqualTo(bulk("b"));
        assertThat(h.run("EXISTS", "s")).isEqualTo(i(0));
        assertThat(h.run("SPOP", "s")).isEqualTo(RespValue.NULL_BULK);
        h.run("SADD", "s", "1", "2", "3");
        assertThat(((RespArray) h.run("SPOP", "s", "2")).items()).hasSize(2);
        assertThat(h.run("SCARD", "s")).isEqualTo(i(1));
    }

    // ---- lists ----
    @Test void lists() {
        assertThat(h.run("RPUSH", "l", "a", "b", "c")).isEqualTo(i(3));
        assertThat(h.run("LPUSH", "l", "z")).isEqualTo(i(4));
        assertThat(h.run("LRANGE", "l", "0", "-1")).isEqualTo(bulks("z", "a", "b", "c"));
        assertThat(h.run("LRANGE", "l", "1", "2")).isEqualTo(bulks("a", "b"));
        assertThat(h.run("LRANGE", "l", "-2", "100")).isEqualTo(bulks("b", "c"));
        assertThat(h.run("LRANGE", "l", "5", "10")).isEqualTo(bulks());
        assertThat(h.run("LINDEX", "l", "-1")).isEqualTo(bulk("c"));
        assertThat(h.run("LINDEX", "l", "9")).isEqualTo(RespValue.NULL_BULK);
        assertThat(h.run("LSET", "l", "0", "Z")).isEqualTo(RespValue.OK);
        assertThat(h.run("LSET", "l", "9", "Z")).isEqualTo(new ErrorReply("ERR index out of range"));
        assertThat(h.run("LPOP", "l")).isEqualTo(bulk("Z"));
        assertThat(h.run("RPOP", "l")).isEqualTo(bulk("c"));
        assertThat(h.run("LLEN", "l")).isEqualTo(i(2));
        assertThat(h.run("LPOP", "l", "5")).isEqualTo(bulks("a", "b"));
        assertThat(h.run("EXISTS", "l")).isEqualTo(i(0));
        assertThat(h.run("LPOP", "l")).isEqualTo(RespValue.NULL_BULK);
        assertThat(h.run("LPOP", "l", "2")).isEqualTo(RespValue.NULL_ARRAY);
    }

    // ---- sorted sets ----
    @Test void sortedSets() {
        assertThat(h.run("ZADD", "z", "3", "c", "1", "a", "2", "b")).isEqualTo(i(3));
        assertThat(h.run("ZRANGE", "z", "0", "-1")).isEqualTo(bulks("a", "b", "c"));
        assertThat(h.run("ZRANGE", "z", "0", "0", "WITHSCORES")).isEqualTo(bulks("a", "1"));
        assertThat(h.run("ZSCORE", "z", "b")).isEqualTo(bulk("2"));
        assertThat(h.run("ZRANK", "z", "c")).isEqualTo(i(2));
        assertThat(h.run("ZRANK", "z", "nope")).isEqualTo(RespValue.NULL_BULK);
        assertThat(h.run("ZINCRBY", "z", "10", "a")).isEqualTo(bulk("11"));
        assertThat(h.run("ZRANGE", "z", "0", "-1")).isEqualTo(bulks("b", "c", "a"));
        assertThat(h.run("ZADD", "z", "2.5", "b")).isEqualTo(i(0));
        assertThat(h.run("ZSCORE", "z", "b")).isEqualTo(bulk("2.5"));
        assertThat(h.run("ZRANGEBYSCORE", "z", "2", "3")).isEqualTo(bulks("b", "c"));
        assertThat(h.run("ZRANGEBYSCORE", "z", "(2.5", "+inf", "WITHSCORES")).isEqualTo(bulks("c", "3", "a", "11"));
        assertThat(h.run("ZRANGEBYSCORE", "z", "-inf", "+inf", "LIMIT", "1", "1")).isEqualTo(bulks("c"));
        assertThat(h.run("ZADD", "z", "abc", "x")).isEqualTo(new ErrorReply("ERR value is not a valid float"));
        assertThat(h.run("ZADD", "z", "NX", "100", "a", "5", "new")).isEqualTo(i(1));
        assertThat(h.run("ZSCORE", "z", "a")).isEqualTo(bulk("11"));
        assertThat(h.run("ZADD", "z", "CH", "1", "a")).isEqualTo(i(1));
        assertThat(h.run("ZCARD", "z")).isEqualTo(i(4));
        assertThat(h.run("ZREM", "z", "a", "b", "c", "new")).isEqualTo(i(4));
        assertThat(h.run("EXISTS", "z")).isEqualTo(i(0));
    }

    @Test void sortedSetTiesOrderByMember() {
        h.run("ZADD", "z", "1", "b", "1", "a", "1", "c");
        assertThat(h.run("ZRANGE", "z", "0", "-1")).isEqualTo(bulks("a", "b", "c"));
    }

    // ---- WRONGTYPE ----
    @Test void wrongType() {
        h.run("LPUSH", "l", "x");
        h.run("SET", "s", "x");
        assertThat(h.run("GET", "l")).isEqualTo(WRONGTYPE);
        assertThat(h.run("INCR", "l")).isEqualTo(WRONGTYPE);
        assertThat(h.run("HSET", "s", "f", "v")).isEqualTo(WRONGTYPE);
        assertThat(h.run("SADD", "s", "m")).isEqualTo(WRONGTYPE);
        assertThat(h.run("LPUSH", "s", "m")).isEqualTo(WRONGTYPE);
        assertThat(h.run("ZADD", "s", "1", "m")).isEqualTo(WRONGTYPE);
        assertThat(h.run("SET", "l", "v", "GET")).isEqualTo(WRONGTYPE);
        assertThat(h.run("MGET", "l", "s")).isEqualTo(new RespArray(List.of(RespValue.NULL_BULK, bulk("x"))));
        assertThat(h.run("SET", "l", "plain")).isEqualTo(RespValue.OK); // SET replaces any type
        assertThat(h.run("GET", "l")).isEqualTo(bulk("plain"));
    }

    @Test void collectionsKeepTtl() {
        h.run("RPUSH", "l", "a");
        h.run("EXPIRE", "l", "100");
        h.run("RPUSH", "l", "b");
        assertThat(h.run("TTL", "l")).isEqualTo(i(100));
    }

    // ---- MULTI / EXEC ----
    @Test void transactionIsOneHistoryEntry() {
        long before = h.db.current().lsn();
        assertThat(h.run("MULTI")).isEqualTo(RespValue.OK);
        assertThat(h.run("SET", "a", "1")).isEqualTo(new SimpleString("QUEUED"));
        assertThat(h.run("INCR", "a")).isEqualTo(new SimpleString("QUEUED"));
        assertThat(h.run("GET", "a")).isEqualTo(new SimpleString("QUEUED"));
        assertThat(h.db.current().lsn()).isEqualTo(before);
        assertThat(h.run("EXEC")).isEqualTo(new RespArray(List.of(RespValue.OK, i(2), bulk("2"))));
        assertThat(h.db.current().lsn()).isEqualTo(before + 1);
    }

    @Test void transactionErrors() {
        assertThat(h.run("EXEC")).isEqualTo(new ErrorReply("ERR EXEC without MULTI"));
        assertThat(h.run("DISCARD")).isEqualTo(new ErrorReply("ERR DISCARD without MULTI"));
        h.run("MULTI");
        assertThat(h.run("MULTI")).isEqualTo(new ErrorReply("ERR MULTI calls can not be nested"));
        h.run("SET", "a", "1");
        assertThat(h.run("NOPE")).isInstanceOf(ErrorReply.class);
        assertThat(h.run("EXEC")).isEqualTo(new ErrorReply("EXECABORT Transaction discarded because of previous errors."));
        assertThat(h.run("GET", "a")).isEqualTo(RespValue.NULL_BULK);
        h.run("MULTI");
        h.run("SET", "a", "1");
        assertThat(h.run("DISCARD")).isEqualTo(RespValue.OK);
        assertThat(h.run("GET", "a")).isEqualTo(RespValue.NULL_BULK);
    }

    @Test void runtimeErrorInsideExecDoesNotAbortOthers() {
        h.run("SET", "s", "x");
        h.run("MULTI");
        h.run("INCR", "s");
        h.run("SET", "b", "1");
        RespArray r = (RespArray) h.run("EXEC");
        assertThat(r.items().get(0)).isInstanceOf(ErrorReply.class);
        assertThat(h.run("GET", "b")).isEqualTo(bulk("1"));
    }
}
