package dev.kivo.command;

/** Redis-style glob matching for KEYS: *, ?, [abc], [^a], [a-z], and \ escapes. */
final class Glob {
    private Glob() {}

    static boolean matches(String pattern, String s) {
        return match(pattern, 0, s, 0);
    }

    private static boolean match(String p, int pi, String s, int si) {
        while (pi < p.length()) {
            char c = p.charAt(pi);
            switch (c) {
                case '*' -> {
                    while (pi < p.length() && p.charAt(pi) == '*') {
                        pi++;
                    }
                    if (pi == p.length()) {
                        return true;
                    }
                    for (int k = si; k <= s.length(); k++) {
                        if (match(p, pi, s, k)) {
                            return true;
                        }
                    }
                    return false;
                }
                case '?' -> {
                    if (si >= s.length()) {
                        return false;
                    }
                    pi++;
                    si++;
                }
                case '[' -> {
                    if (si >= s.length()) {
                        return false;
                    }
                    int end = p.indexOf(']', pi + 2);
                    if (end < 0) {
                        // No closing bracket: treat '[' literally.
                        if (s.charAt(si) != '[') {
                            return false;
                        }
                        pi++;
                        si++;
                        continue;
                    }
                    boolean negate = p.charAt(pi + 1) == '^';
                    int start = negate ? pi + 2 : pi + 1;
                    boolean hit = false;
                    char ch = s.charAt(si);
                    for (int k = start; k < end; k++) {
                        char a = p.charAt(k);
                        if (a == '\\' && k + 1 < end) {
                            hit |= p.charAt(++k) == ch;
                        } else if (k + 2 < end && p.charAt(k + 1) == '-') {
                            char b = p.charAt(k + 2);
                            hit |= (ch >= Math.min(a, b) && ch <= Math.max(a, b));
                            k += 2;
                        } else {
                            hit |= a == ch;
                        }
                    }
                    if (hit == negate) {
                        return false;
                    }
                    pi = end + 1;
                    si++;
                }
                case '\\' -> {
                    if (pi + 1 < p.length()) {
                        pi++;
                    }
                    if (si >= s.length() || p.charAt(pi) != s.charAt(si)) {
                        return false;
                    }
                    pi++;
                    si++;
                }
                default -> {
                    if (si >= s.length() || c != s.charAt(si)) {
                        return false;
                    }
                    pi++;
                    si++;
                }
            }
        }
        return si == s.length();
    }
}
