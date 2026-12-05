package dev.kivo.command;

import dev.kivo.command.CommandRegistry.Spec;
import dev.kivo.protocol.ProtocolException;
import dev.kivo.protocol.RespValue;
import dev.kivo.protocol.RespValue.ErrorReply;
import dev.kivo.protocol.RespValue.RespArray;
import dev.kivo.protocol.RespValue.SimpleString;
import dev.kivo.store.KivoDb;
import dev.kivo.store.RootView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Turns one parsed request into one reply. The only entry point the network layer uses.
 *
 * <p>Handles what needs more than one command's view: MULTI/EXEC/DISCARD (per-connection
 * queue, one history entry for the whole transaction), the AT prefix (run a read command
 * against a past root), and the commit after every command.
 */
public final class RequestHandler {
    private static final SimpleString QUEUED = new SimpleString("QUEUED");

    private final CommandRegistry registry;
    private final KivoDb db;
    private final BooleanSupplier outOfMemory;
    private long commandsProcessed;

    public RequestHandler(CommandRegistry registry, KivoDb db, BooleanSupplier outOfMemory) {
        this.registry = registry;
        this.db = db;
        this.outOfMemory = outOfMemory;
    }

    public RequestHandler(CommandRegistry registry, KivoDb db) {
        this(registry, db, () -> false);
    }

    public CommandRegistry registry() {
        return registry;
    }

    public long commandsProcessed() {
        return commandsProcessed;
    }

    /** @return the reply, or {@code null} when Redis sends nothing (empty request). */
    public RespValue handle(Session session, RespValue request) throws ProtocolException {
        if (!(request instanceof RespArray arr)) {
            throw new ProtocolException("expected '*', got something else");
        }
        if (arr.isNull() || arr.items().isEmpty()) {
            return null;
        }
        List<byte[]> args = CommandRegistry.toArgs(arr);
        commandsProcessed++;
        String name = Args.lower(args.get(0));

        if (session.inMulti()) {
            switch (name) {
                case "exec":
                    return exec(session);
                case "discard":
                    session.endMulti();
                    return RespValue.OK;
                case "multi":
                    return new ErrorReply("ERR MULTI calls can not be nested");
                default:
                    ErrorReply err = name.equals("at") ? null : registry.check(args);
                    if (err != null) {
                        session.markDirty();
                        return err;
                    }
                    session.queue(args);
                    return QUEUED;
            }
        }
        switch (name) {
            case "multi":
                if (args.size() != 1) {
                    return Errors.wrongArity("multi");
                }
                session.beginMulti();
                return RespValue.OK;
            case "exec":
                return new ErrorReply("ERR EXEC without MULTI");
            case "discard":
                return new ErrorReply("ERR DISCARD without MULTI");
            default:
                RespValue reply = run(args);
                db.commit();
                return reply;
        }
    }

    /** All queued commands run back to back (nothing else can interleave: one thread), one commit. */
    private RespValue exec(Session session) {
        boolean dirty = session.isDirty();
        List<List<byte[]>> queued = session.endMulti();
        if (dirty) {
            return new ErrorReply("EXECABORT Transaction discarded because of previous errors.");
        }
        List<RespValue> replies = new ArrayList<>(queued.size());
        for (List<byte[]> args : queued) {
            replies.add(run(args));
        }
        db.commit();
        return new RespArray(replies);
    }

    /** Runs one command against the working root without committing. */
    private RespValue run(List<byte[]> args) {
        if (Args.lower(args.get(0)).equals("at")) {
            return at(args);
        }
        Spec spec = registry.lookup(args.get(0));
        boolean write = spec != null && spec.isWrite();
        if (write && outOfMemory.getAsBoolean()) {
            return Errors.OOM;
        }
        try {
            RespValue reply = registry.execute(args, db);
            if (write) {
                db.noteCommand(args);
            }
            return reply;
        } catch (RuntimeException bug) {
            // A bug in one command must not take down the server, or leave half its changes behind.
            db.abort();
            System.err.println("kivo: command failed: " + bug);
            bug.printStackTrace();
            return new ErrorReply("ERR internal error: " + bug.getClass().getSimpleName());
        }
    }

    /** AT <time> <read command...>: the normal command code, run against a past root. */
    private RespValue at(List<byte[]> args) {
        if (args.size() < 3) {
            return Errors.wrongArity("at");
        }
        List<byte[]> inner = args.subList(2, args.size());
        Spec spec = registry.lookup(inner.get(0));
        if (spec == null) {
            return CommandRegistry.unknownCommand(Args.str(inner.get(0)), inner);
        }
        if (spec.isWrite() || spec.isAdmin()) {
            return new ErrorReply("ERR AT can only run read commands, not '" + spec.name() + "'");
        }
        try {
            TimeSpec t = TimeSpec.resolve(Args.str(args.get(1)), db);
            return registry.execute(new ArrayList<>(inner), new RootView(t.version().root(), t.atMs()));
        } catch (CommandError e) {
            return e.reply();
        }
    }
}
