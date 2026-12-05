package dev.kivo.net;

import dev.kivo.command.RequestHandler;
import dev.kivo.command.Session;
import dev.kivo.protocol.ProtocolException;
import dev.kivo.protocol.RespParser;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The single thread that does everything: accept clients, read bytes, parse, run commands,
 * write replies, and run timer ticks. Nothing here blocks, so one slow client never
 * holds up the others.
 */
public final class EventLoop implements Runnable {
    private final Selector selector;
    private final ServerSocketChannel server;
    private final RespParser parser;
    private final RequestHandler handler;
    private final int tickMs;
    private final List<Runnable> tickTasks = new ArrayList<>();
    private final ConcurrentLinkedQueue<Runnable> submitted = new ConcurrentLinkedQueue<>();
    private final Set<Connection> connections = new HashSet<>();
    private final AtomicLong nextSessionId = new AtomicLong(1);
    private volatile boolean running = true;
    private volatile int connectedClients;
    private volatile long totalConnections;

    public EventLoop(String host, int port, int maxBulkBytes, int tickMs, RequestHandler handler) throws IOException {
        this.selector = Selector.open();
        this.server = ServerSocketChannel.open();
        server.setOption(StandardSocketOptions.SO_REUSEADDR, true);
        server.bind(new InetSocketAddress(host, port), 511);
        server.configureBlocking(false);
        server.register(selector, SelectionKey.OP_ACCEPT);
        this.parser = new RespParser(maxBulkBytes);
        this.handler = handler;
        this.tickMs = tickMs;
    }

    public int port() {
        return server.socket().getLocalPort();
    }

    public int connectedClients() {
        return connectedClients;
    }

    public long totalConnections() {
        return totalConnections;
    }

    /** Runs {@code task} on every tick, on the loop thread. Call before {@link #run()} starts. */
    public void onTick(Runnable task) {
        tickTasks.add(task);
    }

    /** Runs {@code task} on the loop thread soon. Safe to call from any thread. */
    public void submit(Runnable task) {
        submitted.add(task);
        selector.wakeup();
    }

    public void stop() {
        running = false;
        selector.wakeup();
    }

    @Override
    public void run() {
        long nextTick = System.currentTimeMillis() + tickMs;
        try {
            while (running) {
                long wait = Math.max(1, nextTick - System.currentTimeMillis());
                selector.select(wait);
                runSubmitted();
                Iterator<SelectionKey> it = selector.selectedKeys().iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove();
                    handleKey(key);
                }
                long now = System.currentTimeMillis();
                if (now >= nextTick) {
                    runTick();
                    nextTick = now + tickMs;
                }
            }
        } catch (IOException e) {
            System.err.println("kivo: event loop failed: " + e);
        } finally {
            closeEverything();
        }
    }

    private void runSubmitted() {
        Runnable r;
        while ((r = submitted.poll()) != null) {
            try {
                r.run();
            } catch (RuntimeException e) {
                System.err.println("kivo: submitted task failed: " + e);
                e.printStackTrace();
            }
        }
    }

    private void runTick() {
        for (Runnable t : tickTasks) {
            try {
                t.run();
            } catch (RuntimeException e) {
                System.err.println("kivo: tick task failed: " + e);
                e.printStackTrace();
            }
        }
    }

    private void handleKey(SelectionKey key) {
        if (key.attachment() == null) {
            if (key.isValid() && key.isAcceptable()) {
                accept();
            }
            return;
        }
        Connection c = (Connection) key.attachment();
        try {
            if (key.isValid() && key.isReadable()) {
                read(c);
            }
            if (key.isValid() && key.isWritable()) {
                flush(c);
            }
        } catch (IOException | CancelledKeyException e) {
            close(c); // only this client; everyone else keeps going
        }
    }

    private void accept() {
        try {
            SocketChannel ch;
            while ((ch = server.accept()) != null) {
                ch.configureBlocking(false);
                ch.setOption(StandardSocketOptions.TCP_NODELAY, true);
                Connection c = new Connection(ch, new Session(nextSessionId.getAndIncrement()));
                c.key = ch.register(selector, SelectionKey.OP_READ, c);
                connections.add(c);
                connectedClients = connections.size();
                totalConnections++;
            }
        } catch (IOException e) {
            System.err.println("kivo: accept failed: " + e);
        }
    }

    private void read(Connection c) throws IOException {
        if (!c.readBuf.hasRemaining() && !c.growReadBuffer()) {
            close(c); // query buffer limit reached
            return;
        }
        int n = c.channel.read(c.readBuf);
        if (n < 0) {
            close(c); // client hung up, possibly mid-command: just drop what we had
            return;
        }
        if (n > 0) {
            process(c);
        }
    }

    /** Parse and run every complete command in the buffer, then try to send the replies. */
    private void process(Connection c) throws IOException {
        ByteBuffer buf = c.readBuf;
        buf.flip(); // read mode
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            while (!c.closeAfterWrite) {
                if (c.pendingOutputBytes + out.size() > Connection.MAX_PENDING_OUTPUT) {
                    pauseReading(c); // slow reader: stop until it drains its replies
                    break;
                }
                RespValue request = parser.tryParse(buf);
                if (request == null) {
                    break;
                }
                RespValue reply = handler.handle(c.session, request);
                if (reply != null) {
                    RespWriter.write(reply, out);
                }
            }
        } catch (ProtocolException e) {
            RespWriter.write(e.toErrorReply(), out);
            c.closeAfterWrite = true;
        }
        // Back to write mode. compact() copies the leftover bytes to the front; skip it when
        // nothing was consumed, or a big value arriving in many reads would be copied O(n^2) times.
        if (buf.position() == 0) {
            buf.position(buf.limit());
            buf.limit(buf.capacity());
        } else {
            buf.compact();
        }
        c.enqueue(out.toByteArray());
        flush(c);
    }

    private void flush(Connection c) throws IOException {
        while (!c.output.isEmpty()) {
            ByteBuffer b = c.output.peek();
            int written = c.channel.write(b);
            c.pendingOutputBytes -= written;
            if (b.hasRemaining()) {
                break; // socket send buffer is full; OP_WRITE tells us when it has room
            }
            c.output.poll();
        }
        if (!c.key.isValid()) {
            return;
        }
        if (c.output.isEmpty()) {
            if (c.closeAfterWrite) {
                close(c);
                return;
            }
            c.key.interestOps(c.key.interestOps() & ~SelectionKey.OP_WRITE);
            if (c.readPaused) {
                c.readPaused = false;
                c.key.interestOps(c.key.interestOps() | SelectionKey.OP_READ);
                process(c); // commands that were waiting in the buffer
            }
        } else {
            c.key.interestOps(c.key.interestOps() | SelectionKey.OP_WRITE);
        }
    }

    private void pauseReading(Connection c) {
        c.readPaused = true;
        c.key.interestOps(c.key.interestOps() & ~SelectionKey.OP_READ);
    }

    private void close(Connection c) {
        if (c.key != null) {
            c.key.cancel();
        }
        try {
            c.channel.close();
        } catch (IOException ignored) {
            // nothing useful to do
        }
        connections.remove(c);
        connectedClients = connections.size();
    }

    private void closeEverything() {
        for (Connection c : new ArrayList<>(connections)) {
            close(c);
        }
        try {
            server.close();
            selector.close();
        } catch (IOException ignored) {
            // shutting down anyway
        }
    }
}
