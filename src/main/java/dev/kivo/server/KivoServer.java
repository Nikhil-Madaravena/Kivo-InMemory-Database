package dev.kivo.server;

import dev.kivo.command.CommandRegistry;
import dev.kivo.command.RequestHandler;
import dev.kivo.net.EventLoop;
import dev.kivo.store.Clock;
import dev.kivo.store.HashMapKeyspace;
import dev.kivo.store.Keyspace;
import java.io.IOException;
import java.io.UncheckedIOException;

/** Wires everything together and owns the event-loop thread. */
public final class KivoServer {
    private final Config cfg;
    private final Keyspace keyspace;
    private EventLoop loop;
    private Thread thread;

    public KivoServer(Config cfg, Clock clock) {
        this.cfg = cfg;
        this.keyspace = new HashMapKeyspace(clock);
    }

    /** Binds the port and starts the loop thread. Returns once clients can connect. */
    public synchronized void start() {
        try {
            RequestHandler handler = new RequestHandler(CommandRegistry.defaults(), keyspace);
            loop = new EventLoop(cfg.host(), cfg.port(), cfg.maxBulkBytes(), cfg.tickMs(), handler);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot bind " + cfg.host() + ":" + cfg.port(), e);
        }
        thread = new Thread(loop, "kivo-event-loop");
        thread.start();
    }

    public int port() {
        return loop.port();
    }

    public synchronized void stop() {
        if (loop == null) {
            return;
        }
        loop.stop();
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        loop = null;
    }
}
