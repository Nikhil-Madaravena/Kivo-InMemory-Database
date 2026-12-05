package dev.kivo.command;

import dev.kivo.protocol.ProtocolException;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Keyspace;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Name to handler. Does the checks every command needs (does it exist, right number of
 * arguments) once, here, so the handlers only contain their own logic.
 */
public final class CommandRegistry {

    private record Entry(String name, int arity, Command command) {}

    private final Map<String, Entry> commands = new HashMap<>();

    /** The registry with every built-in command. */
    public static CommandRegistry defaults() {
        CommandRegistry r = new CommandRegistry();
        ConnectionCommands.registerAll(r);
        StringCommands.registerAll(r);
        return r;
    }

    /**
     * @param arity Redis's rule, counting the command name itself: {@code 2} means exactly
     *              2 ("GET key"); {@code -3} means at least 3 ("SET key value [options]").
     */
    public void register(String name, int arity, Command c) {
        String lower = lower(name);
        if (commands.putIfAbsent(lower, new Entry(lower, arity, c)) != null) {
            throw new IllegalArgumentException("duplicate command: " + name);
        }
    }

    /**
     * Runs one request.
     *
     * @param request a non-empty array; the event loop skips empty and null arrays
     *                (Redis ignores them without replying)
     * @throws ProtocolException if an item is not a bulk string (a client bug; Redis closes the connection)
     */
    public RespValue dispatch(RespArray request, Keyspace ks) throws ProtocolException {
        if (request.isNull() || request.items().isEmpty()) {
            throw new IllegalArgumentException("empty request; the caller must skip it");
        }
        List<byte[]> args = new ArrayList<>(request.items().size());
        for (RespValue item : request.items()) {
            if (!(item instanceof BulkString b) || b.isNull()) {
                throw new ProtocolException("expected '$', got '" + typeChar(item) + "'");
            }
            args.add(b.value());
        }

        String rawName = Args.str(args.get(0));
        Entry e = commands.get(lower(rawName));
        if (e == null) {
            return unknownCommand(rawName, args);
        }
        int n = args.size();
        boolean arityOk = e.arity() >= 0 ? n == e.arity() : n >= -e.arity();
        if (!arityOk) {
            return Errors.wrongArity(e.name());
        }
        return e.command().execute(args, ks);
    }

    /**
     * Locale.ROOT matters: with the default locale on a Turkish machine,
     * "INCR".toLowerCase() is "ıncr" (dotless i) and the lookup would fail.
     */
    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    /**
     * Redis's exact format: {@code ERR unknown command 'FOO', with args beginning with: 'a' 'b' }
     * (note the trailing space). Each part is cut to keep the error short.
     */
    private static ErrorReply unknownCommand(String rawName, List<byte[]> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < args.size() && sb.length() < 128; i++) {
            String arg = Args.str(args.get(i));
            int room = 128 - sb.length();
            sb.append('\'').append(arg, 0, Math.min(arg.length(), room)).append("' ");
        }
        String name = rawName.substring(0, Math.min(rawName.length(), 128));
        String msg = "ERR unknown command '" + name + "', with args beginning with: " + sb;
        // The client chose these bytes. A CR or LF in them would break the reply's framing,
        // so (like Redis) replace them with spaces.
        return new ErrorReply(msg.replace('\r', ' ').replace('\n', ' '));
    }

    private static char typeChar(RespValue v) {
        if (v instanceof RespValue.SimpleString) return '+';
        if (v instanceof RespValue.ErrorReply) return '-';
        if (v instanceof RespValue.IntegerReply) return ':';
        if (v instanceof RespValue.RespArray) return '*';
        return '$'; // only a null bulk string gets here
    }
}
