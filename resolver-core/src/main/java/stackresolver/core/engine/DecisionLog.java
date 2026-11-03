package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.util.Names;

/**
 * The decisions a player makes while the stack resolves (order of triggers, "you may", choose a
 * card, ...). Each one is either answered by the scenario's {@code choices} list (in order), or
 * becomes a question (mode {@code ask}: the run stops with {@code needs_input}), or is left to the
 * engine's AI (mode {@code auto}, or the answer {@code "default"}), which is then listed in the result.
 * <p>
 * A run that stops on a question is simply run again from the start with one more answer: runs
 * are deterministic and take milliseconds, so nothing has to be paused.
 */
public final class DecisionLog {

    /** A choice made by the AI (mode auto, or answer "default"). */
    public record Decision(String player, String kind, String source, String prompt, String choice) {
    }

    /** One possible answer: {@code value} is what goes in {@code choices}, {@code label} what the user reads. */
    public record Option(String value, String label) {
    }

    /**
     * A question for the user.
     *
     * @param index   position of the answer in {@code choices} (0-based)
     * @param order   the answer is an ordering of all options
     * @param dflt    what the AI would answer
     */
    public record Question(int index, String player, String kind, String source, String prompt, List<Option> options,
                           int min, int max, boolean order, List<String> dflt) {
    }

    /** A question with the answer it got. */
    public record Answered(Question question, List<String> answer, boolean byDefault) {
    }

    /** Thrown to stop the run at a question (also recorded, in case Forge catches it on the way out). */
    public static final class NeedsInput extends RuntimeException {
        public final transient Question question;

        NeedsInput(final Question q) {
            super("needs input: " + q.prompt(), null, false, false);
            this.question = q;
        }
    }

    private final List<Decision> decisions = new ArrayList<>();
    private final List<Answered> answered = new ArrayList<>();
    private boolean enabled;
    private boolean ask;
    private List<JsonElement> answers = List.of();
    private int next;
    private Question pending;
    private RuntimeException failure;
    private Function<Object, String> describer = String::valueOf;

    private Function<Object, String> valuer = String::valueOf;

    /** How cards, players and abilities are named in decisions (scenario ids instead of Forge's). */
    public void setDescriber(final Function<Object, String> describer) {
        this.describer = describer;
    }

    /** The answer value for a card or player: its scenario id, or the player's id. */
    public void setValuer(final Function<Object, String> valuer) {
        this.valuer = valuer;
    }

    private Function<String, String> cleaner = t -> t;

    /** Forge texts with scenario ids instead of Forge's card numbers. */
    public void setCleaner(final Function<String, String> cleaner) {
        this.cleaner = cleaner;
    }

    public String clean(final String text) {
        return text == null ? null : cleaner.apply(text);
    }

    public String valueOf(final Object o) {
        return valuer.apply(o);
    }

    /** Whether the next decision will be answered by the scenario or asked (not left to the AI). */
    public boolean answersOrAsks() {
        return next < answers.size() || ask;
    }

    public void configure(final boolean ask, final List<JsonElement> answers) {
        this.ask = ask;
        this.answers = answers == null ? List.of() : answers;
    }

    public String describe(final Object o) {
        if (o == null) {
            return "nothing";
        }
        if (o instanceof Iterable<?> it) {
            final List<String> parts = new ArrayList<>();
            for (final Object x : it) {
                parts.add(describe(x));
            }
            return parts.isEmpty() ? "nothing" : String.join(", ", parts);
        }
        return describer.apply(o);
    }

    public void enable(final boolean on) {
        enabled = on;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Records a choice the AI made that cannot be asked yet (e.g. targets of a trigger). */
    public void add(final Decision d) {
        if (enabled) {
            decisions.add(d);
        }
    }

    public List<Decision> all() {
        return decisions;
    }

    public List<Answered> answered() {
        return answered;
    }

    public Question pending() {
        return pending;
    }

    public RuntimeException failure() {
        return failure;
    }

    /** Answers given in the scenario that no decision used. */
    public int unusedAnswers() {
        return Math.max(0, answers.size() - next);
    }

    /**
     * Decides: the next answer from the scenario, or a question, or the AI's default.
     *
     * @param dflt the AI's answer, as option values
     * @return the chosen option values (validated)
     */
    public List<String> decide(final String player, final String kind, final String source, final String prompt,
                               final List<Option> options, final int min, final int max, final boolean order,
                               final List<String> dflt) {
        final Question q = new Question(next, player, kind, source, prompt, List.copyOf(options), min, max, order, dflt);
        if (next < answers.size()) {
            final JsonElement a = answers.get(next);
            next++;
            if (a.isJsonPrimitive() && a.getAsJsonPrimitive().isString() && a.getAsString().equalsIgnoreCase("default")) {
                answered.add(new Answered(q, dflt, true));
                return dflt;
            }
            final List<String> chosen;
            try {
                chosen = validate(q, a);
            } catch (final ScenarioException e) {
                failure = e;
                throw e;
            }
            answered.add(new Answered(q, chosen, false));
            return chosen;
        }
        if (ask) {
            pending = q;
            throw new NeedsInput(q);
        }
        decisions.add(new Decision(player, kind, source, prompt, labels(q, dflt)));
        return dflt;
    }

    private static String labels(final Question q, final List<String> values) {
        final List<String> out = new ArrayList<>();
        for (final String v : values) {
            out.add(q.options().stream().filter(o -> o.value().equals(v)).map(Option::label).findFirst().orElse(v));
        }
        return out.isEmpty() ? "nothing" : String.join(", ", out);
    }

    private static List<String> validate(final Question q, final JsonElement a) {
        final String path = "choices[" + q.index() + "]";
        final List<JsonElement> parts = new ArrayList<>();
        if (a.isJsonArray()) {
            for (final JsonElement x : a.getAsJsonArray()) {
                parts.add(x);
            }
        } else {
            parts.add(a);
        }
        final List<String> chosen = new ArrayList<>();
        for (final JsonElement p : parts) {
            if (!p.isJsonPrimitive()) {
                throw ScenarioException.invalid(path, "expected a value or a list of values");
            }
            final JsonPrimitive prim = p.getAsJsonPrimitive();
            final String raw = prim.isBoolean() ? (prim.getAsBoolean() ? "yes" : "no") : prim.getAsString();
            final String v = match(q, raw);
            if (v == null) {
                throw ScenarioException.invalid(path, "\"" + raw + "\" is not an option for \"" + q.prompt() + "\": "
                        + String.join(", ", q.options().stream().map(o -> o.value() + " (" + o.label() + ")").toList()));
            }
            chosen.add(v);
        }
        if (q.order()) {
            if (chosen.size() != q.options().size() || chosen.stream().distinct().count() != chosen.size()) {
                throw ScenarioException.invalid(path, "give all " + q.options().size() + " options, each once, in order");
            }
        } else {
            if (chosen.size() < q.min() || chosen.size() > q.max()) {
                throw ScenarioException.invalid(path, "choose " + (q.min() == q.max() ? q.min() : q.min() + " to " + q.max())
                        + " (got " + chosen.size() + ")");
            }
            if (chosen.stream().distinct().count() != chosen.size()) {
                throw ScenarioException.invalid(path, "the same option twice");
            }
        }
        return chosen;
    }

    /** An option by value, or by label (case- and accent-insensitive; the label must be unique). */
    private static String match(final Question q, final String raw) {
        for (final Option o : q.options()) {
            if (o.value().equals(raw)) {
                return o.value();
            }
        }
        final String n = Names.normalize(raw);
        final List<Option> byLabel = q.options().stream()
                .filter(o -> Names.normalize(o.label()).equals(n)
                        || Names.normalize(o.label().replaceFirst(" \\[[^\\]]*\\]$", "")).equals(n))
                .toList();
        if (byLabel.size() == 1) {
            return byLabel.get(0).value();
        }
        // by the id shown in the label: "trigger of Young Pyromancer [pyro]: ..." answers to "pyro"
        final List<Option> byId = q.options().stream().filter(o -> o.label().contains("[" + raw + "]")).toList();
        return byId.size() == 1 ? byId.get(0).value() : null;
    }

    /** The answers as JSON, for the result. */
    public JsonArray answersJson() {
        final JsonArray a = new JsonArray();
        for (final Answered x : answered) {
            final JsonArray v = new JsonArray();
            x.answer().forEach(v::add);
            final com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("index", x.question().index());
            o.addProperty("kind", x.question().kind());
            o.addProperty("player", x.question().player());
            o.addProperty("answer", labels(x.question(), x.answer()));
            o.add("values", v);
            if (x.byDefault()) {
                o.addProperty("default", true);
            }
            a.add(o);
        }
        return a;
    }
}
