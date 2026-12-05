package dev.kivo.command;

/** Per-connection command state (MULTI queue etc.). Lives in the Connection, used only on the loop thread. */
public final class Session {
    private final long id;

    public Session(long id) {
        this.id = id;
    }

    public long id() {
        return id;
    }
}
