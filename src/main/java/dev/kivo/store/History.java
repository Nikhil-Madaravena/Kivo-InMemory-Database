package dev.kivo.store;

import java.util.ArrayList;
import java.util.List;

/**
 * Every committed version of the database, oldest first, in a growable ring buffer.
 * One entry per write: (lsn, time, root). Times never go backwards, so both lsn and time
 * are sorted and can be binary-searched.
 *
 * <p>Written only by the event loop; read also by the snapshot and admin threads, so every
 * method is synchronized (cheap: no contention on the hot path worth worrying about).
 */
public final class History {

    /** One committed state. {@code lsn} = log sequence number, starting at 0 for the empty db. */
    public record Version(long lsn, long timeMs, Root root) {}

    private final int maxEntries;
    private Version[] ring = new Version[16];
    private int head;
    private int count;

    public History(int maxEntries, Version first) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be >= 1");
        }
        this.maxEntries = maxEntries;
        append(first);
    }

    private Version get(int i) {
        return ring[(head + i) % ring.length];
    }

    public synchronized void append(Version v) {
        if (count == maxEntries) {
            dropOldest();
        }
        if (count == ring.length) {
            Version[] bigger = new Version[(int) Math.min((long) ring.length * 2, maxEntries)];
            for (int i = 0; i < count; i++) {
                bigger[i] = get(i);
            }
            ring = bigger;
            head = 0;
        }
        ring[(head + count) % ring.length] = v;
        count++;
    }

    private void dropOldest() {
        ring[head] = null; // let the GC free the old root's unshared nodes
        head = (head + 1) % ring.length;
        count--;
    }

    public synchronized int size() {
        return count;
    }

    public synchronized Version oldest() {
        return get(0);
    }

    public synchronized Version newest() {
        return get(count - 1);
    }

    /** The version that was current at {@code timeMs}, or null if that is before the oldest kept. */
    public synchronized Version atTime(long timeMs) {
        int lo = 0;
        int hi = count - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (get(mid).timeMs() <= timeMs) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found < 0 ? null : get(found);
    }

    /** The version with exactly this lsn, or null if it is not kept. */
    public synchronized Version byLsn(long lsn) {
        int lo = 0;
        int hi = count - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long l = get(mid).lsn();
            if (l == lsn) {
                return get(mid);
            }
            if (l < lsn) {
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return null;
    }

    /**
     * Drops versions older than {@code cutoffMs}, but always keeps the one that was current at the
     * cutoff, so {@code AT <cutoff>} still has an answer. @return how many were dropped.
     */
    public synchronized int trimBefore(long cutoffMs) {
        int dropped = 0;
        while (count > 1 && get(1).timeMs() <= cutoffMs) {
            dropOldest();
            dropped++;
        }
        return dropped;
    }

    /** Memory emergency: forget everything except the newest version. */
    public synchronized int keepOnlyNewest() {
        int dropped = 0;
        while (count > 1) {
            dropOldest();
            dropped++;
        }
        return dropped;
    }

    /** Starts over from one version (used when loading a snapshot). */
    public synchronized void reset(Version base) {
        ring = new Version[16];
        head = 0;
        count = 0;
        append(base);
    }

    /** Up to {@code max} versions spread evenly over the history, always including first and last. */
    public synchronized List<Version> sample(int max) {
        List<Version> out = new ArrayList<>();
        if (count <= max) {
            for (int i = 0; i < count; i++) {
                out.add(get(i));
            }
            return out;
        }
        for (int s = 0; s < max; s++) {
            out.add(get((int) ((long) s * (count - 1) / (max - 1))));
        }
        return out;
    }
}
