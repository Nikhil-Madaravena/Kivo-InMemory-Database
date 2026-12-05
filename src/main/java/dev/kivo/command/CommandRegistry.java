package dev.kivo.command;

import dev.kivo.protocol.ProtocolException;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.BulkString;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.store.Keyspace;
import dev.kivo.store.WrongTypeException;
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
    /** Changes data: refused under AT, logged to the AOF, refused when out of memory. */
    public static final int WRITE = 1;
    /** Time-travel / internal command: not allowed inside AT. */
    public static final int ADMIN = 2;

    /** One registered command. */
    public record Spec(String name, int arity, int flags, Command command) {
        public boolean isWrite() {
            return (flags & WRITE) != 0;
        }

        public boolean isAdmin() {
            return (flags & ADMIN) != 0;
        }
    }

    private final Map<String, Spec> commands = new HashMap<>();

    /** The registry with every built-in data command (the server adds INFO). */
    public static CommandRegistry defaults() {
        CommandRegistry r = new CommandRegistry();
        ConnectionCommands.registerAll(r);
        StringCommands.registerAll(r);
        KeyCommands.registerAll(r);
        HashCommands.registerAll(r);
        SetCommands.registerAll(r);
        ListCommands.registerAll(r);
        ZSetCommands.registerAll(r);
        TimeTravelCommands.registerAll(r);
        return r;
    }

    public void register(String name, int arity, Command c) {
        register(name, arity, 0, c);
    }

    /**
     * @param arity Redis's rule, counting the command name itself: {@code 2} means exactly
     *              2 ("GET key"); {@code -3} means at least 3 ("SET key value [options]").
     */
    public void register(String name, int arity, int flags, Command c) {
        String lower = lower(name);
        if (commands.putIfAbsent(lower, new Spec(lower, arity, flags, c)) != null) {
            throw new IllegalArgumentException("duplicate command: " + name);
        }
    }

    public Spec lookup(byte[] rawName) {
        return commands.get(lower(Args.str(rawName)));
    }

    public List<String> names() {
        return new ArrayList<>(commands.keySet());
    }

    /** Converts a request to raw args. Every item must be a bulk string, as in Redis. */
    public static List<byte[]> toArgs(RespArray request) throws ProtocolException {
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
        return args;
    }

    public RespValue dispatch(RespArray request, Keyspace ks) throws ProtocolException {
        return execute(toArgs(request), ks);
    }

    /** Name and arity checks only. @return the error reply, or null if the command may run. */
    public ErrorReply check(List<byte[]> args) {
        Spec s = lookup(args.get(0));
        if (s == null) {
            return unknownCommand(Args.str(args.get(0)), args);
        }
        int n = args.size();
        boolean arityOk = s.arity() >= 0 ? n == s.arity() : n >= -s.arity();
        return arityOk ? null : Errors.wrongArity(s.name());
    }

    public RespValue execute(List<byte[]> args, Keyspace ks) {
        ErrorReply err = check(args);
        if (err != null) {
            return err;
        }
        try {
            return lookup(args.get(0)).command().execute(args, ks);
        } catch (WrongTypeException e) {
            return Errors.WRONGTYPE;
        } catch (CommandError e) {
            return e.reply();
        }
    }

    /**
     * Locale.ROOT matters: with the default locale on a Turkish machine,
     * "INCR".toLowerCase() is "ıncr" (dotless i) and the lookup would fail.
     */
    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    /** Redis's exact format: {@code ERR unknown command 'FOO', with args beginning with: 'a' } */
    static ErrorReply unknownCommand(String rawName, List<byte[]> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < args.size() && sb.length() < 128; i++) {
            String arg = Args.str(args.get(i));
            int room = 128 - sb.length();
            sb.append('\'').append(arg, 0, Math.min(arg.length(), room)).append("' ");
        }
        String name = rawName.substring(0, Math.min(rawName.length(), 128));
        String msg = "ERR unknown command '" + name + "', with args beginning with: " + sb;
        // Client-chosen bytes: a CR or LF would break the reply framing, so (like Redis) blank them.
        return new ErrorReply(msg.replace('\r', ' ').replace('\n', ' '));
    }

    private static char typeChar(RespValue v) {
        if (v instanceof RespValue.SimpleString) return '+';
        if (v instanceof RespValue.ErrorReply) return '-';
        if (v instanceof RespValue.IntegerReply) return ':';
        if (v instanceof RespValue.RespArray) return '*';
        return '$';
    }
}
