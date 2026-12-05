package dev.kivo.it;

import static org.assertj.core.api.Assertions.assertThat;

import dev.kivo.server.Config;
import dev.kivo.server.KivoServer;
import dev.kivo.store.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.Pipeline;
import redis.clients.jedis.Response;

class ServerIT {
    private KivoServer server;
    private int port;

    @BeforeEach void start() {
        server = new KivoServer(Config.defaults().withPort(0), new SystemClock());
        server.start();
        port = server.port();
    }

    @AfterEach void stop() {
        server.stop();
    }

    private Jedis jedis() {
        return new Jedis("127.0.0.1", port, 10_000);
    }

    /** Reads until the server closes the socket or {@code n} bytes arrived. */
    private static String readN(InputStream in, int n) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (out.size() < n) {
            int b = in.read();
            if (b < 0) break;
            out.write(b);
        }
        return out.toString(StandardCharsets.ISO_8859_1);
    }

    @Test void jedisPing() {
        try (Jedis j = jedis()) {
            assertThat(j.ping()).isEqualTo("PONG");
        }
    }

    @Test void setGetOverTheWire() {
        try (Jedis j = jedis()) {
            j.set("k", "v");
            assertThat(j.get("k")).isEqualTo("v");
            assertThat(j.get("missing")).isNull();
        }
    }

    @Test void fiftyClientsAtOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(50);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int t = 0; t < 50; t++) {
                int id = t;
                results.add(pool.submit(() -> {
                    try (Jedis j = jedis()) {
                        for (int i = 0; i < 100; i++) {
                            j.set("k" + id, "v" + i);
                            if (!("v" + i).equals(j.get("k" + id))) return false;
                        }
                    }
                    return true;
                }));
            }
            for (Future<Boolean> f : results) {
                assertThat(f.get()).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void pipelinedThousand() {
        try (Jedis j = jedis()) {
            Pipeline p = j.pipelined();
            Response<Long> last = null;
            for (int i = 0; i < 1000; i++) {
                last = p.incr("counter");
            }
            p.sync();
            assertThat(last.get()).isEqualTo(1000L);
        }
    }

    @Test void oneByteAtATime() throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            OutputStream out = s.getOutputStream();
            for (byte b : "*1\r\n$4\r\nPING\r\n".getBytes(StandardCharsets.ISO_8859_1)) {
                out.write(b);
                out.flush();
                Thread.sleep(2);
            }
            assertThat(readN(s.getInputStream(), 7)).isEqualTo("+PONG\r\n");
        }
    }

    @Test void disconnectMidCommand() throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.getOutputStream().write("*2\r\n$3\r\nGET\r\n$5\r\nab".getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
        }
        Thread.sleep(50);
        try (Jedis j = jedis()) {
            assertThat(j.ping()).isEqualTo("PONG");
        }
    }

    @Test void hugeReplyIsComplete() {
        byte[] big = new byte[5 * 1024 * 1024];
        new Random(42).nextBytes(big);
        try (Jedis j = jedis()) {
            j.set("big".getBytes(), big);
            assertThat(j.get("big".getBytes())).isEqualTo(big);
        }
    }

    @Test void protocolErrorClosesClient() throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            s.getOutputStream().write("*1\r\n$99999999999\r\n".getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            assertThat(readN(s.getInputStream(), 1000)).isEqualTo("-ERR Protocol error: invalid bulk length\r\n");
        }
    }

    @Test void inlineCommandsWork() throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(5000);
            s.getOutputStream().write("PING\nECHO hi\r\n".getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            assertThat(readN(s.getInputStream(), 7 + 8)).isEqualTo("+PONG\r\n$2\r\nhi\r\n");
        }
    }
}
