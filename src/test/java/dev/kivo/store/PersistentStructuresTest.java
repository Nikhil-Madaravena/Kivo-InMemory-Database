package dev.kivo.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Property tests: thousands of random operations, checked step by step against the JDK's
 * mutable collections, plus checks that old versions never change.
 */
class PersistentStructuresTest {

    /** A key type whose hash collides on purpose, to exercise collision nodes. */
    private record BadHash(int id) {
        @Override
        public int hashCode() {
            return id % 7;
        }
    }

    @Test void hamtBehavesLikeHashMap() {
        for (long seed = 0; seed < 20; seed++) {
            Random rnd = new Random(seed);
            Hamt<String, Integer> h = Hamt.empty();
            Map<String, Integer> ref = new HashMap<>();
            for (int op = 0; op < 5_000; op++) {
                String k = "k" + rnd.nextInt(800);
                if (rnd.nextInt(3) == 0) {
                    h = h.remove(k);
                    ref.remove(k);
                } else {
                    int v = rnd.nextInt();
                    h = h.put(k, v);
                    ref.put(k, v);
                }
                assertThat(h.size()).isEqualTo(ref.size());
            }
            Map<String, Integer> listed = new HashMap<>();
            h.forEach(listed::put);
            assertThat(listed).isEqualTo(ref);
            for (int i = 0; i < 800; i++) {
                assertThat(h.get("k" + i)).isEqualTo(ref.get("k" + i));
            }
        }
    }

    @Test void hamtHandlesFullHashCollisions() {
        Hamt<BadHash, Integer> h = Hamt.empty();
        Map<BadHash, Integer> ref = new HashMap<>();
        Random rnd = new Random(1);
        for (int op = 0; op < 3_000; op++) {
            BadHash k = new BadHash(rnd.nextInt(60));
            if (rnd.nextBoolean()) {
                h = h.remove(k);
                ref.remove(k);
            } else {
                h = h.put(k, op);
                ref.put(k, op);
            }
            assertThat(h.size()).isEqualTo(ref.size());
        }
        for (int i = 0; i < 60; i++) {
            assertThat(h.get(new BadHash(i))).isEqualTo(ref.get(new BadHash(i)));
        }
    }

    @Test void oldVersionsNeverChange() {
        Hamt<String, Integer> v1 = Hamt.empty();
        for (int i = 0; i < 1000; i++) {
            v1 = v1.put("k" + i, i);
        }
        Hamt<String, Integer> v2 = v1.put("k5", -5).remove("k6").put("new", 1);
        assertThat(v1.get("k5")).isEqualTo(5);
        assertThat(v1.get("k6")).isEqualTo(6);
        assertThat(v1.containsKey("new")).isFalse();
        assertThat(v1.size()).isEqualTo(1000);
        assertThat(v2.size()).isEqualTo(1000);
        assertThat(v1.put("k1", v1.get("k1"))).isSameAs(v1); // no-op put returns the same map
    }

    @Test void hamtDiffMatchesBruteForce() {
        Random rnd = new Random(7);
        Hamt<String, Integer> a = Hamt.empty();
        for (int i = 0; i < 2000; i++) {
            a = a.put("k" + i, i);
        }
        for (int round = 0; round < 20; round++) {
            Hamt<String, Integer> b = a;
            for (int j = 0; j < 30; j++) {
                String k = "k" + rnd.nextInt(2500);
                b = rnd.nextBoolean() ? b.put(k, rnd.nextInt()) : b.remove(k);
            }
            Set<String> expected = new HashSet<>();
            for (int i = 0; i < 2500; i++) {
                String k = "k" + i;
                if (!java.util.Objects.equals(a.get(k), b.get(k))) {
                    expected.add(k);
                }
            }
            Set<String> got = new HashSet<>();
            Hamt.diff(a, b, (k, x, y) -> got.add(k));
            assertThat(got).isEqualTo(expected);
        }
    }

    @Test void plistBehavesLikeArrayList() {
        Random rnd = new Random(3);
        PList<Integer> l = PList.empty();
        List<Integer> ref = new ArrayList<>();
        for (int op = 0; op < 5_000; op++) {
            int choice = rnd.nextInt(6);
            if (choice == 0) {
                l = l.pushFront(op);
                ref.add(0, op);
            } else if (choice == 1) {
                l = l.pushBack(op);
                ref.add(op);
            } else if (choice == 2 && !ref.isEmpty()) {
                int i = rnd.nextInt(ref.size());
                l = l.removeAt(i);
                ref.remove(i);
            } else if (choice == 3) {
                int i = rnd.nextInt(ref.size() + 1);
                l = l.insertAt(i, op);
                ref.add(i, op);
            } else if (choice == 4 && !ref.isEmpty()) {
                int i = rnd.nextInt(ref.size());
                l = l.set(i, -op);
                ref.set(i, -op);
            } else if (!ref.isEmpty()) {
                int i = rnd.nextInt(ref.size());
                assertThat(l.get(i)).isEqualTo(ref.get(i));
            }
            assertThat(l.size()).isEqualTo(ref.size());
        }
        assertThat(l.toList()).isEqualTo(ref);
        assertThat(l.range(10, 20)).isEqualTo(ref.subList(10, 21));
    }

    @Test void sortedSetBehavesLikeTreeSet() {
        Random rnd = new Random(5);
        PSortedSet<Integer> s = PSortedSet.empty(Integer::compare);
        TreeSet<Integer> ref = new TreeSet<>();
        for (int op = 0; op < 5_000; op++) {
            int v = rnd.nextInt(1000);
            if (rnd.nextInt(3) == 0) {
                s = s.remove(v);
                ref.remove(v);
            } else {
                s = s.add(v);
                ref.add(v);
            }
            assertThat(s.size()).isEqualTo(ref.size());
        }
        assertThat(s.toList()).isEqualTo(new ArrayList<>(ref));
        assertThat(s.first()).isEqualTo(ref.first());
        List<Integer> sorted = new ArrayList<>(ref);
        for (int i = 0; i < sorted.size(); i += 17) {
            assertThat(s.get(i)).isEqualTo(sorted.get(i));
            assertThat(s.rank(sorted.get(i))).isEqualTo(i);
        }
        List<Integer> from500 = new ArrayList<>();
        s.forEachFrom(500, v -> v < 600 && from500.add(v));
        assertThat(from500).isEqualTo(new ArrayList<>(ref.subSet(500, 600)));
    }

    @Test void historyFindsVersionsByTimeAndLsn() {
        History h = new History(1000, new History.Version(0, 100, Root.EMPTY));
        for (int i = 1; i <= 50; i++) {
            h.append(new History.Version(i, 100 + i * 10, Root.EMPTY));
        }
        assertThat(h.atTime(99)).isNull();
        assertThat(h.atTime(100).lsn()).isEqualTo(0);
        assertThat(h.atTime(155).lsn()).isEqualTo(5);
        assertThat(h.atTime(10_000).lsn()).isEqualTo(50);
        assertThat(h.byLsn(33).timeMs()).isEqualTo(430);
        h.trimBefore(255); // keeps the version current at 255 (lsn 15, time 250)
        assertThat(h.oldest().lsn()).isEqualTo(15);
        assertThat(h.atTime(255).lsn()).isEqualTo(15);
    }

    @Test void historyCapsEntries() {
        History h = new History(10, new History.Version(0, 0, Root.EMPTY));
        for (int i = 1; i <= 100; i++) {
            h.append(new History.Version(i, i, Root.EMPTY));
        }
        assertThat(h.size()).isEqualTo(10);
        assertThat(h.oldest().lsn()).isEqualTo(91);
        assertThat(h.newest().lsn()).isEqualTo(100);
    }
}
