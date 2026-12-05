package dev.kivo.command;

import dev.kivo.protocol.RespValue.ErrorReply;

/** Error replies shared by several commands. Wording matches Redis exactly. */
final class Errors {
    static final ErrorReply NOT_AN_INTEGER = new ErrorReply("ERR value is not an integer or out of range");
    static final ErrorReply NOT_A_FLOAT = new ErrorReply("ERR value is not a valid float");
    static final ErrorReply OVERFLOW = new ErrorReply("ERR increment or decrement would overflow");
    static final ErrorReply SYNTAX = new ErrorReply("ERR syntax error");
    static final ErrorReply WRONGTYPE =
            new ErrorReply("WRONGTYPE Operation against a key holding the wrong kind of value");
    static final ErrorReply NO_SUCH_KEY = new ErrorReply("ERR no such key");
    static final ErrorReply INDEX_OUT_OF_RANGE = new ErrorReply("ERR index out of range");
    static final ErrorReply OOM =
            new ErrorReply("OOM command not allowed when used memory > 'maxmemory'.");

    private Errors() {}

    static ErrorReply wrongArity(String lowerName) {
        return new ErrorReply("ERR wrong number of arguments for '" + lowerName + "' command");
    }

    static ErrorReply invalidExpire(String lowerName) {
        return new ErrorReply("ERR invalid expire time in '" + lowerName + "' command");
    }
}
