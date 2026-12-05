package dev.kivo.store;

/** A command used a key holding a different kind of value (e.g. GET on a list). */
public final class WrongTypeException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public WrongTypeException() {
        super("WRONGTYPE Operation against a key holding the wrong kind of value", null, false, false);
    }
}
