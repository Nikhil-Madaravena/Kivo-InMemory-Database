package dev.kivo.command;

import java.util.ArrayList;
import java.util.List;

/** Per-connection command state (the MULTI queue). Used only on the loop thread. */
public final class Session {
    private final long id;
    private List<List<byte[]>> queued;
    private boolean dirty;

    public Session(long id) {
        this.id = id;
    }

    public long id() {
        return id;
    }

    boolean inMulti() {
        return queued != null;
    }

    void beginMulti() {
        queued = new ArrayList<>();
        dirty = false;
    }

    void queue(List<byte[]> args) {
        queued.add(args);
    }

    /** A queued command had an error (unknown, wrong arity): EXEC must refuse. */
    void markDirty() {
        dirty = true;
    }

    boolean isDirty() {
        return dirty;
    }

    List<List<byte[]>> endMulti() {
        List<List<byte[]>> q = queued;
        queued = null;
        dirty = false;
        return q;
    }
}
