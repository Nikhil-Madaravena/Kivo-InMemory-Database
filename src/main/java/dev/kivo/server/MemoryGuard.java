package dev.kivo.server;

import dev.kivo.store.KivoDb;

/**
 * No eviction policy: when the heap is nearly full, history is trimmed first (it is the
 * only thing we can safely throw away), and if that is not enough, writes are refused with OOM.
 */
final class MemoryGuard {
    private static final double TRIM_AT = 0.85;
    private static final double REFUSE_AT = 0.95;

    private final KivoDb db;
    private volatile boolean refusing;

    MemoryGuard(KivoDb db) {
        this.db = db;
    }

    boolean refusingWrites() {
        return refusing;
    }

    static double usedFraction() {
        Runtime rt = Runtime.getRuntime();
        return (double) (rt.totalMemory() - rt.freeMemory()) / rt.maxMemory();
    }

    /** Called every tick. */
    void check() {
        double used = usedFraction();
        if (used > TRIM_AT) {
            db.history().keepOnlyNewest();
            db.compactChangeIndex();
        }
        refusing = used > REFUSE_AT;
    }
}
