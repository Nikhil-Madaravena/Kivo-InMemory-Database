package dev.kivo.store;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.function.BiConsumer;

/**
 * Persistent (immutable) hash array mapped trie.
 *
 * <p>Every {@code put}/{@code remove} returns a NEW map and leaves this one untouched. Only
 * the nodes on the path from the root to the changed leaf are copied (at most ~7 nodes,
 * since each level consumes 5 bits of the 32-bit hash); everything else is shared.
 * That is what makes keeping old versions cheap.
 *
 * <p>Node kinds:
 * <ul>
 *   <li>{@link Bitmap}: up to 32 children; a 32-bit bitmap says which slots are used, and the
 *       children array holds only the used ones (popcount gives the array index).</li>
 *   <li>{@link Leaf}: one key/value.</li>
 *   <li>{@link Collision}: several keys whose full 32-bit hashes are equal.</li>
 * </ul>
 * A leaf may sit at any depth: lookups stop at the first leaf and compare the key.
 */
public final class Hamt<K, V> {

    private interface Node {}

    private record Leaf(int hash, Object key, Object value) implements Node {}

    private static final class Collision implements Node {
        final int hash;
        final Leaf[] leaves;

        Collision(int hash, Leaf[] leaves) {
            this.hash = hash;
            this.leaves = leaves;
        }
    }

    private static final class Bitmap implements Node {
        final int bitmap;
        final Node[] children;

        Bitmap(int bitmap, Node[] children) {
            this.bitmap = bitmap;
            this.children = children;
        }

        int index(int bit) {
            return Integer.bitCount(bitmap & (bit - 1));
        }
    }

    @SuppressWarnings("rawtypes")
    private static final Hamt EMPTY = new Hamt<>(null, 0);

    private final Node root;
    private final int size;

    private Hamt(Node root, int size) {
        this.root = root;
        this.size = size;
    }

    @SuppressWarnings("unchecked")
    public static <K, V> Hamt<K, V> empty() {
        return (Hamt<K, V>) EMPTY;
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    static int hash(Object key) {
        int h = key.hashCode();
        return h ^ (h >>> 16);
    }

    // ---- lookup -------------------------------------------------------------------------

    public V get(K key) {
        Leaf l = find(key);
        return l == null ? null : value(l);
    }

    public boolean containsKey(K key) {
        return find(key) != null;
    }

    private Leaf find(Object key) {
        int h = hash(key);
        Node n = root;
        int shift = 0;
        while (n != null) {
            if (n instanceof Bitmap b) {
                int bit = 1 << ((h >>> shift) & 31);
                if ((b.bitmap & bit) == 0) {
                    return null;
                }
                n = b.children[b.index(bit)];
                shift += 5;
            } else if (n instanceof Leaf l) {
                return l.hash == h && l.key.equals(key) ? l : null;
            } else {
                Collision c = (Collision) n;
                if (c.hash != h) {
                    return null;
                }
                for (Leaf l : c.leaves) {
                    if (l.key.equals(key)) {
                        return l;
                    }
                }
                return null;
            }
        }
        return null;
    }

    // ---- put ----------------------------------------------------------------------------

    public Hamt<K, V> put(K key, V value) {
        Objects.requireNonNull(key, "key");
        boolean[] added = new boolean[1];
        Node r = put(root, 0, hash(key), key, value, added);
        if (r == root) {
            return this;
        }
        return new Hamt<>(r, added[0] ? size + 1 : size);
    }

    private static Node put(Node n, int shift, int h, Object key, Object value, boolean[] added) {
        if (n == null) {
            added[0] = true;
            return new Leaf(h, key, value);
        }
        if (n instanceof Leaf l) {
            if (l.hash == h && l.key.equals(key)) {
                return l.value == value ? l : new Leaf(h, key, value);
            }
            added[0] = true;
            Leaf fresh = new Leaf(h, key, value);
            if (l.hash == h) {
                return new Collision(h, new Leaf[] {l, fresh});
            }
            return mergeLeaves(shift, l, l.hash, fresh, h);
        }
        if (n instanceof Collision c) {
            if (c.hash == h) {
                for (int i = 0; i < c.leaves.length; i++) {
                    if (c.leaves[i].key.equals(key)) {
                        if (c.leaves[i].value == value) {
                            return c;
                        }
                        Leaf[] copy = c.leaves.clone();
                        copy[i] = new Leaf(h, key, value);
                        return new Collision(h, copy);
                    }
                }
                Leaf[] copy = new Leaf[c.leaves.length + 1];
                System.arraycopy(c.leaves, 0, copy, 0, c.leaves.length);
                copy[c.leaves.length] = new Leaf(h, key, value);
                added[0] = true;
                return new Collision(h, copy);
            }
            added[0] = true;
            return mergeLeaves(shift, c, c.hash, new Leaf(h, key, value), h);
        }
        Bitmap b = (Bitmap) n;
        int bit = 1 << ((h >>> shift) & 31);
        int idx = b.index(bit);
        if ((b.bitmap & bit) != 0) {
            Node child = b.children[idx];
            Node newChild = put(child, shift + 5, h, key, value, added);
            if (newChild == child) {
                return b;
            }
            Node[] copy = b.children.clone();
            copy[idx] = newChild;
            return new Bitmap(b.bitmap, copy);
        }
        added[0] = true;
        Node[] copy = new Node[b.children.length + 1];
        System.arraycopy(b.children, 0, copy, 0, idx);
        copy[idx] = new Leaf(h, key, value);
        System.arraycopy(b.children, idx, copy, idx + 1, b.children.length - idx);
        return new Bitmap(b.bitmap | bit, copy);
    }

    /** Two nodes with different hashes that landed in the same slot: push them down until they split. */
    private static Node mergeLeaves(int shift, Node a, int ha, Node b, int hb) {
        int ia = (ha >>> shift) & 31;
        int ib = (hb >>> shift) & 31;
        if (ia == ib) {
            return new Bitmap(1 << ia, new Node[] {mergeLeaves(shift + 5, a, ha, b, hb)});
        }
        Node[] children = ia < ib ? new Node[] {a, b} : new Node[] {b, a};
        return new Bitmap((1 << ia) | (1 << ib), children);
    }

    // ---- remove -------------------------------------------------------------------------

    public Hamt<K, V> remove(K key) {
        Node r = remove(root, 0, hash(key), key);
        if (r == root) {
            return this;
        }
        return new Hamt<>(r, size - 1);
    }

    private static Node remove(Node n, int shift, int h, Object key) {
        if (n == null) {
            return null;
        }
        if (n instanceof Leaf l) {
            return l.hash == h && l.key.equals(key) ? null : l;
        }
        if (n instanceof Collision c) {
            if (c.hash != h) {
                return c;
            }
            for (int i = 0; i < c.leaves.length; i++) {
                if (c.leaves[i].key.equals(key)) {
                    if (c.leaves.length == 2) {
                        return c.leaves[1 - i];
                    }
                    Leaf[] copy = new Leaf[c.leaves.length - 1];
                    System.arraycopy(c.leaves, 0, copy, 0, i);
                    System.arraycopy(c.leaves, i + 1, copy, i, c.leaves.length - i - 1);
                    return new Collision(h, copy);
                }
            }
            return c;
        }
        Bitmap b = (Bitmap) n;
        int bit = 1 << ((h >>> shift) & 31);
        if ((b.bitmap & bit) == 0) {
            return b;
        }
        int idx = b.index(bit);
        Node child = b.children[idx];
        Node newChild = remove(child, shift + 5, h, key);
        if (newChild == child) {
            return b;
        }
        if (newChild == null) {
            if (b.children.length == 1) {
                return null;
            }
            Node[] copy = new Node[b.children.length - 1];
            System.arraycopy(b.children, 0, copy, 0, idx);
            System.arraycopy(b.children, idx + 1, copy, idx, b.children.length - idx - 1);
            if (copy.length == 1 && !(copy[0] instanceof Bitmap)) {
                return copy[0]; // collapse: a lone leaf can move up a level
            }
            return new Bitmap(b.bitmap & ~bit, copy);
        }
        if (b.children.length == 1 && !(newChild instanceof Bitmap)) {
            return newChild;
        }
        Node[] copy = b.children.clone();
        copy[idx] = newChild;
        return new Bitmap(b.bitmap, copy);
    }

    // ---- iteration ----------------------------------------------------------------------

    public void forEach(BiConsumer<? super K, ? super V> action) {
        forEach(root, action);
    }

    @SuppressWarnings("unchecked")
    private static <K, V> void forEach(Node n, BiConsumer<? super K, ? super V> action) {
        if (n == null) {
            return;
        }
        if (n instanceof Leaf l) {
            action.accept((K) l.key, (V) l.value);
        } else if (n instanceof Collision c) {
            for (Leaf l : c.leaves) {
                action.accept((K) l.key, (V) l.value);
            }
        } else {
            for (Node child : ((Bitmap) n).children) {
                forEach(child, action);
            }
        }
    }

    public List<K> keys() {
        List<K> out = new ArrayList<>(size);
        forEach((k, v) -> out.add(k));
        return out;
    }

    /** A random key (not perfectly uniform; good enough for SPOP, like Redis). Null if empty. */
    @SuppressWarnings("unchecked")
    public K randomKey(Random rnd) {
        Node n = root;
        while (n != null) {
            if (n instanceof Leaf l) {
                return (K) l.key;
            }
            if (n instanceof Collision c) {
                return (K) c.leaves[rnd.nextInt(c.leaves.length)].key;
            }
            Bitmap b = (Bitmap) n;
            n = b.children[rnd.nextInt(b.children.length)];
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <V> V value(Leaf l) {
        return (V) l.value;
    }

    // ---- diff ---------------------------------------------------------------------------

    /** Receives one difference: {@code before} or {@code after} is null when the key is absent there. */
    @FunctionalInterface
    public interface DiffConsumer<K, V> {
        void accept(K key, V before, V after);
    }

    /**
     * Reports every key whose value differs between {@code a} and {@code b}. Subtrees that are
     * the same object in both are skipped without looking inside, so the cost follows the
     * number of changes, not the size of the map.
     */
    public static <K, V> void diff(Hamt<K, V> a, Hamt<K, V> b, DiffConsumer<K, V> out) {
        diff(a.root, b.root, 0, out);
    }

    @SuppressWarnings("unchecked")
    private static <K, V> void diff(Node a, Node b, int shift, DiffConsumer<K, V> out) {
        if (a == b) {
            return;
        }
        if (a instanceof Bitmap ba && b instanceof Bitmap bb) {
            int all = ba.bitmap | bb.bitmap;
            while (all != 0) {
                int bit = Integer.lowestOneBit(all);
                all &= ~bit;
                Node ca = (ba.bitmap & bit) != 0 ? ba.children[ba.index(bit)] : null;
                Node cb = (bb.bitmap & bit) != 0 ? bb.children[bb.index(bit)] : null;
                diff(ca, cb, shift + 5, out);
            }
            return;
        }
        // Different shapes: list both sides (small, since only this subtree changed) and compare.
        Map<Object, Object> ma = new HashMap<>();
        Map<Object, Object> mb = new HashMap<>();
        forEach(a, ma::put);
        forEach(b, mb::put);
        for (Map.Entry<Object, Object> e : ma.entrySet()) {
            if (!mb.containsKey(e.getKey())) {
                out.accept((K) e.getKey(), (V) e.getValue(), null);
            } else {
                Object vb = mb.get(e.getKey());
                if (vb != e.getValue() && !Objects.equals(vb, e.getValue())) {
                    out.accept((K) e.getKey(), (V) e.getValue(), (V) vb);
                }
            }
        }
        for (Map.Entry<Object, Object> e : mb.entrySet()) {
            if (!ma.containsKey(e.getKey())) {
                out.accept((K) e.getKey(), null, (V) e.getValue());
            }
        }
    }
}
