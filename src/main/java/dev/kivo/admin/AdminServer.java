package dev.kivo.admin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.store.Diffs;
import dev.kivo.store.Entry;
import dev.kivo.store.History.Version;
import dev.kivo.store.KivoDb;
import dev.kivo.store.KivoObject;
import dev.kivo.store.KivoObject.HashObj;
import dev.kivo.store.KivoObject.ListObj;
import dev.kivo.store.KivoObject.SetObj;
import dev.kivo.store.KivoObject.Str;
import dev.kivo.store.KivoObject.ZEntry;
import dev.kivo.store.KivoObject.ZSetObj;
import dev.kivo.store.Root;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * HTTP admin API and the GUI, on a separate port, using the JDK's built-in HttpServer.
 *
 * <p>Reads run on HTTP threads directly against immutable roots: no locks, and they never slow
 * the event loop. Writes are handed to the event loop as normal commands (so all writes still
 * go through one thread, get logged, and become history entries).
 */
public final class AdminServer {
    private final HttpServer http;
    private final ExecutorService pool;
    private final KivoDb db;
    private final Function<List<String>, CompletableFuture<RespValue>> runCommand;
    private final Supplier<String> statsJson;
    private final List<BlockingQueue<String>> subscribers = new CopyOnWriteArrayList<>();
    private final KivoDb.CommitListener feed;

    public AdminServer(String host, int port, KivoDb db,
                       Function<List<String>, CompletableFuture<RespValue>> runCommand,
                       Supplier<String> statsJson) throws IOException {
        this.db = db;
        this.runCommand = runCommand;
        this.statsJson = statsJson;
        this.http = HttpServer.create(new InetSocketAddress(host, port), 64);
        this.pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "kivo-admin");
            t.setDaemon(true);
            return t;
        });
        http.setExecutor(pool);
        http.createContext("/", this::route);
        // Change feed: runs on the loop thread, so it must never block. A slow browser just misses events.
        this.feed = (v, effects, keys) -> {
            if (subscribers.isEmpty()) {
                return;
            }
            String ev = changeEvent(v, keys);
            for (BlockingQueue<String> q : subscribers) {
                q.offer(ev);
            }
        };
        db.addListener(feed);
    }

    public void start() {
        http.start();
    }

    public int port() {
        return http.getAddress().getPort();
    }

    public void stop() {
        db.removeListener(feed);
        http.stop(0);
        pool.shutdownNow();
    }

    // ---- routing --------------------------------------------------------------------------

    private void route(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            Map<String, String> q = query(ex);
            String method = ex.getRequestMethod();
            switch (path) {
                case "/", "/index.html" -> sendResource(ex, "/admin/index.html", "text/html; charset=utf-8");
                case "/api/info" -> sendJson(ex, 200, statsJson.get());
                case "/api/timeline" -> sendJson(ex, 200, timeline(intParam(q, "max", 400)));
                case "/api/keys" -> sendJson(ex, 200, keys(q));
                case "/api/key" -> sendJson(ex, 200, key(q));
                case "/api/history" -> sendJson(ex, 200, history(q));
                case "/api/diff" -> sendJson(ex, 200, diff(q));
                case "/api/events" -> events(ex);
                case "/api/rollback" -> requirePost(ex, method, () -> List.of("ROLLBACK", required(q, "to")));
                case "/api/rollback-key" -> requirePost(ex, method,
                        () -> List.of("ROLLBACK", "KEY", Json.fromText(required(q, "k")), required(q, "to")));
                case "/api/set" -> requirePost(ex, method,
                        () -> List.of("SET", Json.fromText(required(q, "k")), Json.fromText(body(ex))));
                case "/api/del" -> requirePost(ex, method, () -> List.of("DEL", Json.fromText(required(q, "k"))));
                default -> sendJson(ex, 404, "{\"error\":\"not found\"}");
            }
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, "{\"error\":" + Json.str(e.getMessage()) + "}");
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            sendJson(ex, 500, "{\"error\":" + Json.str(e.toString()) + "}");
        } finally {
            ex.close();
        }
    }

    private interface CommandBuilder {
        List<String> build() throws IOException;
    }

    private void requirePost(HttpExchange ex, String method, CommandBuilder cmd) throws IOException {
        if (!method.equals("POST")) {
            sendJson(ex, 405, "{\"error\":\"use POST\"}");
            return;
        }
        RespValue r;
        try {
            r = runCommand.apply(cmd.build()).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            sendJson(ex, 500, "{\"error\":" + Json.str(e.toString()) + "}");
            return;
        }
        if (r instanceof ErrorReply err) {
            sendJson(ex, 400, "{\"error\":" + Json.str(err.message()) + "}");
        } else {
            sendJson(ex, 200, "{\"ok\":true,\"lsn\":" + db.current().lsn() + "}");
        }
    }

    // ---- reads --------------------------------------------------------------------------

    /** The version and judging time for an optional "at" (Unix ms) parameter. */
    private record At(Version version, long atMs) {}

    private At at(Map<String, String> q) {
        String at = q.get("at");
        if (at == null || at.isEmpty() || at.equals("now")) {
            Version cur = db.current();
            return new At(cur, Math.max(System.currentTimeMillis(), cur.timeMs()));
        }
        long t = Long.parseLong(at);
        Version v = db.history().atTime(t);
        if (v == null) {
            throw new IllegalArgumentException("time is before the oldest kept version");
        }
        return new At(v, t);
    }

    private String timeline(int max) {
        StringBuilder sb = new StringBuilder("{\"versions\":[");
        List<Version> vs = db.history().sample(Math.max(2, max));
        for (int i = 0; i < vs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"lsn\":").append(vs.get(i).lsn()).append(",\"time\":").append(vs.get(i).timeMs()).append('}');
        }
        return sb.append("],\"now\":").append(System.currentTimeMillis()).append('}').toString();
    }

    private String keys(Map<String, String> q) {
        At at = at(q);
        String filter = q.getOrDefault("q", "").toLowerCase();
        int limit = intParam(q, "limit", 500);
        List<String> rows = new ArrayList<>();
        int[] total = {0};
        at.version().root().keys().forEach((k, e) -> {
            if (e.isExpired(at.atMs())) return;
            String shown = new String(k.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
            if (!filter.isEmpty() && !shown.toLowerCase().contains(filter)) return;
            total[0]++;
            if (rows.size() < limit) {
                rows.add("{\"key\":" + Json.key(k) + ",\"type\":\"" + e.value().typeName() + "\",\"ttlMs\":" + ttl(e, at.atMs()) + "}");
            }
        });
        rows.sort(null);
        return "{\"lsn\":" + at.version().lsn() + ",\"at\":" + at.atMs() + ",\"total\":" + total[0]
                + ",\"keys\":[" + String.join(",", rows) + "]}";
    }

    private static long ttl(Entry e, long at) {
        return e.expiresAtMs() < 0 ? -1 : Math.max(0, e.expiresAtMs() - at);
    }

    private String key(Map<String, String> q) {
        At at = at(q);
        String k = Json.fromText(required(q, "k"));
        Entry e = at.version().root().get(k);
        if (e == null || e.isExpired(at.atMs())) {
            return "{\"key\":" + Json.key(k) + ",\"exists\":false}";
        }
        return "{\"key\":" + Json.key(k) + ",\"exists\":true,\"type\":\"" + e.value().typeName()
                + "\",\"ttlMs\":" + ttl(e, at.atMs()) + ",\"value\":" + value(e.value()) + "}";
    }

    static String value(KivoObject v) {
        StringBuilder sb = new StringBuilder();
        if (v instanceof Str s) {
            return Json.text(s.value());
        } else if (v instanceof HashObj h) {
            sb.append('{');
            List<String> parts = new ArrayList<>();
            h.fields().forEach((f, val) -> parts.add(Json.key(f) + ":" + Json.text(val)));
            parts.sort(null);
            sb.append(String.join(",", parts)).append('}');
        } else if (v instanceof SetObj s) {
            List<String> parts = new ArrayList<>();
            s.members().forEach((m, t) -> parts.add(Json.key(m)));
            parts.sort(null);
            sb.append('[').append(String.join(",", parts)).append(']');
        } else if (v instanceof ListObj l) {
            List<String> parts = new ArrayList<>();
            l.items().forEach(b -> parts.add(Json.text(b)));
            sb.append('[').append(String.join(",", parts)).append(']');
        } else if (v instanceof ZSetObj z) {
            List<String> parts = new ArrayList<>();
            for (ZEntry e : z.order().toList()) {
                parts.add("[" + Json.key(e.member()) + "," + Json.num(e.score()) + "]");
            }
            sb.append('[').append(String.join(",", parts)).append(']');
        }
        return sb.toString();
    }

    private String history(Map<String, String> q) {
        String k = Json.fromText(required(q, "k"));
        List<String> rows = new ArrayList<>();
        for (long lsn : db.changesOf(k)) {
            Version v = db.history().byLsn(lsn);
            if (v == null) continue;
            Entry e = v.root().get(k);
            boolean gone = e == null || e.isExpired(v.timeMs());
            rows.add("{\"lsn\":" + lsn + ",\"time\":" + v.timeMs() + ",\"exists\":" + !gone
                    + (gone ? "" : ",\"type\":\"" + e.value().typeName() + "\",\"value\":" + value(e.value())) + "}");
        }
        return "{\"key\":" + Json.key(k) + ",\"versions\":[" + String.join(",", rows) + "]}";
    }

    private String diff(Map<String, String> q) {
        At from = at(Map.of("at", required(q, "from")));
        At to = at(q.containsKey("to") ? Map.of("at", q.get("to")) : Map.of());
        Root a = from.version().root();
        Root b = to.version().root();
        Map<String, String> changes = Diffs.visible(a, from.atMs(), b, to.atMs());
        List<String> rows = new ArrayList<>();
        changes.forEach((k, kind) -> rows.add("{\"key\":" + Json.key(k) + ",\"change\":\"" + kind + "\"}"));
        rows.sort(null);
        return "{\"from\":" + from.atMs() + ",\"to\":" + to.atMs() + ",\"changes\":[" + String.join(",", rows) + "]}";
    }

    // ---- server-sent events -------------------------------------------------------------

    private static String changeEvent(Version v, Set<String> keys) {
        List<String> ks = new ArrayList<>();
        for (String k : keys) {
            if (ks.size() >= 50) break;
            ks.add(Json.key(k));
        }
        return "event: change\ndata: {\"lsn\":" + v.lsn() + ",\"time\":" + v.timeMs() + ",\"count\":" + keys.size()
                + ",\"keys\":[" + String.join(",", ks) + "]}\n\n";
    }

    /** Streams "stats" every second and a "change" event per commit, until the browser leaves. */
    private void events(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, 0);
        BlockingQueue<String> q = new ArrayBlockingQueue<>(1000);
        subscribers.add(q);
        try (OutputStream out = ex.getResponseBody()) {
            long nextStats = 0;
            while (!Thread.currentThread().isInterrupted()) {
                long now = System.currentTimeMillis();
                if (now >= nextStats) {
                    out.write(("event: stats\ndata: " + statsJson.get() + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    nextStats = now + 1000;
                }
                String ev = q.poll(Math.max(1, nextStats - now), TimeUnit.MILLISECONDS);
                if (ev != null) {
                    out.write(ev.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            }
        } catch (IOException | InterruptedException gone) {
            // browser closed the tab
        } finally {
            subscribers.remove(q);
        }
    }

    // ---- helpers ------------------------------------------------------------------------

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> m = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) return m;
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            String k = URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), StandardCharsets.UTF_8);
            String v = eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            m.put(k, v);
        }
        return m;
    }

    private static String required(Map<String, String> q, String name) {
        String v = q.get(name);
        if (v == null || v.isEmpty()) {
            throw new IllegalArgumentException("missing parameter '" + name + "'");
        }
        return v;
    }

    private static int intParam(Map<String, String> q, String name, int dflt) {
        String v = q.get(name);
        return v == null || v.isEmpty() ? dflt : Integer.parseInt(v);
    }

    private static String body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            return new String(in.readNBytes(64 * 1024 * 1024), StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }

    private static void sendResource(HttpExchange ex, String name, String type) throws IOException {
        try (InputStream in = AdminServer.class.getResourceAsStream(name)) {
            if (in == null) {
                sendJson(ex, 404, "{\"error\":\"GUI not bundled\"}");
                return;
            }
            byte[] b = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", type);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(b);
            }
        }
    }
}
