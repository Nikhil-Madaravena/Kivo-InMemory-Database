package dev.kivo.store;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/** Persistent sorted set (keyed treap with subtree sizes): add, remove, rank, i-th, range scans. */
public final class PSortedSet<T> {
    private final Treap.Node<T> root;
    private final Comparator<? super T> cmp;

    private PSortedSet(Treap.Node<T> root, Comparator<? super T> cmp) {
        this.root = root;
        this.cmp = cmp;
    }

    public static <T> PSortedSet<T> empty(Comparator<? super T> cmp) {
        return new PSortedSet<>(null, cmp);
    }

    public int size() {
        return Treap.size(root);
    }

    public boolean isEmpty() {
        return root == null;
    }

    public boolean contains(T v) {
        Treap.Node<T> n = root;
        while (n != null) {
            int c = cmp.compare(v, n.value);
            if (c == 0) {
                return true;
            }
            n = c < 0 ? n.left : n.right;
        }
        return false;
    }

    public PSortedSet<T> add(T v) {
        if (contains(v)) {
            return this;
        }
        Treap.Pair<T> p = Treap.split(root, v, cmp, false);
        return new PSortedSet<>(Treap.merge(Treap.merge(p.left(), Treap.leaf(v)), p.right()), cmp);
    }

    public PSortedSet<T> remove(T v) {
        if (!contains(v)) {
            return this;
        }
        Treap.Pair<T> lt = Treap.split(root, v, cmp, false);
        Treap.Pair<T> eq = Treap.split(lt.right(), v, cmp, true);
        return new PSortedSet<>(Treap.merge(lt.left(), eq.right()), cmp);
    }

    /** Smallest element, or null. */
    public T first() {
        Treap.Node<T> n = root;
        if (n == null) {
            return null;
        }
        while (n.left != null) {
            n = n.left;
        }
        return n.value;
    }

    public T get(int index) {
        return Treap.get(root, index);
    }

    /** 0-based position of {@code v}, or -1 if absent. */
    public int rank(T v) {
        int r = 0;
        Treap.Node<T> n = root;
        while (n != null) {
            int c = cmp.compare(v, n.value);
            if (c == 0) {
                return r + Treap.size(n.left);
            }
            if (c < 0) {
                n = n.left;
            } else {
                r += Treap.size(n.left) + 1;
                n = n.right;
            }
        }
        return -1;
    }

    /** Number of elements strictly less than {@code v} (v need not be present). */
    public int countLess(T v) {
        int r = 0;
        Treap.Node<T> n = root;
        while (n != null) {
            if (cmp.compare(n.value, v) < 0) {
                r += Treap.size(n.left) + 1;
                n = n.right;
            } else {
                n = n.left;
            }
        }
        return r;
    }

    /** Elements at positions [from, to], inclusive and clamped. */
    public List<T> range(int from, int to) {
        List<T> out = new ArrayList<>();
        from = Math.max(0, from);
        to = Math.min(size() - 1, to);
        if (from <= to) {
            Treap.walk(root, 0, from, to, v -> out.add(v) || true);
        }
        return out;
    }

    /** Visits elements {@code >= from} in order until {@code visit} returns false. */
    public void forEachFrom(T from, Predicate<T> visit) {
        Treap.walk(root, 0, countLess(from), Integer.MAX_VALUE, visit);
    }

    public List<T> toList() {
        return range(0, size() - 1);
    }
}
