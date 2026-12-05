package dev.kivo.command;

import dev.kivo.protocol.RespValue.ErrorReply;

/** Thrown from deep inside a command to reply with an error. The registry turns it into the reply. */
public final class CommandError extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient ErrorReply reply;

    public CommandError(ErrorReply reply) {
        super(reply.message(), null, false, false);
        this.reply = reply;
    }

    public CommandError(String message) {
        this(new ErrorReply(message));
    }

    public ErrorReply reply() {
        return reply;
    }
}
