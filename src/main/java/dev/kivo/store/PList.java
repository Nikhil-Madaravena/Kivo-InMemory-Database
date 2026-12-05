package dev.kivo.store;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Persistent list (implicit treap: ordered by position). O(log n) push, pop, index, insert. */
public final class PList<T> {
    @SuppressWarnings("rawtypes")
    private static final PList EMPTY = new PList<>(null);

    private final Treap.Node<T> root;

    private PList(Treap.Node<T> root) {
        this.root = root;
    }

    @SuppressWarnings("unchecked")
    public static <T> PList<T> empty() {
        return (PList<T>) EMPTY;
    }

    public static <T> PList<T> of(List<T> items) {
        PList<T> l = empty();
        for (T t : items) {
            l = l.pushBack(t);
        }
        return l;
    }

    public int size() {
        return Treap.size(root);
    }

    public boolean isEmpty() {
        return root == null;
    }

    public T get(int index) {
        if (index < 0 || index >= size()) {
            throw new IndexOutOfBoundsException(index);
        }
        return Treap.get(root, index);
    }

    public PList<T> pushFront(T v) {
        return new PList<>(Treap.merge(Treap.leaf(v), root));
    }

    public PList<T> pushBack(T v) {
        return new PList<>(Treap.merge(root, Treap.leaf(v)));
    }

    public PList<T> insertAt(int index, T v) {
        Treap.Pair<T> p = Treap.splitAt(root, index);
        return new PList<>(Treap.merge(Treap.merge(p.left(), Treap.leaf(v)), p.right()));
    }

    public PList<T> removeAt(int index) {
        if (index < 0 || index >= size()) {
            throw new IndexOutOfBoundsException(index);
        }
        Treap.Pair<T> p = Treap.splitAt(root, index);
        Treap.Pair<T> q = Treap.splitAt(p.right(), 1);
        return new PList<>(Treap.merge(p.left(), q.right()));
    }

    public PList<T> set(int index, T v) {
        return removeAt(index).insertAt(index, v);
    }

    /** Elements at positions [from, to], inclusive; bounds are clamped. */
    public List<T> range(int from, int to) {
        List<T> out = new ArrayList<>();
        from = Math.max(0, from);
        to = Math.min(size() - 1, to);
        if (from <= to) {
            Treap.walk(root, 0, from, to, v -> out.add(v) || true);
        }
        return out;
    }

    public void forEach(Consumer<T> action) {
        Treap.walk(root, 0, 0, Integer.MAX_VALUE, v -> {
            action.accept(v);
            return true;
        });
    }

    public List<T> toList() {
        return range(0, size() - 1);
    }
}
