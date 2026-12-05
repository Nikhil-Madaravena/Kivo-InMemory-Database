package dev.kivo.command;

import dev.kivo.protocol.ProtocolException;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Keyspace;

/** Turns one parsed request into one reply. The only entry point the network layer uses. */
public final class RequestHandler {
    private final CommandRegistry registry;
    private final Keyspace ks;

    public RequestHandler(CommandRegistry registry, Keyspace ks) {
        this.registry = registry;
        this.ks = ks;
    }

    /** @return the reply, or {@code null} when Redis sends nothing (empty request). */
    public RespValue handle(Session session, RespValue request) throws ProtocolException {
        if (!(request instanceof RespArray arr)) {
            throw new ProtocolException("expected '*', got '" + request.getClass().getSimpleName() + "'");
        }
        if (arr.isNull() || arr.items().isEmpty()) {
            return null;
        }
        try {
            return registry.dispatch(arr, ks);
        } catch (ProtocolException e) {
            throw e;
        } catch (RuntimeException bug) {
            // A bug in one command must not take down the server for everyone.
            System.err.println("kivo: command failed: " + bug);
            bug.printStackTrace();
            return new ErrorReply("ERR internal error: " + bug.getClass().getSimpleName());
        }
    }
}
