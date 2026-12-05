package dev.kivo.command;

import dev.kivo.protocol.RespValue;
import dev.kivo.store.Keyspace;
import java.util.List;

/** One command's logic. The registry has already checked the name and argument count. */
@FunctionalInterface
public interface Command {
    /**
     * @param args the whole request as raw bytes; {@code args.get(0)} is the command name
     * @return the reply (an {@code ErrorReply} for user mistakes, never an exception)
     */
    RespValue execute(List<byte[]> args, Keyspace ks);
}
