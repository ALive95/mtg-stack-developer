/*
 * Names.java: text helpers for card names.
 *
 * Used wherever a name typed by the user has to be matched against a card name or an id:
 * ScenarioParser, RefResolver and ScenarioLoader (ids and "did you mean" hints), CardLookup and
 * CardCatalog (card name lookup and search), ActionPlayer, PutPlayer, RunContext, DecisionLog
 * (matching answers to options), ExpectChecker (comparing card names). Pure Java, no Forge.
 */
package stackresolver.core.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Small text helpers: normalized comparison and "did you mean" suggestions. */
public final class Names {
    /** Combining accents, as a compiled pattern: normalize() runs thousands of times per photo and must not recompile it. */
    private static final java.util.regex.Pattern MARKS = java.util.regex.Pattern.compile("\\p{M}");

    /** Static helpers only; not meant to be instantiated. */
    private Names() {
    }

    /** Lower case, accents stripped, apostrophes dropped, other punctuation and spaces collapsed to one space. */
    public static String normalize(final String s) {
        // NFD splits "é" into "e" + a combining accent; \p{M} (any combining mark) then removes the accent.
        final String noAccents = MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("");
        final StringBuilder b = new StringBuilder();
        boolean space = false;
        // Apostrophes vanish ("Kolaghan's" matches "Kolaghans"); other punctuation counts as a space.
        for (final char c0 : noAccents.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c0 == '\'' || c0 == '’') {
                continue;
            }
            if (Character.isLetterOrDigit(c0)) {
                if (space && b.length() > 0) {
                    b.append(' ');
                }
                b.append(c0);
                space = false;
            } else {
                space = true;
            }
        }
        return b.toString();
    }

    /** Levenshtein edit distance: the fewest single-character insertions, deletions or substitutions turning a into b. */
    public static int distance(final String a, final String b) {
        // Dynamic programming over two rows only: prev = distances for the previous character of a, cur = this one.
        final int[] prev = new int[b.length() + 1];
        final int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                final int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            System.arraycopy(cur, 0, prev, 0, cur.length);
        }
        return prev[b.length()];
    }

    /**
     * Like {@link #distance} but gives up early: returns the exact distance if it is at most {@code max}, and
     * {@code max + 1} otherwise. Much faster when most pairs are far apart (matching one text against every
     * card name), because it stops as soon as no alignment can stay within {@code max} edits.
     */
    public static int distanceAtMost(final String a, final String b, final int max) {
        if (Math.abs(a.length() - b.length()) > max) {
            return max + 1;
        }
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            int rowMin = cur[0];
            for (int j = 1; j <= b.length(); j++) {
                final int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
                rowMin = Math.min(rowMin, cur[j]);
            }
            // every later row is at least as large as the smallest value of this one
            if (rowMin > max) {
                return max + 1;
            }
            final int[] t = prev;
            prev = cur;
            cur = t;
        }
        return Math.min(prev[b.length()], max + 1);
    }

    /**
     * Up to {@code max} candidates close to {@code wanted} (by edit distance on normalized text,
     * prefix matches first), or an empty list if nothing is reasonably close. Names that are much
     * longer than the input are compared on their first characters only, so a half-typed name still
     * finds its card.
     */
    public static List<String> suggest(final String wanted, final Collection<String> candidates, final int max) {
        final String w = normalize(wanted);
        // Allow about one typo per three letters, at least two.
        final int limit = Math.max(2, w.length() / 3);
        record Scored(String name, int score) {
        }
        final List<Scored> scored = new ArrayList<>();
        for (final String c : candidates) {
            final String n = normalize(c);
            // Score 0 for a prefix match; else edit distance (+1 when only the start of a long name was compared).
            final int d = n.startsWith(w) ? 0 : distance(w, n.length() > w.length() + limit ? n.substring(0, w.length()) : n)
                    + (n.length() > w.length() + limit ? 1 : 0);
            if (d <= limit) {
                scored.add(new Scored(c, d));
            }
        }
        scored.sort(Comparator.comparingInt(Scored::score).thenComparing(Scored::name));
        final List<String> out = new ArrayList<>();
        for (final Scored s : scored) {
            if (out.size() >= max) {
                break;
            }
            out.add(s.name());
        }
        return out;
    }

    /** " (did you mean X or Y?)" or "". */
    public static String didYouMean(final String wanted, final Collection<String> candidates) {
        final List<String> s = suggest(wanted, candidates, 3);
        if (s.isEmpty()) {
            return "";
        }
        return " (did you mean " + String.join(" or ", s.stream().map(x -> "\"" + x + "\"").toList()) + "?)";
    }
}
