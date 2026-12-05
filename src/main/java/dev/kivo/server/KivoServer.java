package dev.kivo.server;

import dev.kivo.Main;
import dev.kivo.admin.AdminServer;
import dev.kivo.command.CommandRegistry;
import dev.kivo.command.RequestHandler;
import dev.kivo.command.Session;
import dev.kivo.net.EventLoop;
import dev.kivo.persistence.AofLoader;
import dev.kivo.persistence.Persistence;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Clock;
import dev.kivo.store.History;
import dev.kivo.store.History.Version;
import dev.kivo.store.KivoDb;
import dev.kivo.store.Keyspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Wires everything together and owns the threads. */
public final class KivoServer {
    private final Config cfg;
    private final Clock clock;
    private KivoDb db;
    private RequestHandler handler;
    private MemoryGuard memory;
    private Persistence persistence;
    private EventLoop loop;
    private Thread thread;
    private AdminServer admin;
    private long startedAtMs;
    private long ticks;
    private long expiredKeys;
    private volatile double opsPerSec;
    private long lastOpsCount;
    private long lastOpsTime;

    public KivoServer(Config cfg, Clock clock) {
        this.cfg = cfg;
        this.clock = clock;
    }

    /** Loads data, binds the ports and starts the threads. Returns once clients can connect. */
    public synchronized void start() {
        startedAtMs = clock.nowMs();
        db = new KivoDb(clock, cfg.maxHistoryEntries());
        memory = new MemoryGuard(db);
        CommandRegistry registry = CommandRegistry.defaults();
        registry.register("info", -1, (args, ks) -> new BulkString(info().getBytes(StandardCharsets.UTF_8)));
        handler = new RequestHandler(registry, db, memory::refusingWrites);
        try {
            if (cfg.dir() != null) {
                persistence = new Persistence(Path.of(cfg.dir()), db, registry, cfg.appendFsync(),
                        cfg.aofSegmentBytes(), cfg.snapshotIntervalMs());
                AofLoader.Result r = persistence.load();
                if (r.records() > 0) {
                    System.out.println("kivo: replayed " + r.records() + " AOF records, now at lsn " + r.lastLsn());
                }
                persistence.start();
            }
            loop = new EventLoop(cfg.host(), cfg.port(), cfg.maxBulkBytes(), cfg.tickMs(), handler);
            loop.onTick(this::tick);
            if (cfg.adminPort() >= 0) {
                admin = new AdminServer(cfg.host(), cfg.adminPort(), db, this::runOnLoop, this::statsJson);
                admin.start();
            }
        } catch (IOException e) {
            throw new UncheckedIOException("kivo failed to start: " + e.getMessage(), e);
        }
        lastOpsTime = clock.nowMs();
        thread = new Thread(loop, "kivo-event-loop");
        thread.start();
    }

    public int port() {
        return loop.port();
    }

    public int adminPort() {
        return admin == null ? -1 : admin.port();
    }

    /** For tests and tools: the database (only touch it from the loop thread, or read current()). */
    public KivoDb db() {
        return db;
    }

    public Persistence persistence() {
        return persistence;
    }

    public synchronized void stop() {
        if (loop == null) {
            return;
        }
        if (admin != null) {
            admin.stop();
        }
        loop.stop();
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (persistence != null) {
            try {
                persistence.close();
            } catch (IOException e) {
                System.err.println("kivo: closing AOF failed: " + e);
            }
        }
        loop = null;
    }

    /** Runs a command on the loop thread (for the admin API). */
    private CompletableFuture<RespValue> runOnLoop(List<String> words) {
        CompletableFuture<RespValue> f = new CompletableFuture<>();
        Session adminSession = new Session(0);
        List<RespValue> items = new ArrayList<>();
        for (String w : words) {
            items.add(new BulkString(w.getBytes(StandardCharsets.ISO_8859_1)));
        }
        loop.submit(() -> {
            try {
                f.complete(handler.handle(adminSession, new RespArray(items)));
            } catch (Exception e) {
                f.completeExceptionally(e);
            }
        });
        return f;
    }

    /** Every tick (~100 ms) on the loop thread: active expiry, retention, memory, stats. */
    private void tick() {
        ticks++;
        long start = System.nanoTime();
        int n;
        do { // expire in small batches for at most ~25 ms
            n = db.activeExpire(200);
            expiredKeys += n;
        } while (n == 200 && System.nanoTime() - start < 25_000_000L);

        long now = clock.nowMs();
        db.trimHistoryBefore(now - cfg.retentionMs());
        if (ticks % 100 == 0) {
            db.compactChangeIndex();
        }
        memory.check();
        if (now - lastOpsTime >= 1000) {
            long count = handler.commandsProcessed();
            opsPerSec = (count - lastOpsCount) * 1000.0 / (now - lastOpsTime);
            lastOpsCount = count;
            lastOpsTime = now;
        }
    }

    private String info() {
        Runtime rt = Runtime.getRuntime();
        History h = db.history();
        Version oldest = h.oldest();
        Version cur = db.current();
        StringBuilder sb = new StringBuilder();
        sb.append("# Server\r\n")
          .append("kivo_version:").append(Main.VERSION).append("\r\n")
          .append("tcp_port:").append(loop.port()).append("\r\n")
          .append("uptime_in_seconds:").append((clock.nowMs() - startedAtMs) / 1000).append("\r\n")
          .append("\r\n# Clients\r\n")
          .append("connected_clients:").append(loop.connectedClients()).append("\r\n")
          .append("\r\n# Memory\r\n")
          .append("used_memory:").append(rt.totalMemory() - rt.freeMemory()).append("\r\n")
          .append("maxmemory:").append(rt.maxMemory()).append("\r\n")
          .append("\r\n# Persistence\r\n")
          .append("aof_enabled:").append(persistence != null ? 1 : 0).append("\r\n")
          .append("aof_last_write_status:").append(persistence == null || persistence.aofError() == null ? "ok" : "err").append("\r\n")
          .append("\r\n# Stats\r\n")
          .append("total_connections_received:").append(loop.totalConnections()).append("\r\n")
          .append("total_commands_processed:").append(handler.commandsProcessed()).append("\r\n")
          .append("instantaneous_ops_per_sec:").append(Math.round(opsPerSec)).append("\r\n")
          .append("expired_keys:").append(expiredKeys).append("\r\n")
          .append("\r\n# History\r\n")
          .append("current_lsn:").append(cur.lsn()).append("\r\n")
          .append("history_entries:").append(h.size()).append("\r\n")
          .append("history_oldest_lsn:").append(oldest.lsn()).append("\r\n")
          .append("history_oldest_time_ms:").append(oldest.timeMs()).append("\r\n")
          .append("history_retention_ms:").append(cfg.retentionMs()).append("\r\n")
          .append("\r\n# Keyspace\r\n")
          .append("db0:keys=").append(cur.root().size()).append("\r\n");
        return sb.toString();
    }

    /** Stats for the GUI header. Callable from any thread. */
    private String statsJson() {
        Runtime rt = Runtime.getRuntime();
        History h = db.history();
        Version cur = db.current();
        Version oldest = h.oldest();
        return "{\"keys\":" + cur.root().size()
                + ",\"lsn\":" + cur.lsn()
                + ",\"time\":" + cur.timeMs()
                + ",\"now\":" + System.currentTimeMillis()
                + ",\"opsPerSec\":" + Math.round(opsPerSec)
                + ",\"clients\":" + (loop == null ? 0 : loop.connectedClients())
                + ",\"usedMemory\":" + (rt.totalMemory() - rt.freeMemory())
                + ",\"maxMemory\":" + rt.maxMemory()
                + ",\"historyEntries\":" + h.size()
                + ",\"oldestLsn\":" + oldest.lsn()
                + ",\"oldestTime\":" + oldest.timeMs()
                + ",\"retentionMs\":" + cfg.retentionMs()
                + ",\"noExpiry\":" + Keyspace.NO_EXPIRY + "}";
    }
}
