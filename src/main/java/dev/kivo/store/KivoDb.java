package dev.kivo.store;

import dev.kivo.store.History.Version;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * The time-travel keyspace.
 *
 * <p>Commands write to a {@code working} root (each write path-copies the HAMT, O(log n)).
 * After each command (or each EXEC) the request handler calls {@link #commit()}: if the root
 * changed, it becomes a new {@link Version} with the next lsn, is appended to {@link History},
 * and is published as {@link #current()}. So one command = one history entry, and a command
 * that throws half-way can be undone with {@link #abort()} by simply dropping {@code working}.
 *
 * <p>Event-loop thread only, except {@link #current()}, {@link #history()} and
 * {@link #changesOf(String)}, which other threads may read.
 */
public final class KivoDb implements Keyspace {

    /** Told about every commit, e.g. the AOF writer and the admin change feed. */
    public interface CommitListener {
        /**
         * @param effects the commands to log for this version (deterministic form)
         * @param changedKeys keys whose value or expiry may have changed
         */
        void onCommit(Version v, List<List<byte[]>> effects, Set<String> changedKeys);
    }

    private final Clock clock;
    private final History history;
    private volatile Version current;
    private Root working;
    private long replayTimeMs = -1;

    private final Set<String> dirty = new LinkedHashSet<>();
    private final List<List<byte[]>> pendingLog = new ArrayList<>();
    private List<List<byte[]>> logOverride;
    /** key -> lsns at which it changed, oldest first (for HISTORY). Guarded by itself. */
    private final Map<String, Deque<Long>> changeIndex = new HashMap<>();
    private final List<CommitListener> listeners = new CopyOnWriteArrayList<>();

    public KivoDb(Clock clock, int maxHistoryEntries) {
        this.clock = clock;
        Version first = new Version(0, clock.nowMs(), Root.EMPTY);
        this.history = new History(maxHistoryEntries, first);
        this.current = first;
        this.working = Root.EMPTY;
    }

    public void addListener(CommitListener l) {
        listeners.add(l);
    }

    public void removeListener(CommitListener l) {
        listeners.remove(l);
    }

    public History history() {
        return history;
    }

    /** The last committed version. Safe from any thread. */
    public Version current() {
        return current;
    }

    // ---- Keyspace -----------------------------------------------------------------------

    @Override
    public long nowMs() {
        return replayTimeMs >= 0 ? replayTimeMs : clock.nowMs();
    }

    @Override
    public Entry entry(String key) {
        Entry e = working.get(key);
        // Lazy expiry without mutating: an expired key simply reads as missing. No tombstone
        // write is needed, and past versions stay correct for AT.
        return e == null || e.isExpired(nowMs()) ? null : e;
    }

    @Override
    public void put(String key, KivoObject value, long expiresAtMs) {
        working = working.put(key, new Entry(value, expiresAtMs));
        dirty.add(key);
    }

    @Override
    public boolean delete(String key) {
        if (entry(key) == null) {
            return false;
        }
        working = working.remove(key);
        dirty.add(key);
        return true;
    }

    @Override
    public boolean setExpiresAt(String key, long expiresAtMs) {
        Entry e = entry(key);
        if (e == null) {
            return false;
        }
        put(key, e.value(), expiresAtMs);
        return true;
    }

    @Override
    public int size() {
        return working.size();
    }

    @Override
    public void forEachLive(BiConsumer<String, Entry> action) {
        long now = nowMs();
        working.keys().forEach((k, e) -> {
            if (!e.isExpired(now)) {
                action.accept(k, e);
            }
        });
    }

    @Override
    public void clear() {
        dirty.addAll(working.keys().keys());
        working = Root.EMPTY;
    }

    // ---- raw writes used by time travel and AOF replay ------------------------------------

    /** Physically sets or removes ({@code e == null}) a key, ignoring expiry. */
    public void applyRaw(String key, Entry e) {
        working = e == null ? working.remove(key) : working.put(key, e);
        dirty.add(key);
    }

    /** Makes {@code target} the working root (ROLLBACK). Records which keys differ. */
    public void replaceRoot(Root target) {
        Hamt.diff(working.keys(), target.keys(), (k, before, after) -> dirty.add(k));
        working = target;
    }

    public Root workingRoot() {
        return working;
    }

    // ---- commit protocol ----------------------------------------------------------------

    /** Called after each write command: remembers what to log for it. */
    public void noteCommand(List<byte[]> args) {
        if (logOverride != null) {
            pendingLog.addAll(logOverride);
            logOverride = null;
        } else {
            pendingLog.add(args);
        }
    }

    /**
     * Called by a command whose own arguments would not replay to the same result
     * (random choice, or something that depends on history): log these effects instead.
     */
    public void logInstead(List<List<byte[]>> effects) {
        logOverride = new ArrayList<>(effects);
    }

    /** Publishes the working root as a new version if it changed. @return it, or null. */
    public Version commit() {
        Version prev = current;
        if (working == prev.root()) {
            resetPending();
            return null;
        }
        long time = Math.max(prev.timeMs(), nowMs()); // time never runs backwards
        Version v = new Version(prev.lsn() + 1, time, working);
        history.append(v);
        current = v;
        long oldestLsn = history.oldest().lsn();
        synchronized (changeIndex) {
            for (String k : dirty) {
                Deque<Long> d = changeIndex.computeIfAbsent(k, x -> new ArrayDeque<>());
                d.addLast(v.lsn());
                while (!d.isEmpty() && d.peekFirst() < oldestLsn) {
                    d.pollFirst();
                }
            }
        }
        if (!listeners.isEmpty()) {
            List<List<byte[]>> effects = List.copyOf(pendingLog);
            Set<String> changed = Set.copyOf(dirty);
            for (CommitListener l : listeners) {
                l.onCommit(v, effects, changed);
            }
        }
        resetPending();
        return v;
    }

    /** Throws away uncommitted changes (a command failed half-way). */
    public void abort() {
        working = current.root();
        resetPending();
    }

    private void resetPending() {
        dirty.clear();
        pendingLog.clear();
        logOverride = null;
    }

    // ---- time travel queries ------------------------------------------------------------

    /** lsns at which {@code key} changed that are still in history, oldest first. Any thread. */
    public List<Long> changesOf(String key) {
        long oldest = history.oldest().lsn();
        List<Long> out = new ArrayList<>();
        synchronized (changeIndex) {
            Deque<Long> d = changeIndex.get(key);
            if (d != null) {
                for (long l : d) {
                    if (l >= oldest) {
                        out.add(l);
                    }
                }
            }
        }
        return out;
    }

    // ---- housekeeping (called from timer ticks) ------------------------------------------

    /**
     * Active expiry: removes up to {@code maxKeys} keys whose time has passed, smallest expiry
     * first (the root's expiry index makes this O(log n) per key, no sampling needed).
     * It is not a new version: expired keys are already invisible, this only frees memory.
     * @return keys removed
     */
    public int activeExpire(int maxKeys) {
        if (working != current.root()) {
            return 0; // never mix with an uncommitted command
        }
        long now = nowMs();
        Root r = working;
        int removed = 0;
        Root.ExpiryKey next;
        while (removed < maxKeys && (next = r.expiries().first()) != null && next.atMs() <= now) {
            r = r.remove(next.key());
            removed++;
        }
        if (removed > 0) {
            working = r;
            Version c = current;
            current = new Version(c.lsn(), c.timeMs(), r);
        }
        return removed;
    }

    /** Retention: drops versions older than {@code cutoffMs} (keeping the boundary one). */
    public int trimHistoryBefore(long cutoffMs) {
        return history.trimBefore(cutoffMs);
    }

    /** Removes change-index entries that point before the oldest kept version. O(keys). */
    public void compactChangeIndex() {
        long oldest = history.oldest().lsn();
        synchronized (changeIndex) {
            Iterator<Map.Entry<String, Deque<Long>>> it = changeIndex.entrySet().iterator();
            while (it.hasNext()) {
                Deque<Long> d = it.next().getValue();
                while (!d.isEmpty() && d.peekFirst() < oldest) {
                    d.pollFirst();
                }
                if (d.isEmpty()) {
                    it.remove();
                }
            }
        }
    }

    // ---- loading ------------------------------------------------------------------------

    /** Starts from a loaded snapshot: history = just this version. */
    public void restoreBase(Version base) {
        history.reset(base);
        current = base;
        working = base.root();
        resetPending();
        synchronized (changeIndex) {
            changeIndex.clear();
        }
    }

    /** While replaying the AOF, "now" is the recorded time of the record being replayed. */
    public void setReplayTime(long timeMs) {
        this.replayTimeMs = timeMs;
    }

    public void clearReplayTime() {
        this.replayTimeMs = -1;
    }
}
