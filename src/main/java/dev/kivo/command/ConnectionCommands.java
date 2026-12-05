package dev.kivo.command;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import dev.kivo.store.Keyspace;
import java.util.List;

/** Commands about the connection itself, not the data. */
final class ConnectionCommands {
    private static final SimpleString PONG = new SimpleString("PONG");
    private static final RespArray EMPTY = new RespArray(List.of());

    private ConnectionCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("ping", -1, ConnectionCommands::ping);
        r.register("echo", 2, (args, ks) -> new BulkString(args.get(1)));
        // redis-cli sends "COMMAND DOCS" on connect to power its hints.
        // An empty array means "no docs" and keeps it happy.
        r.register("command", -1, (args, ks) -> EMPTY);
    }

    /** PING -> +PONG; PING msg -> msg as a bulk string; more args is an arity error. */
    private static RespValue ping(List<byte[]> args, Keyspace ks) {
        if (args.size() > 2) {
            return Errors.wrongArity("ping");
        }
        return args.size() == 1 ? PONG : new BulkString(args.get(1));
    }
}
