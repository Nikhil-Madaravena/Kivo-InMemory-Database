package dev.kivo.net;

import dev.kivo.command.Session;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;

/** One client: its socket, unparsed input, and replies not yet written. Loop thread only. */
final class Connection {
    static final int INITIAL_READ_BUFFER = 16 * 1024;
    /** Like Redis's client-query-buffer-limit: one client may not buffer more than this. */
    static final int MAX_READ_BUFFER = 1024 * 1024 * 1024;
    /** Stop reading new commands while this much output is waiting (slow reader backpressure). */
    static final long MAX_PENDING_OUTPUT = 64L * 1024 * 1024;

    final SocketChannel channel;
    final Session session;
    SelectionKey key;

    /** Kept in "write mode" between reads: position = end of data, limit = capacity. */
    ByteBuffer readBuf = ByteBuffer.allocate(INITIAL_READ_BUFFER);
    final ArrayDeque<ByteBuffer> output = new ArrayDeque<>();
    long pendingOutputBytes;
    boolean closeAfterWrite;
    boolean readPaused;

    Connection(SocketChannel channel, Session session) {
        this.channel = channel;
        this.session = session;
    }

    /** Doubles the read buffer. @return false if it is already at the limit. */
    boolean growReadBuffer() {
        if (readBuf.capacity() >= MAX_READ_BUFFER) {
            return false;
        }
        int newCap = (int) Math.min((long) readBuf.capacity() * 2, MAX_READ_BUFFER);
        ByteBuffer bigger = ByteBuffer.allocate(newCap);
        readBuf.flip();
        bigger.put(readBuf);
        readBuf = bigger;
        return true;
    }

    void enqueue(byte[] bytes) {
        if (bytes.length > 0) {
            output.add(ByteBuffer.wrap(bytes));
            pendingOutputBytes += bytes.length;
        }
    }
}
