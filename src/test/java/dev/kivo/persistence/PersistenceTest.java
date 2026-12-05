package dev.kivo.persistence;

import static dev.kivo.command.Harness.bulk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.kivo.command.Harness;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.IntegerReply;
import dev.kivo.store.ManualClock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PersistenceTest {
    @TempDir Path dir;

    /** A server-less "process": a Harness wired to persistence in {@code dir}. */
    private final class Node implements AutoCloseable {
        final Harness h;
        final Persistence p;

        Node(ManualClock clock, long segmentBytes) throws IOException {
            h = new Harness(clock);
            p = new Persistence(dir, h.db, h.handler.registry(), "always", segmentBytes, 3_600_000);
            p.load();
            p.start();
        }

        @Override
        public void close() throws IOException {
            p.close();
        }
    }

    private Node node(ManualClock clock) throws IOException {
        return new Node(clock, 64L * 1024 * 1024);
    }

    @Test void restartRestoresDataAndHistory() throws Exception {
        ManualClock clock = new ManualClock(1_000_000);
        try (Node n = node(clock)) {
            n.h.run("SET", "price", "100");
            clock.advance(60_000);
            n.h.run("SET", "price", "120");
            n.h.run("HSET", "u", "name", "nik");
            n.h.run("RPUSH", "q", "a", "b");
            n.h.run("ZADD", "z", "1.5", "m");
            n.h.run("SADD", "s", "x", "y");
            n.h.run("SET", "otp", "1", "EX", "30");
            clock.advance(60_000);
            n.h.run("SET", "price", "90");
        }
        clock.advance(1000);
        try (Node n = node(clock)) {
            assertThat(n.h.run("GET", "price")).isEqualTo(bulk("90"));
            assertThat(n.h.run("AT", "-61s", "GET", "price")).isEqualTo(bulk("120"));
            assertThat(n.h.run("AT", "-121s", "GET", "price")).isEqualTo(bulk("100"));
            assertThat(n.h.run("HGET", "u", "name")).isEqualTo(bulk("nik"));
            assertThat(n.h.run("LRANGE", "q", "0", "-1")).isEqualTo(Harness.bulks("a", "b"));
            assertThat(n.h.run("ZSCORE", "z", "m")).isEqualTo(bulk("1.5"));
            assertThat(n.h.run("SCARD", "s")).isEqualTo(new IntegerReply(2));
            // EX 30 was replayed at its original time, so it is expired now, not "30 s from restart".
            assertThat(n.h.run("GET", "otp")).isEqualTo(RespValue.NULL_BULK);
            assertThat(n.h.run("AT", "-50s", "GET", "otp")).isEqualTo(bulk("1"));
            assertThat(((RespValue.RespArray) n.h.run("HISTORY", "price")).items()).hasSize(3);
        }
    }

    @Test void randomAndHistoryDependentCommandsReplayExactly() throws Exception {
        ManualClock clock = new ManualClock(1_000_000);
        RespValue membersBefore;
        try (Node n = node(clock)) {
            n.h.run("SADD", "s", "1", "2", "3", "4", "5", "6");
            n.h.run("SPOP", "s", "3");
            membersBefore = n.h.run("SMEMBERS", "s");
            n.h.run("SET", "a", "1");
            clock.advance(10_000);
            n.h.run("FLUSHALL");
            n.h.run("ROLLBACK", "-5s");
            n.h.run("SET", "b", "1");
            clock.advance(10_000);
            n.h.run("SET", "b", "2");
            n.h.run("ROLLBACK", "KEY", "b", "-5s");
        }
        try (Node n = node(clock)) {
            assertThat(n.h.run("SMEMBERS", "s")).isEqualTo(membersBefore);
            assertThat(n.h.run("GET", "a")).isEqualTo(bulk("1"));
            assertThat(n.h.run("GET", "b")).isEqualTo(bulk("1"));
        }
    }

    @Test void transactionsAreOneRecord() throws Exception {
        ManualClock clock = new ManualClock(1_000_000);
        long lsn;
        try (Node n = node(clock)) {
            n.h.run("MULTI");
            n.h.run("SET", "a", "1");
            n.h.run("SET", "b", "2");
            n.h.run("EXEC");
            lsn = n.h.db.current().lsn();
        }
        try (Node n = node(clock)) {
            assertThat(n.h.db.current().lsn()).isEqualTo(lsn).isEqualTo(1);
            assertThat(n.h.run("MGET", "a", "b")).isEqualTo(Harness.bulks("1", "2"));
        }
    }

    /** Crash test: the process died in the middle of writing the last record. */
    @Test void tornLastRecordIsCutOff() throws Exception {
        ManualClock clock = new ManualClock(1_000_000);
        try (Node n = node(clock)) {
            n.h.run("SET", "a", "1");
            n.h.run("SET", "b", "2");
        }
        Path seg = Segments.list(dir).get(0).path();
        long goodSize = Files.size(seg);
        Files.write(seg, "*3\r\n:3\r\n:1000000\r\n*1\r\n*3\r\n$3\r\nSET\r\n$1\r\nc".getBytes(StandardCharsets.ISO_8859_1),
                StandardOpenOption.APPEND);
        try (Node n = node(clock)) {
            assertThat(n.h.run("MGET", "a", "b", "c")).isEqualTo(new RespValue.RespArray(List.of(bulk("1"), bulk("2"), RespValue.NULL_BULK)));
            assertThat(Files.size(seg)).isEqualTo(goodSize);
            n.h.run("SET", "c", "3"); // and the log keeps working after the cut
        }
        try (Node n = node(clock)) {
            assertThat(n.h.run("GET", "c")).isEqualTo(bulk("3"));
        }
    }

    @Test void damageInsideTheLogIsAnError() throws Exception {
        ManualClock clock = new ManualClock(1_000_000);
        try (Node n = new Node(clock, 10)) { // tiny segments: one record each
            n.h.run("SET", "a", "1");
            n.h.run("SET", "b", "2");
            n.h.run("SET", "c", "3");
        }
        Path first = Segments.list(dir).get(0).path();
        byte[] bytes = Files.readAllBytes(first);
        Files.write(first, java.util.Arrays.copyOf(bytes, bytes.length - 3));
        assertThatThrownBy(() -> node(clock)).isInstanceOf(IOException.class).hasMessageContaining("damaged");
    }

    @Test void snapshotPlusSegmentsRestoreAndPrune() throws Exception {
        ManualClock clock = new ManualClock(1_000_000);
        try (Node n = new Node(clock, 200)) {
            for (int i = 0; i < 50; i++) {
                n.h.run("SET", "k" + i, "v" + i);
                clock.advance(1000);
            }
            int before = Segments.list(dir).size();
            n.h.db.trimHistoryBefore(clock.nowMs() - 10_000); // retention moves on
            long snapLsn = n.p.snapshotNow();
            assertThat(snapLsn).isGreaterThan(30);
            assertThat(Segments.list(dir).size()).isLessThan(before);
            n.h.run("SET", "after", "snapshot");
        }
        try (Node n = node(clock)) {
            for (int i = 0; i < 50; i++) {
                assertThat(n.h.run("GET", "k" + i)).isEqualTo(bulk("v" + i));
            }
            assertThat(n.h.run("GET", "after")).isEqualTo(bulk("snapshot"));
            assertThat(n.h.run("AT", "-5s", "GET", "k44")).isEqualTo(bulk("v44"));
            assertThat(n.h.run("AT", "-5s", "EXISTS", "after")).isEqualTo(new IntegerReply(0));
        }
    }

    @Test void corruptedSnapshotIsRejected() throws Exception {
        ManualClock clock = new ManualClock(1_000_000);
        try (Node n = node(clock)) {
            n.h.run("SET", "a", "1");
            n.p.snapshotNow();
            n.h.db.trimHistoryBefore(clock.nowMs() + 1);
            n.p.snapshotNow();
        }
        Path snap = dir.resolve(SnapshotFile.NAME);
        byte[] b = Files.readAllBytes(snap);
        b[b.length / 2] ^= 0x55;
        Files.write(snap, b);
        assertThatThrownBy(() -> node(clock)).isInstanceOf(IOException.class);
    }
}
