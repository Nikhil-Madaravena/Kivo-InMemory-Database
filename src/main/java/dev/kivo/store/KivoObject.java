package dev.kivo.store;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;

/**
 * A stored value. All five kinds are immutable, so an old database root can keep
 * pointing at them forever (that is what time travel relies on).
 */
public sealed interface KivoObject
        permits KivoObject.Str, KivoObject.HashObj, KivoObject.SetObj, KivoObject.ListObj, KivoObject.ZSetObj {

    /** Name used by TYPE and in WRONGTYPE checks: string, hash, set, list, zset. */
    String typeName();

    record Str(byte[] value) implements KivoObject {
        public String typeName() {
            return "string";
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Str s && Arrays.equals(value, s.value);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(value);
        }

        @Override
        public String toString() {
            return "Str[" + new String(value, StandardCharsets.ISO_8859_1) + "]";
        }
    }

    /** field -> value */
    record HashObj(Hamt<String, byte[]> fields) implements KivoObject {
        public static final HashObj EMPTY = new HashObj(Hamt.empty());

        public String typeName() {
            return "hash";
        }
    }

    /** member -> TRUE */
    record SetObj(Hamt<String, Boolean> members) implements KivoObject {
        public static final SetObj EMPTY = new SetObj(Hamt.empty());

        public String typeName() {
            return "set";
        }
    }

    record ListObj(PList<byte[]> items) implements KivoObject {
        public static final ListObj EMPTY = new ListObj(PList.empty());

        public String typeName() {
            return "list";
        }
    }

    /** Two views of the same data: member -> score for lookups, and (score, member) order for ranges. */
    record ZSetObj(Hamt<String, Double> scores, PSortedSet<ZEntry> order) implements KivoObject {
        public static final ZSetObj EMPTY = new ZSetObj(Hamt.empty(), PSortedSet.empty(ZEntry.ORDER));

        public String typeName() {
            return "zset";
        }

        public int size() {
            return scores.size();
        }

        public ZSetObj put(String member, double score) {
            Double old = scores.get(member);
            PSortedSet<ZEntry> o = order;
            if (old != null) {
                if (old == score) {
                    return this;
                }
                o = o.remove(new ZEntry(old, member));
            }
            return new ZSetObj(scores.put(member, score), o.add(new ZEntry(score, member)));
        }

        public ZSetObj remove(String member) {
            Double old = scores.get(member);
            if (old == null) {
                return this;
            }
            return new ZSetObj(scores.remove(member), order.remove(new ZEntry(old, member)));
        }
    }

    /** Sorted-set element. Ordered by score, then member bytes (like Redis). */
    record ZEntry(double score, String member) {
        public static final Comparator<ZEntry> ORDER =
                Comparator.comparingDouble(ZEntry::score).thenComparing(ZEntry::member);
    }
}
