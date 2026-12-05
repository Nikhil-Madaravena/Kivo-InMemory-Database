package dev.kivo.command;

import dev.kivo.protocol.RespValue.ErrorReply;

/** Error replies shared by several commands. Wording matches Redis exactly. */
final class Errors {
    static final ErrorReply NOT_AN_INTEGER = new ErrorReply("ERR value is not an integer or out of range");
    static final ErrorReply OVERFLOW = new ErrorReply("ERR increment or decrement would overflow");
    static final ErrorReply SYNTAX = new ErrorReply("ERR syntax error");

    private Errors() {}

    static ErrorReply wrongArity(String lowerName) {
        return new ErrorReply("ERR wrong number of arguments for '" + lowerName + "' command");
    }
}
