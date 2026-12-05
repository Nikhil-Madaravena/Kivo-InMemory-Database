package dev.kivo.command;

import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import dev.kivo.store.Keyspace;
import java.util.List;

/** Commands about the connection or server, not the data. */
final class ConnectionCommands {
    private static final SimpleString PONG = new SimpleString("PONG");
    private static final RespArray EMPTY = new RespArray(List.of());

    private ConnectionCommands() {}

    static void registerAll(CommandRegistry r) {
        r.register("ping", -1, ConnectionCommands::ping);
        r.register("echo", 2, (args, ks) -> new BulkString(args.get(1)));
        // redis-cli sends "COMMAND DOCS" on connect; an empty array means "no docs".
        r.register("command", -1, (args, ks) -> EMPTY);
        // redis-benchmark asks "CONFIG GET save" / "appendonly"; an empty answer is fine.
        r.register("config", -2, (args, ks) -> Args.is(args.get(1), "get") ? EMPTY
                : new ErrorReply("ERR CONFIG " + Args.str(args.get(1)) + " is not supported"));
        r.register("select", 2, (args, ks) -> Args.longArg(args.get(1)) == 0 ? RespValue.OK
                : new ErrorReply("ERR DB index is out of range"));
        // Clients send CLIENT SETNAME / SETINFO on connect; accept and ignore.
        r.register("client", -2, (args, ks) -> RespValue.OK);
        r.register("time", 1, ConnectionCommands::time);
    }

    private static RespValue ping(List<byte[]> args, Keyspace ks) {
        if (args.size() > 2) {
            return Errors.wrongArity("ping");
        }
        return args.size() == 1 ? PONG : new BulkString(args.get(1));
    }

    private static RespValue time(List<byte[]> args, Keyspace ks) {
        long ms = ks.nowMs();
        return new RespArray(List.of(Types.bulk(Long.toString(ms / 1000)),
                Types.bulk(Long.toString((ms % 1000) * 1000))));
    }
}
