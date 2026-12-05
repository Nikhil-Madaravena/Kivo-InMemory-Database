package dev.kivo.store;

/**
 * Where "now" comes from. Production uses {@link SystemClock}; tests use a manual clock
 * they can move forward, so expiry tests run instantly and never flake.
 */
public interface Clock {
    /** Current time in Unix milliseconds. */
    long nowMs();
}
