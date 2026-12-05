package dev.kivo.command;

import static dev.kivo.command.Harness.array;
import static dev.kivo.command.Harness.bulk;
import static dev.kivo.command.Harness.bulks;
import static org.assertj.core.api.Assertions.assertThat;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.HashMapKeyspace;
import dev.kivo.store.ManualClock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TimeTravelTest {
    private final Harness h = new Harness();

    private void tick(long ms) {
        h.clock.advance(ms);
    }

    @Test void atReadsThePast() {
        h.run("SET", "price", "100");
        tick(60_000);
        h.run("SET", "price", "120");
        tick(60_000);
        h.run("SET", "price", "90");
        assertThat(h.run("GET", "price")).isEqualTo(bulk("90"));
        assertThat(h.run("AT", "-1m", "GET", "price")).isEqualTo(bulk("120"));
        assertThat(h.run("AT", "-2m", "GET", "price")).isEqualTo(bulk("100"));
        assertThat(h.run("AT", "-90s", "GET", "price")).isEqualTo(bulk("100"));
        assertThat(h.run("AT", "@2", "GET", "price")).isEqualTo(bulk("120"));
        assertThat(h.run("AT", Long.toString(h.clock.nowMs() - 60_000), "GET", "price")).isEqualTo(bulk("120"));
    }

    @Test void atWorksForAnyReadCommand() {
        h.run("HSET", "u", "name", "nik");
        h.run("RPUSH", "q", "a", "b");
        tick(1000);
        h.run("HSET", "u", "name", "bob");
        h.run("DEL", "q");
        assertThat(h.run("AT", "-1s", "HGET", "u", "name")).isEqualTo(bulk("nik"));
        assertThat(h.run("AT", "-1s", "LRANGE", "q", "0", "-1")).isEqualTo(bulks("a", "b"));
        assertThat(h.run("AT", "-1s", "DBSIZE")).isEqualTo(new IntegerReply(2));
        assertThat(h.run("AT", "-1s", "EXISTS", "q")).isEqualTo(new IntegerReply(1));
        assertThat(h.run("EXISTS", "q")).isEqualTo(new IntegerReply(0));
    }

    @Test void atRespectsExpiryAtThatTime() {
        h.run("SET", "otp", "1234", "EX", "10");
        tick(5_000);
        h.run("SET", "other", "x"); // a later version, otp still inside it
        tick(10_000);
        assertThat(h.run("GET", "otp")).isEqualTo(RespValue.NULL_BULK);
        assertThat(h.run("AT", "-10s", "GET", "otp")).isEqualTo(bulk("1234"));
        assertThat(h.run("AT", "-10s", "TTL", "otp")).isEqualTo(new IntegerReply(5));
        assertThat(h.run("AT", "-4s", "GET", "otp")).isEqualTo(RespValue.NULL_BULK);
    }

    @Test void atRefusesWritesAndBadTimes() {
        h.run("SET", "k", "v");
        assertThat(h.run("AT", "-1s", "SET", "k", "x")).isEqualTo(new ErrorReply("ERR AT can only run read commands, not 'set'"));
        assertThat(h.run("AT", "-1s", "ROLLBACK", "-1s")).isInstanceOf(ErrorReply.class);
        assertThat(h.run("AT", "-1h", "GET", "k")).isInstanceOf(ErrorReply.class); // before the db existed
        assertThat(h.run("AT", "+5s", "GET", "k")).isInstanceOf(ErrorReply.class);
        assertThat(h.run("AT", "-5x", "GET", "k")).isInstanceOf(ErrorReply.class);
        assertThat(h.run("AT", "@999", "GET", "k")).isEqualTo(new ErrorReply("ERR version @999 is not in history"));
        assertThat(h.run("AT", "now", "FOO")).isInstanceOf(ErrorReply.class);
        assertThat(h.run("AT", "now")).isEqualTo(new ErrorReply("ERR wrong number of arguments for 'at' command"));
    }

    @Test void historyListsChanges() {
        h.run("SET", "price", "100");
        tick(1000);
        h.run("SET", "other", "x");
        h.run("SET", "price", "120");
        tick(1000);
        h.run("DEL", "price");
        RespArray hist = (RespArray) h.run("HISTORY", "price");
        assertThat(hist.items()).hasSize(3);
        assertThat(((RespArray) hist.items().get(0)).items().get(2)).isEqualTo(bulk("100"));
        assertThat(((RespArray) hist.items().get(1)).items().get(2)).isEqualTo(bulk("120"));
        assertThat(((RespArray) hist.items().get(2)).items().get(2)).isEqualTo(RespValue.NULL_BULK);
        assertThat(((RespArray) h.run("HISTORY", "price", "LIMIT", "1")).items()).hasSize(1);
        assertThat(h.run("HISTORY", "never")).isEqualTo(bulks());
    }

    @Test void rollbackWholeDatabase() {
        h.run("SET", "a", "1");
        h.run("HSET", "h", "f", "v");
        tick(10_000);
        h.run("FLUSHALL");
        assertThat(h.run("DBSIZE")).isEqualTo(new IntegerReply(0));
        assertThat(h.run("ROLLBACK", "-5s")).isEqualTo(RespValue.OK);
        assertThat(h.run("GET", "a")).isEqualTo(bulk("1"));
        assertThat(h.run("HGET", "h", "f")).isEqualTo(bulk("v"));
        // A rollback is itself a version, so it can be undone too.
        tick(1000);
        h.run("ROLLBACK", "@" + (h.db.current().lsn() - 1));
        assertThat(h.run("DBSIZE")).isEqualTo(new IntegerReply(0));
    }

    @Test void rollbackOneKey() {
        h.run("SET", "a", "old");
        h.run("SET", "b", "old");
        tick(10_000);
        h.run("SET", "a", "new");
        h.run("SET", "b", "new");
        assertThat(h.run("ROLLBACK", "KEY", "a", "-5s")).isEqualTo(RespValue.OK);
        assertThat(h.run("GET", "a")).isEqualTo(bulk("old"));
        assertThat(h.run("GET", "b")).isEqualTo(bulk("new"));
        tick(1);
        h.run("ROLLBACK", "KEY", "c", "-5s"); // did not exist then: deleted now
        assertThat(h.run("EXISTS", "c")).isEqualTo(new IntegerReply(0));
    }

    @Test void diffBetweenMoments() {
        h.run("SET", "keep", "1");
        h.run("SET", "change", "1");
        h.run("SET", "remove", "1");
        h.run("SET", "expire", "1", "EX", "5");
        tick(1000);
        long t1 = h.clock.nowMs();
        tick(1); // AT t means "after every write made at t", so change things one ms later
        h.run("SET", "change", "2");
        h.run("DEL", "remove");
        h.run("SET", "add", "1");
        tick(10_000);
        RespArray d = (RespArray) h.run("DIFF", Long.toString(t1), "now");
        Map<RespValue, RespValue> got = new HashMap<>();
        for (RespValue item : d.items()) {
            RespArray pair = (RespArray) item;
            got.put(pair.items().get(0), pair.items().get(1));
        }
        assertThat(got).containsOnly(
                Map.entry(bulk("change"), bulk("changed")),
                Map.entry(bulk("remove"), bulk("removed")),
                Map.entry(bulk("add"), bulk("added")),
                Map.entry(bulk("expire"), bulk("removed")));
    }

    @Test void retentionTrimsButKeepsBoundary() {
        h.run("SET", "k", "1");
        tick(60_000);
        h.run("SET", "k", "2");
        tick(60_000);
        h.run("SET", "k", "3");
        h.db.trimHistoryBefore(h.clock.nowMs() - 90_000);
        assertThat(h.run("AT", "-90s", "GET", "k")).isEqualTo(bulk("1"));
        assertThat(h.run("AT", "-150s", "GET", "k")).isInstanceOf(ErrorReply.class);
        h.db.trimHistoryBefore(h.clock.nowMs() - 30_000);
        assertThat(h.run("AT", "-30s", "GET", "k")).isEqualTo(bulk("2"));
        assertThat(h.run("AT", "-90s", "GET", "k")).isInstanceOf(ErrorReply.class);
    }

    @Test void readOnlyCommandsMakeNoVersions() {
        h.run("SET", "k", "v");
        long lsn = h.db.current().lsn();
        h.run("GET", "k");
        h.run("SET", "k", "v", "NX"); // condition fails: nothing changes
        h.run("DEL", "missing");
        assertThat(h.db.current().lsn()).isEqualTo(lsn);
    }

    /**
     * The design's oracle test: random commands, a full copy of the expected state after every
     * write (kept in a plain HashMap model), then AT reads at random past times must match.
     */
    @Test void timeTravelOracle() {
        Random rnd = new Random(2026);
        ManualClock refClock = new ManualClock(h.clock.nowMs());
        HashMapKeyspace model = new HashMapKeyspace(refClock);
        CommandRegistry registry = CommandRegistry.defaults();
        List<Long> times = new ArrayList<>();
        List<Map<String, RespValue>> snapshots = new ArrayList<>();
        String[] keys = {"a", "b", "c", "d", "e"};

        for (int step = 0; step < 400; step++) {
            long dt = 1 + rnd.nextInt(2000);
            h.clock.advance(dt);
            refClock.advance(dt);
            String k = keys[rnd.nextInt(keys.length)];
            String[] cmd = switch (rnd.nextInt(6)) {
                case 0 -> new String[] {"SET", k, "v" + step};
                case 1 -> new String[] {"SET", k, "v" + step, "PX", Integer.toString(1 + rnd.nextInt(5000))};
                case 2 -> new String[] {"DEL", k};
                case 3 -> new String[] {"INCR", "n" + k};
                case 4 -> new String[] {"RPUSH", "l" + k, "x" + step};
                default -> new String[] {"EXPIRE", k, Integer.toString(1 + rnd.nextInt(5))};
            };
            h.run(cmd);
            List<byte[]> args = new ArrayList<>();
            for (String w : cmd) {
                args.add(w.getBytes());
            }
            registry.execute(args, model);
            times.add(h.clock.nowMs());
            snapshots.add(snapshot(registry, model, keys));
        }
        for (int probe = 0; probe < 300; probe++) {
            int i = rnd.nextInt(times.size());
            long t = times.get(i);
            // Move the model clock to t to judge expiry there, from the stored copy.
            Map<String, RespValue> expected = snapshots.get(i);
            for (String k : keys) {
                assertThat(h.run("AT", Long.toString(t), "GET", k)).as("GET %s at step %d", k, i).isEqualTo(expected.get(k));
                assertThat(h.run("AT", Long.toString(t), "GET", "n" + k)).isEqualTo(expected.get("n" + k));
                assertThat(h.run("AT", Long.toString(t), "LRANGE", "l" + k, "0", "-1")).isEqualTo(expected.get("l" + k));
            }
        }
    }

    private static Map<String, RespValue> snapshot(CommandRegistry r, HashMapKeyspace model, String[] keys) {
        Map<String, RespValue> m = new HashMap<>();
        for (String k : keys) {
            m.put(k, r.execute(List.of("GET".getBytes(), k.getBytes()), model));
            m.put("n" + k, r.execute(List.of("GET".getBytes(), ("n" + k).getBytes()), model));
            m.put("l" + k, r.execute(List.of("LRANGE".getBytes(), ("l" + k).getBytes(), "0".getBytes(), "-1".getBytes()), model));
        }
        return m;
    }

    @Test void abortedCommandLeavesNothingBehind() {
        h.run("SET", "a", "1");
        h.db.put("half", new dev.kivo.store.KivoObject.Str("x".getBytes()), -1);
        h.db.abort();
        assertThat(h.run("EXISTS", "half")).isEqualTo(new IntegerReply(0));
        assertThat(h.run("GET", "a")).isEqualTo(bulk("1"));
        assertThat(array()).isEqualTo(bulks());
    }
}
