package dev.kivo.store;

import java.util.Comparator;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Persistent treap nodes and the two operations everything else is built from: split and merge.
 *
 * <p>A treap is a binary search tree (ordered by key or by position) that is also a heap on a
 * random priority. The random priorities keep it balanced in expectation, O(log n) depth,
 * without rotations bookkeeping. Each node stores its subtree size so we can find
 * "the i-th element" and "the rank of x" in O(log n).
 *
 * <p>Persistent: split and merge never modify a node; they build new nodes along one path
 * and share the rest.
 */
final class Treap {
    private Treap() {}

    static final class Node<T> {
        final T value;
        final int prio;
        final int size;
        final Node<T> left;
        final Node<T> right;

        Node(T value, int prio, Node<T> left, Node<T> right) {
            this.value = value;
            this.prio = prio;
            this.left = left;
            this.right = right;
            this.size = 1 + size(left) + size(right);
        }

        Node<T> with(Node<T> l, Node<T> r) {
            return (l == left && r == right) ? this : new Node<>(value, prio, l, r);
        }
    }

    record Pair<T>(Node<T> left, Node<T> right) {}

    static <T> Node<T> leaf(T value) {
        return new Node<>(value, ThreadLocalRandom.current().nextInt(), null, null);
    }

    static int size(Node<?> n) {
        return n == null ? 0 : n.size;
    }

    /** Joins two treaps where every element of {@code a} comes before every element of {@code b}. */
    static <T> Node<T> merge(Node<T> a, Node<T> b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        if (a.prio > b.prio) {
            return a.with(a.left, merge(a.right, b));
        }
        return b.with(merge(a, b.left), b.right);
    }

    /** Splits by position: the first {@code k} elements, and the rest. */
    static <T> Pair<T> splitAt(Node<T> n, int k) {
        if (n == null) {
            return new Pair<>(null, null);
        }
        int ls = size(n.left);
        if (k <= ls) {
            Pair<T> p = splitAt(n.left, k);
            return new Pair<>(p.left(), n.with(p.right(), n.right));
        }
        Pair<T> p = splitAt(n.right, k - ls - 1);
        return new Pair<>(n.with(n.left, p.left()), p.right());
    }

    /** Splits by key: elements {@code < key} (or {@code <= key} if inclusive) go left. */
    static <T> Pair<T> split(Node<T> n, T key, Comparator<? super T> cmp, boolean leftInclusive) {
        if (n == null) {
            return new Pair<>(null, null);
        }
        int c = cmp.compare(n.value, key);
        if (c < 0 || (leftInclusive && c == 0)) {
            Pair<T> p = split(n.right, key, cmp, leftInclusive);
            return new Pair<>(n.with(n.left, p.left()), p.right());
        }
        Pair<T> p = split(n.left, key, cmp, leftInclusive);
        return new Pair<>(p.left(), n.with(p.right(), n.right));
    }

    static <T> T get(Node<T> n, int index) {
        while (n != null) {
            int ls = size(n.left);
            if (index < ls) {
                n = n.left;
            } else if (index == ls) {
                return n.value;
            } else {
                index -= ls + 1;
                n = n.right;
            }
        }
        throw new IndexOutOfBoundsException();
    }

    /** In-order walk of positions [from, to]; stops early when {@code visit} returns false. */
    static <T> boolean walk(Node<T> n, int offset, int from, int to, java.util.function.Predicate<T> visit) {
        if (n == null) {
            return true;
        }
        int ls = size(n.left);
        int me = offset + ls;
        if (from < me && !walk(n.left, offset, from, to, visit)) {
            return false;
        }
        if (me >= from && me <= to && !visit.test(n.value)) {
            return false;
        }
        if (to > me) {
            return walk(n.right, me + 1, from, to, visit);
        }
        return true;
    }
}
