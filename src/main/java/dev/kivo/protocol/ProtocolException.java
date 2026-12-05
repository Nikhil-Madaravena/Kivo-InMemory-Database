package dev.kivo.protocol;

/**
 * The client sent bytes that are not valid RESP. The connection cannot recover
 * (we no longer know where the next command starts), so the server replies with
 * {@link #toErrorReply()} and closes that one connection.
 *
 * <p>Checked on purpose: the compiler forces the event loop to decide what to do with it.
 */
public final class ProtocolException extends Exception {
    private static final long serialVersionUID = 1L;

    /** @param detail e.g. "invalid bulk length"; the message becomes "Protocol error: invalid bulk length". */
    public ProtocolException(String detail) {
        super("Protocol error: " + detail);
    }

    /** The exact reply Redis sends, e.g. {@code -ERR Protocol error: invalid bulk length}. */
    public RespValue.ErrorReply toErrorReply() {
        return new RespValue.ErrorReply("ERR " + getMessage());
    }
}
