package dev.kivo.store;

import java.util.LinkedHashMap;
import java.util.Map;

/** What changed, as a client would see it, between two (root, time) moments. */
public final class Diffs {
    private Diffs() {}

    /** @return key -> "added" | "removed" | "changed" */
    public static Map<String, String> visible(Root ra, long ta, Root rb, long tb) {
        Map<String, String> changes = new LinkedHashMap<>();
        // Structural diff: skips every subtree the two roots share, so cost ~ number of changes.
        Hamt.diff(ra.keys(), rb.keys(), (k, before, after) -> {
            String kind = classify(before, ta, after, tb);
            if (kind != null) {
                changes.put(k, kind);
            }
        });
        // Same entry in both roots, but it expired in between: also a visible change.
        if (tb > ta) {
            rb.expiries().forEachFrom(new Root.ExpiryKey(ta + 1, ""), ek -> {
                if (ek.atMs() > tb) {
                    return false;
                }
                if (!changes.containsKey(ek.key())) {
                    String kind = classify(ra.get(ek.key()), ta, rb.get(ek.key()), tb);
                    if (kind != null) {
                        changes.put(ek.key(), kind);
                    }
                }
                return true;
            });
        }
        return changes;
    }

    private static String classify(Entry before, long ta, Entry after, long tb) {
        boolean wasThere = before != null && !before.isExpired(ta);
        boolean isThere = after != null && !after.isExpired(tb);
        if (!wasThere && !isThere) {
            return null;
        }
        if (!wasThere) {
            return "added";
        }
        if (!isThere) {
            return "removed";
        }
        return before.equals(after) ? null : "changed";
    }
}
