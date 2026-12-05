package dev.kivo.store;

/** A clock that only moves when a test tells it to. */
public final class ManualClock implements Clock {
    private long now;

    public ManualClock(long startMs) {
        this.now = startMs;
    }

    @Override
    public long nowMs() {
        return now;
    }

    public void advance(long ms) {
        now += ms;
    }
}
