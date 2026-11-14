/*
 * ExpectChecker.java: compares a finished result with the scenario's "expect" block.
 *
 * Who uses it: Resolver.run, at the very end (and in failed() for scenarios that never started).
 * The outcome is written into the result as {"passed": ..., "checks": [...]}, which the golden
 * tests, the CLI (golden command) and TextReport read. It works on the result JSON only; it knows
 * nothing about Forge. The expect block is for testing: users of the app normally have none.
 */
package stackresolver.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Checks a scenario's {@code expect} block against a result. Supported keys:
 * <ul>
 * <li>{@code status}: e.g. "resolved"</li>
 * <li>{@code life}: {"B": 17}</li>
 * <li>{@code battlefield}, {@code hand}, {@code graveyard}, {@code exile}: {"A": ["Mountain", ...]},
 * card names in any order (unknown cards are not listed)</li>
 * <li>{@code stack}: names of the stack objects' sources before resolving, top first</li>
 * <li>{@code fizzled}: names of what was countered on resolution for lack of legal targets</li>
 * <li>{@code countered}: names of what left the stack without resolving (countered by a spell, ...)</li>
 * <li>{@code assumptions}, {@code warnings}, {@code aiDecisions}, {@code answers}: how many</li>
 * <li>{@code question}: the kind of the question the run stopped at ("order triggers", "yes or no", ...)</li>
 * </ul>
 */
public final class ExpectChecker {
    private ExpectChecker() {
    }

    /**
     * Runs every check in {@code expect}. An unknown key counts as a failure, so a typo cannot
     * silently pass.
     *
     * @param expect the scenario's expect block
     * @param result the result JSON built so far
     * @return {"passed": true/false, "checks": [{what, ok, expected, actual}, ...]}
     */
    public static JsonObject check(final JsonObject expect, final JsonObject result) {
        final JsonArray checks = new JsonArray();
        // "passed &= x" keeps going after a failure, so the result lists every check, not only the first that failed.
        boolean passed = true;
        for (final String key : expect.keySet()) {
            final JsonElement want = expect.get(key);
            switch (key) {
                case "status" -> passed &= add(checks, "status", want.getAsString(), str(result.get("status")));
                case "life" -> {
                    for (final String p : want.getAsJsonObject().keySet()) {
                        final JsonObject pl = player(result, p);
                        passed &= add(checks, "life of " + p, want.getAsJsonObject().get(p).getAsInt(),
                                pl == null ? null : pl.get("life").getAsInt());
                    }
                }
                case "battlefield", "hand", "graveyard", "exile" -> {
                    for (final String p : want.getAsJsonObject().keySet()) {
                        final JsonObject pl = player(result, p);
                        final List<String> actual = pl == null || !pl.has(key) ? null : sortedNames(pl.getAsJsonArray(key));
                        passed &= add(checks, key + " of " + p, sorted(names(want.getAsJsonObject().get(p))), actual);
                    }
                }
                case "stack" -> passed &= add(checks, "stack before resolving (top first)", names(want),
                        result.has("stackBeforeResolving") ? namesOf(result.getAsJsonArray("stackBeforeResolving")) : null);
                case "fizzled" -> passed &= add(checks, "countered on resolution", sorted(names(want)), stepNames(result, true));
                case "countered" -> passed &= add(checks, "removed from the stack without resolving", sorted(names(want)), removed(result));
                case "assumptions", "warnings", "aiDecisions", "answers" -> passed &= add(checks, "number of " + key, want.getAsInt(),
                        result.has(key) ? result.getAsJsonArray(key).size() : 0);
                case "question" -> passed &= add(checks, "question asked", want.getAsString(),
                        result.has("question") ? result.getAsJsonObject("question").get("kind").getAsString() : null);
                default -> {
                    passed = false;
                    add(checks, "unknown expect key " + key, "known key", key);
                }
            }
        }
        final JsonObject o = new JsonObject();
        o.addProperty("passed", passed);
        o.add("checks", checks);
        return o;
    }

    /** Records one check (expected versus actual, compared with equals) and returns whether it passed. */
    private static boolean add(final JsonArray checks, final String what, final Object expected, final Object actual) {
        final boolean ok = Objects.equals(expected, actual);
        final JsonObject c = new JsonObject();
        c.addProperty("what", what);
        c.addProperty("ok", ok);
        c.add("expected", Resolver.GSON.toJsonTree(expected));
        c.add("actual", Resolver.GSON.toJsonTree(actual));
        checks.add(c);
        return ok;
    }

    /** The text of a JSON value, or null if absent. */
    private static String str(final JsonElement e) {
        return e == null ? null : e.getAsString();
    }

    /** One player's entry in the result's {@code final} section, or null if the run did not get that far. */
    private static JsonObject player(final JsonObject result, final String p) {
        if (!result.has("final")) {
            return null;
        }
        final JsonObject ps = result.getAsJsonObject("final").getAsJsonObject("players");
        return ps.has(p) ? ps.getAsJsonObject(p) : null;
    }

    /** A name or a list of names in the expect block, as a list. */
    private static List<String> names(final JsonElement e) {
        final List<String> out = new ArrayList<>();
        if (e.isJsonArray()) {
            for (final JsonElement x : e.getAsJsonArray()) {
                out.add(x.getAsString());
            }
        } else {
            out.add(e.getAsString());
        }
        return out;
    }

    /** A sorted copy, so card lists compare regardless of order. */
    private static List<String> sorted(final List<String> l) {
        final List<String> c = new ArrayList<>(l);
        c.sort(null);
        return c;
    }

    /** The "name" of each JSON object of a list. */
    private static List<String> namesOf(final JsonArray objects) {
        final List<String> out = new ArrayList<>();
        for (final JsonElement x : objects) {
            out.add(x.getAsJsonObject().get("name").getAsString());
        }
        return out;
    }

    /** Sorted names of a list of card objects. */
    private static List<String> sortedNames(final JsonArray objects) {
        return sorted(namesOf(objects));
    }

    /** Names of the steps that were countered on resolution (all targets illegal), sorted; with {@code fizzledOnly} false: of all steps. */
    private static List<String> stepNames(final JsonObject result, final boolean fizzledOnly) {
        final List<String> out = new ArrayList<>();
        if (result.has("steps")) {
            for (final JsonElement s : result.getAsJsonArray("steps")) {
                final JsonObject o = s.getAsJsonObject();
                if (!fizzledOnly || o.get("outcome").getAsString().startsWith("countered")) {
                    out.add(o.get("name").getAsString());
                }
            }
        }
        out.sort(null);
        return out;
    }

    /** Names from "removedFromStack" entries, which look like "Lightning Bolt [bolt1]" or "trigger of X [x]". */
    private static List<String> removed(final JsonObject result) {
        final List<String> out = new ArrayList<>();
        if (result.has("steps")) {
            for (final JsonElement s : result.getAsJsonArray("steps")) {
                final JsonObject o = s.getAsJsonObject();
                if (o.has("removedFromStack")) {
                    for (final JsonElement r : o.getAsJsonArray("removedFromStack")) {
                        out.add(r.getAsString().replaceFirst("^(trigger of |ability of )", "").replaceFirst(" \\[[^\\]]*\\]$", ""));
                    }
                }
            }
        }
        out.sort(null);
        return out;
    }
}
