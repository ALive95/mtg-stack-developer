/*
 * TextReport.java: turns a result JSON into the readable summary printed by "resolve --text".
 *
 * Who uses it: Main (resolve command, --text). It only reads fields of the result JSON
 * (docs/scenario-format.md, "Result"); it never touches Forge. The app has its own presentation
 * of the same JSON in Kotlin.
 */
package stackresolver.cli;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * A readable summary of a result, for the terminal. Package-private: only Main uses it.
 */
final class TextReport {
    private TextReport() {
    }

    /**
     * Formats the result as text: status, problems, a pending question, the stack, each resolution
     * step with its changes, the final board, assumptions, warnings, answers used, the AI's decisions
     * and the expect checks. Sections that are empty are left out.
     */
    static String render(final JsonObject r) {
        final StringBuilder b = new StringBuilder();
        if (r.has("scenario")) {
            b.append("== ").append(r.get("scenario").getAsString()).append('\n');
        }
        b.append("Status: ").append(r.get("status").getAsString()).append("   (").append(r.get("engine").getAsString()).append(")\n");
        section(b, "Problems", r, "problems", e -> {
            final JsonObject o = e.getAsJsonObject();
            final String path = o.get("path").getAsString();
            return (path.isEmpty() ? "" : path + ": ") + o.get("message").getAsString();
        });
        if (r.has("question")) {
            final JsonObject q = r.getAsJsonObject("question");
            b.append("\nQuestion for ").append(q.get("player").getAsString())
                    .append(q.has("source") ? " (" + q.get("source").getAsString() + ")" : "").append(":\n  ")
                    .append(q.get("prompt").getAsString()).append('\n');
            for (final JsonElement e : q.getAsJsonArray("options")) {
                final JsonObject o = e.getAsJsonObject();
                b.append("    ").append(o.get("value").getAsString()).append(") ").append(o.get("label").getAsString()).append('\n');
            }
            b.append("  The engine's AI would answer: ").append(q.get("default")).append('\n');
            b.append("  To answer: ").append(q.get("howToAnswer").getAsString()).append(" (answer number ")
                    .append(q.get("index").getAsInt() + 1).append(")\n");
        }
        if (r.has("stackNow")) {
            b.append("\nStack now (top first):\n");
            for (final JsonElement e : r.getAsJsonArray("stackNow")) {
                b.append("  ").append(stackLine(e.getAsJsonObject())).append('\n');
            }
        }
        if (r.has("stackBeforeResolving") && !r.has("question")) {
            b.append("\nStack before resolving (top first):\n");
            for (final JsonElement e : r.getAsJsonArray("stackBeforeResolving")) {
                b.append("  ").append(stackLine(e.getAsJsonObject())).append('\n');
            }
        }
        if (r.has("steps")) {
            b.append("\nResolution:\n");
            for (final JsonElement e : r.getAsJsonArray("steps")) {
                final JsonObject o = e.getAsJsonObject();
                b.append("  ").append(o.get("step").getAsInt()).append(". ").append(o.get("resolved").getAsString());
                if (!o.get("outcome").getAsString().equals("resolved")) {
                    b.append("  -> ").append(o.get("outcome").getAsString());
                }
                b.append('\n');
                if (o.has("removedFromStack")) {
                    b.append("     removed from the stack without resolving: ").append(join(o.getAsJsonArray("removedFromStack"))).append('\n');
                }
                if (o.has("changes")) {
                    for (final String line : changeLines(o.getAsJsonObject("changes"))) {
                        b.append("     ").append(line).append('\n');
                    }
                }
            }
        }
        if (r.has("changes")) {
            b.append("\nChanges:\n");
            for (final String line : changeLines(r.getAsJsonObject("changes"))) {
                b.append("  ").append(line).append('\n');
            }
        }
        if (r.has("final")) {
            final JsonObject players = r.getAsJsonObject("final").getAsJsonObject("players");
            b.append("\nFinal board:\n");
            for (final String p : players.keySet()) {
                final JsonObject po = players.getAsJsonObject(p);
                b.append("  ").append(p).append(": life ").append(po.get("life").getAsInt()).append('\n');
                final List<String> perms = new ArrayList<>();
                for (final JsonElement e : po.getAsJsonArray("battlefield")) {
                    final JsonObject c = e.getAsJsonObject();
                    String s = c.get("name").getAsString();
                    if (c.has("power")) {
                        s += " " + c.get("power").getAsInt() + "/" + c.get("toughness").getAsInt();
                    }
                    if (c.has("tapped")) {
                        s += " (tapped)";
                    }
                    if (c.has("counters")) {
                        s += " " + c.get("counters");
                    }
                    perms.add(s);
                }
                b.append("    battlefield: ").append(perms.isEmpty() ? "-" : String.join(", ", perms)).append('\n');
                for (final String z : List.of("graveyard", "exile", "hand")) {
                    final List<String> names = new ArrayList<>();
                    for (final JsonElement e : po.getAsJsonArray(z)) {
                        names.add(e.getAsJsonObject().get("name").getAsString());
                    }
                    final String unknown = po.has(z + "Unknown") ? po.get(z + "Unknown").getAsInt() + " unknown" : null;
                    if (unknown != null) {
                        names.add(unknown);
                    }
                    if (!names.isEmpty()) {
                        b.append("    ").append(z).append(": ").append(String.join(", ", names)).append('\n');
                    }
                }
            }
        }
        section(b, "Assumptions", r, "assumptions", JsonElement::getAsString);
        section(b, "Warnings", r, "warnings", JsonElement::getAsString);
        section(b, "Answers used", r, "answers", e -> {
            final JsonObject o = e.getAsJsonObject();
            return (o.get("index").getAsInt() + 1) + ". " + o.get("player").getAsString() + ", " + o.get("kind").getAsString()
                    + ": " + o.get("answer").getAsString() + (o.has("default") ? " (default)" : "");
        });
        section(b, "Decided by the engine's AI", r, "aiDecisions", e -> {
            final JsonObject o = e.getAsJsonObject();
            return o.get("player").getAsString() + ", " + o.get("kind").getAsString()
                    + (o.has("source") ? " (" + o.get("source").getAsString() + ")" : "") + ": " + o.get("choice").getAsString();
        });
        if (r.has("expect")) {
            final JsonObject ex = r.getAsJsonObject("expect");
            b.append("\nExpectations: ").append(ex.get("passed").getAsBoolean() ? "all passed" : "FAILED").append('\n');
            for (final JsonElement e : ex.getAsJsonArray("checks")) {
                final JsonObject c = e.getAsJsonObject();
                b.append("  ").append(c.get("ok").getAsBoolean() ? "ok   " : "FAIL ").append(c.get("what").getAsString());
                if (!c.get("ok").getAsBoolean()) {
                    b.append("  expected ").append(c.get("expected")).append(", got ").append(c.get("actual"));
                }
                b.append('\n');
            }
        }
        return b.toString();
    }

    /** One line per change: life deltas, new cards, cards that moved between zones. */
    private static List<String> changeLines(final JsonObject ch) {
        final List<String> out = new ArrayList<>();
        for (final String p : ch.getAsJsonObject("life").keySet()) {
            final int d = ch.getAsJsonObject("life").get(p).getAsInt();
            out.add(p + " life " + (d > 0 ? "+" : "") + d);
        }
        for (final JsonElement e : ch.getAsJsonArray("created")) {
            final JsonObject o = e.getAsJsonObject();
            out.add("new: " + o.get("name").getAsString() + " [" + o.get("id").getAsString() + "] on " + o.get("to").getAsString());
        }
        for (final JsonElement e : ch.getAsJsonArray("moved")) {
            final JsonObject o = e.getAsJsonObject();
            out.add("moved: " + (o.has("name") ? o.get("name").getAsString() : "") + (o.has("id") ? " [" + o.get("id").getAsString() + "]" : "")
                    + " " + o.get("from").getAsString() + " -> " + o.get("to").getAsString());
        }
        return out;
    }

    /** "1. Lightning Bolt [bolt]: text  (spell, A)". */
    private static String stackLine(final JsonObject o) {
        return o.get("position").getAsInt() + ". " + o.get("name").getAsString() + " [" + o.get("source").getAsString() + "]: "
                + o.get("text").getAsString() + "  (" + o.get("kind").getAsString()
                + ", " + o.get("controller").getAsString() + ")";
    }

    /** Prints a titled bullet list for a result field that is a list; nothing if it is missing or empty. */
    private static void section(final StringBuilder b, final String title, final JsonObject r, final String key,
                                final java.util.function.Function<JsonElement, String> line) {
        if (!r.has(key) || r.getAsJsonArray(key).isEmpty()) {
            return;
        }
        b.append('\n').append(title).append(":\n");
        for (final JsonElement e : r.getAsJsonArray(key)) {
            b.append("  - ").append(line.apply(e)).append('\n');
        }
    }

    /** The elements of a JSON list of strings, joined with commas. */
    private static String join(final JsonArray a) {
        final List<String> l = new ArrayList<>();
        a.forEach(e -> l.add(e.getAsString()));
        return String.join(", ", l);
    }
}
