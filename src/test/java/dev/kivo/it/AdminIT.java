package dev.kivo.it;

import static org.assertj.core.api.Assertions.assertThat;

import dev.kivo.server.Config;
import dev.kivo.server.KivoServer;
import dev.kivo.store.SystemClock;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import redis.clients.jedis.Jedis;

/** The whole server: RESP + admin API + persistence, through real clients. */
class AdminIT {
    @TempDir Path dir;
    private KivoServer server;
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach void start() {
        server = new KivoServer(Config.forTests().withAdminPort(0).withDir(dir.toString()), new SystemClock());
        server.start();
    }

    @AfterEach void stop() {
        server.stop();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.adminPort() + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.adminPort() + path))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void guiAndReadApi() throws Exception {
        long before;
        try (Jedis j = new Jedis("127.0.0.1", server.port())) {
            j.set("price", "100");
            Thread.sleep(20);
            before = System.currentTimeMillis();
            Thread.sleep(20);
            j.set("price", "90");
            j.hset("user:1", "name", "nik");
        }
        assertThat(get("/").body()).contains("<title>Kivo</title>");
        assertThat(get("/api/info").body()).contains("\"keys\":2");
        assertThat(get("/api/keys").body()).contains("\"key\":\"price\"").contains("\"type\":\"hash\"");
        assertThat(get("/api/key?k=price").body()).contains("\"value\":\"90\"");
        assertThat(get("/api/key?k=price&at=" + before).body()).contains("\"value\":\"100\"");
        assertThat(get("/api/key?k=user:1").body()).contains("{\"name\":\"nik\"}");
        assertThat(get("/api/history?k=price").body()).contains("\"value\":\"100\"").contains("\"value\":\"90\"");
        assertThat(get("/api/diff?from=" + before).body()).contains("\"key\":\"price\",\"change\":\"changed\"");
        assertThat(get("/api/timeline").body()).contains("\"versions\":[");
        assertThat(get("/api/nope").statusCode()).isEqualTo(404);
        assertThat(get("/api/key").statusCode()).isEqualTo(400);
    }

    @Test void writesGoThroughTheEventLoop() throws Exception {
        assertThat(post("/api/set?k=greeting", "héllo").statusCode()).isEqualTo(200);
        long t = System.currentTimeMillis();
        Thread.sleep(20);
        assertThat(post("/api/del?k=greeting", "").statusCode()).isEqualTo(200);
        assertThat(post("/api/rollback-key?k=greeting&to=" + t, "").statusCode()).isEqualTo(200);
        try (Jedis j = new Jedis("127.0.0.1", server.port())) {
            assertThat(j.get("greeting")).isEqualTo("héllo");
        }
        assertThat(get("/api/rollback?to=1").statusCode()).isEqualTo(405);
        assertThat(post("/api/rollback?to=soon", "").statusCode()).isEqualTo(400); // bad time
    }

    @Test void timeTravelOverRespAndRestart() throws Exception {
        try (Jedis j = new Jedis("127.0.0.1", server.port())) {
            j.set("k", "old");
            Thread.sleep(50);
            j.set("k", "new");
            Object past = j.sendCommand(() -> "AT".getBytes(), "-40ms".getBytes(), "GET".getBytes(), "k".getBytes());
            assertThat(new String((byte[]) past)).isEqualTo("old");
            assertThat(j.info()).contains("history_entries:");
        }
        server.stop();
        server = new KivoServer(Config.forTests().withAdminPort(0).withDir(dir.toString()), new SystemClock());
        server.start();
        try (Jedis j = new Jedis("127.0.0.1", server.port())) {
            assertThat(j.get("k")).isEqualTo("new");
            Object hist = j.sendCommand(() -> "HISTORY".getBytes(), "k".getBytes());
            assertThat((java.util.List<?>) hist).hasSize(2);
        }
    }
}
