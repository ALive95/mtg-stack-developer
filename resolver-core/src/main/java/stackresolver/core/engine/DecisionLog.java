/*
 * DecisionLog.java: how the choices that come up during resolution are answered, asked or left to the AI.
 *
 * Who uses it: RecordingController (the player controller; it calls decide() for every Forge
 * decision that matters), StepRunner (target changes of triggers and copies), RunContext (owns the
 * log; teaches it how to name cards), Resolver (configures it with the scenario's answers and
 * reads back what was asked, answered or decided by the AI for the result JSON).
 *
 * The three outcomes of decide(), in this order:
 *   1. an answer is left in the scenario's "choices": validate it and use it;
 *   2. none left and we are in "ask" mode: throw NeedsInput, which stops the run with a question;
 *   3. otherwise (mode "auto"): use the AI's default and note it in the result ("aiDecisions").
 * The user's answer to a question is added to "choices" and the scenario is run again from the
 * start; nothing is ever paused in the middle of Forge's code.
 */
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
     * @param player  the player who must decide
     * @param kind    short label of the decision ("order triggers", "choose a card", ...)
     * @param source  the card or ability that caused the decision
     * @param prompt  the question in words
     * @param options the possible answers
     * @param min     fewest options to choose
     * @param max     most options to choose
     * @param order   the answer is an ordering of all options
     * @param dflt    what the AI would answer (option values)
     */
    public record Question(int index, String player, String kind, String source, String prompt, List<Option> options,
                           int min, int max, boolean order, List<String> dflt) {
    }

    /** A question with the answer it got. */
    public record Answered(Question question, List<String> answer, boolean byDefault) {
    }

    /** Thrown to stop the run at a question (also recorded, in case Forge catches it on the way out). */
    public static final class NeedsInput extends RuntimeException {
        // "transient": not saved if the exception is serialized (the Question is not serializable).
        public final transient Question question;

        NeedsInput(final Question q) {
            // null cause, no suppression, writableStackTrace=false: the exception is used for control flow, so skip the costly stack trace.
            super("needs input: " + q.prompt(), null, false, false);
            this.question = q;
        }
    }

    /** AI choices (mode auto or "default" answers), for the result's {@code aiDecisions}. */
    private final List<Decision> decisions = new ArrayList<>();
    /** Questions answered by the scenario, for the result's {@code answers}. */
    private final List<Answered> answered = new ArrayList<>();
    /** Whether decisions are recorded at all: off during the prelude (the AI decides silently) and before the real run. */
    private boolean enabled;
    /** Mode "ask" (true) or "auto" (false). */
    private boolean ask;
    /** The scenario's {@code choices}, in order. */
    private List<JsonElement> answers = List.of();
    /** Index of the next unused answer. */
    private int next;
    /** The question the run stopped at, if any. */
    private Question pending;
    /** A ScenarioException thrown by a bad answer; kept because Forge may swallow exceptions thrown from controller methods. */
    private RuntimeException failure;
    /** Callback naming cards, players and abilities. */
    private Function<Object, String> describer = String::valueOf;

    /** Callback giving the machine-readable value of an object (the id an answer may use). */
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

    /** Cleans a Forge text (card numbers become scenario ids); returns null for null. */
    public String clean(final String text) {
        return text == null ? null : cleaner.apply(text);
    }

    /** The value that identifies this object in options and answers. */
    public String valueOf(final Object o) {
        return valuer.apply(o);
    }

    /** Whether the next decision will be answered by the scenario or asked (not left to the AI). */
    public boolean answersOrAsks() {
        return next < answers.size() || ask;
    }

    /** Sets the mode ({@code ask}) and the list of answers to use, in order. */
    public void configure(final boolean ask, final List<JsonElement> answers) {
        this.ask = ask;
        this.answers = answers == null ? List.of() : answers;
    }

    /** A readable name for an object or a list of objects ("nothing" if empty or null). */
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

    /** Turns recording on or off. */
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

    /** The AI's choices so far. */
    public List<Decision> all() {
        return decisions;
    }

    /** The questions that got an answer, in order. */
    public List<Answered> answered() {
        return answered;
    }

    /** The question the run stopped at, or null. */
    public Question pending() {
        return pending;
    }

    /** The error caused by an invalid answer, or null. */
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
     * @param player  who decides
     * @param kind    short label of the decision
     * @param source  the card or ability behind it
     * @param prompt  the question in words
     * @param options the legal answers
     * @param min     fewest options to choose
     * @param max     most options to choose
     * @param order   true if the answer is an ordering of all options
     * @param dflt    the AI's answer, as option values
     * @return the chosen option values (validated)
     * @throws NeedsInput in ask mode when the scenario has no answer left
     * @throws ScenarioException if the scenario's answer is not a valid option
     */
    public List<String> decide(final String player, final String kind, final String source, final String prompt,
                               final List<Option> options, final int min, final int max, final boolean order,
                               final List<String> dflt) {
        final Question q = new Question(next, player, kind, source, prompt, List.copyOf(options), min, max, order, dflt);
        // An answer is available: consume it.
        if (next < answers.size()) {
            final JsonElement a = answers.get(next);
            next++;
            // "default" means: let the engine's AI answer this one.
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
        // No answer, ask mode: remember the question and unwind the run with an exception.
        if (ask) {
            pending = q;
            throw new NeedsInput(q);
        }
        // Auto mode: the AI's choice stands, and the result lists it.
        decisions.add(new Decision(player, kind, source, prompt, labels(q, dflt)));
        return dflt;
    }

    /** The labels of the given option values, joined with commas, for display. */
    private static String labels(final Question q, final List<String> values) {
        final List<String> out = new ArrayList<>();
        for (final String v : values) {
            out.add(q.options().stream().filter(o -> o.value().equals(v)).map(Option::label).findFirst().orElse(v));
        }
        return out.isEmpty() ? "nothing" : String.join(", ", out);
    }

    /** Checks an answer (a value or a list of values) against the question and returns the option values it names. */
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
            // true/false in the scenario mean "yes"/"no".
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
