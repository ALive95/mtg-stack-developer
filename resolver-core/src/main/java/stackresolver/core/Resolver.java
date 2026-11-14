/*
 * Resolver.java: the front door of the engine. Scenario JSON in, result JSON out.
 *
 * Who uses it: resolver-cli (Main: resolve, golden, ...), the app (EngineHost, on its engine
 * thread), the golden tests, Golden, and ExpectChecker's callers. Everything else in this module
 * is a step of what run() does, in this order:
 *
 *   1. ScenarioParser.parse        JSON text -> Scenario (checks the file's shape)
 *   2. ScenarioLoader.load         Scenario -> Forge game with the board in place
 *   3. prelude actions             ActionPlayer.play + StepRunner.resolveNext, kept out of the result
 *   4. the actions                 ActionPlayer.play (-> PutPlayer.put in stack mode); "resolve" steps
 *   5. resolve what is left        StepRunner.resolveNext until the stack is empty
 *   6. build the result JSON       status, steps, final board, changes, log, events, expect checks
 *
 * If anything goes wrong a ScenarioException (or a question for the user, DecisionLog.NeedsInput)
 * unwinds to the catch blocks in run(Scenario), which turn it into a status and problems. The
 * result format "stack-result/1" is described in docs/scenario-format.md.
 */
package stackresolver.core;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import forge.game.GameLogEntry;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import stackresolver.core.engine.ActionPlayer;
import stackresolver.core.engine.DecisionLog;
import stackresolver.core.engine.EventRecorder;
import stackresolver.core.engine.RunContext;
import stackresolver.core.engine.ScenarioLoader;
import stackresolver.core.engine.StepRunner;
import stackresolver.core.engine.SyntheticCards;
import stackresolver.core.scenario.Scenario;
import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.scenario.ScenarioParser;
import stackresolver.core.scenario.Status;

/**
 * Runs a scenario end to end and describes what happened as JSON ({@code stack-result/1}):
 * status, problems, assumptions, warnings, the AI's decisions, the stack before resolving, each
 * resolution step, the final board, what changed, the game log, and the {@code expect} checks.
 * Never throws: errors become a status. Requires {@link ForgeBootstrap} first.
 */
public final class Resolver {
    private Resolver() {
    }

    /** The Forge commit the engine is built from (update together with the submodule). */
    public static final String FORGE_COMMIT = "07d4f918";
    /** Value of the result's {@code format} field. */
    public static final String RESULT_FORMAT = "stack-result/1";

    /** Shared JSON writer: pretty-printed, and "<" ">" "'" are not escaped (card texts contain them). */
    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Runs a scenario given as JSON text. */
    public static JsonObject run(final String scenarioJson) {
        final JsonElement root;
        try {
            root = JsonParser.parseString(scenarioJson);
        } catch (final RuntimeException e) {
            return failed(null, ScenarioException.invalid("", "not valid JSON: " + e.getMessage()));
        }
        return run(root);
    }

    /** Runs a scenario given as a parsed JSON tree (the app builds scenarios this way). */
    public static JsonObject run(final JsonElement scenarioJson) {
        final Scenario s;
        try {
            s = ScenarioParser.parse(scenarioJson);
        } catch (final ScenarioException e) {
            return failed(scenarioJson, e);
        }
        return run(s);
    }

    /** The result of a scenario that could not even be started: status and problems only (plus the expect check, so golden tests of invalid scenarios work). */
    private static JsonObject failed(final JsonElement scenarioJson, final ScenarioException e) {
        final JsonObject out = header(null);
        out.addProperty("status", e.status.json);
        out.add("problems", problems(e.problems));
        if (scenarioJson != null && scenarioJson.isJsonObject() && scenarioJson.getAsJsonObject().has("expect")) {
            out.add("expect", ExpectChecker.check(scenarioJson.getAsJsonObject().get("expect").getAsJsonObject(), out));
        }
        return out;
    }

    /** The first fields every result has: format, scenario name, engine version. */
    private static JsonObject header(final Scenario s) {
        final JsonObject out = new JsonObject();
        out.addProperty("format", RESULT_FORMAT);
        if (s != null && s.name() != null) {
            out.addProperty("scenario", s.name());
        }
        out.addProperty("engine", "forge@" + FORGE_COMMIT);
        return out;
    }

    /**
     * Runs a parsed scenario. This is the main method: see the file header for the sequence. The
     * result is built from whatever state the run reached, even when it stopped early.
     */
    public static JsonObject run(final Scenario s) {
        final RunContext ctx = new RunContext(s);
        final JsonObject out = header(s);
        Status status = Status.RESOLVED;
        List<ScenarioException.Problem> problems = List.of();
        // timeline: the stack after each action; steps: one entry per resolution.
        final JsonArray timeline = new JsonArray();
        final JsonArray steps = new JsonArray();
        JsonArray stackBefore = new JsonArray();
        // Bookkeeping to report only what the real actions changed, not the prelude: event and log counts, where each card was, each player's life.
        JsonObject boardBefore = null;
        int preludeEvents = 0;
        int preludeLog = 0;
        final Map<String, String> zonesBefore = new HashMap<>();
        final Map<String, Integer> lifeBefore = new LinkedHashMap<>();
        try {
            // Mode "ask" or "auto" and the scenario's answers: the DecisionLog applies them in order.
            ctx.decisions.configure(s.options().askDecisions(), s.choices());
            ScenarioLoader.load(ctx);
            // prelude: history of this turn, fully resolved, kept out of the log
            for (final Scenario.Action a : s.prelude()) {
                if (a instanceof Scenario.Play p) {
                    ActionPlayer.play(ctx, p, s.options().checkTiming());
                }
                while (StepRunner.canContinue(ctx)) {
                    StepRunner.resolveNext(ctx);
                }
            }
            ctx.assumptions.clear(); // the prelude's own assumptions are history too
            preludeEvents = ctx.events.size();
            preludeLog = ctx.game.getGameLog().getLogEntries(null).size();
            snapshotZones(ctx, zonesBefore);
            for (final Map.Entry<String, Player> e : ctx.players.entrySet()) {
                lifeBefore.put(e.getKey(), e.getValue().getLife());
            }
            // From here on decisions are recorded, asked or answered; before, the AI decided silently.
            ctx.decisions.enable(true);

            for (final Scenario.Action a : s.actions()) {
                if (a instanceof Scenario.Play p) {
                    ActionPlayer.play(ctx, p, s.options().checkTiming());
                } else if (a instanceof Scenario.Resolve r) {
                    int n = r.count();
                    // A "resolve" step: n objects, or all of them if the count is -1.
                    while ((n < 0 || n-- > 0) && StepRunner.canContinue(ctx)) {
                        steps.add(resolveStep(ctx, steps.size() + 1, s.options().boards()));
                    }
                }
                final JsonObject t = new JsonObject();
                t.addProperty("action", a.path());
                t.add("stack", stack(ctx));
                timeline.add(t);
            }
            stackBefore = stack(ctx);
            if (s.options().boards()) {
                boardBefore = finalState(ctx);
            }
            // Whatever is still on the stack resolves, one object per step.
            while (StepRunner.canContinue(ctx)) {
                steps.add(resolveStep(ctx, steps.size() + 1, s.options().boards()));
            }
            status = afterChecks(ctx);
            // Strict mode: any choice the AI had to make makes the status needs_input.
            if (s.options().strict() && !ctx.decisions.all().isEmpty() && status == Status.RESOLVED) {
                status = Status.NEEDS_INPUT;
                problems = ctx.decisions.all().stream()
                        .map(d -> new ScenarioException.Problem("", "strict mode: " + d.player() + " would have to decide (" + d.kind()
                                + (d.source() == null ? "" : ", " + d.source()) + ")"))
                        .toList();
            }
        // The run reached a question: the question itself is read from the DecisionLog below.
        } catch (final DecisionLog.NeedsInput e) {
            status = Status.NEEDS_INPUT;
        } catch (final ScenarioException e) {
            status = e.status;
            problems = e.problems;
        // A bug in the engine or in Forge: report it as a status, with the top of the stack trace, instead of crashing the caller.
        } catch (final RuntimeException | StackOverflowError e) {
            status = Status.ENGINE_ERROR;
            final StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            final String[] lines = sw.toString().split("\\R");
            problems = List.of(new ScenarioException.Problem("", e + " | " + String.join(" | ",
                    java.util.Arrays.asList(lines).subList(1, Math.min(lines.length, 8)))));
        }

        // a question or a bad answer may have been caught inside Forge on its way out: they still count
        final DecisionLog.Question question = ctx.decisions.pending();
        if (ctx.decisions.failure() instanceof ScenarioException bad && status != Status.INVALID_SCENARIO) {
            status = bad.status;
            problems = bad.problems;
        } else if (question != null) {
            status = Status.NEEDS_INPUT;
            problems = List.of(new ScenarioException.Problem("choices[" + question.index() + "]",
                    question.player() + ": " + question.prompt()));
        }
        if (status == Status.RESOLVED && ctx.decisions.unusedAnswers() > 0) {
            ctx.warnings.add(ctx.decisions.unusedAnswers() + " answer(s) in \"choices\" were not needed");
        }

        out.addProperty("status", status.json);
        if (question != null && status == Status.NEEDS_INPUT) {
            out.add("question", questionJson(question));
            if (ctx.game != null) {
                out.add("stackNow", stack(ctx)); // where the run stopped (top first)
            }
        }
        if (!problems.isEmpty()) {
            out.add("problems", problems(problems));
        }
        out.add("assumptions", strings(ctx.assumptions));
        out.add("warnings", strings(ctx.warnings));
        out.add("answers", ctx.decisions.answersJson());
        out.add("aiDecisions", decisions(ctx.decisions.all()));
        if (ctx.game != null) {
            out.add("timeline", timeline);
            out.add("stackBeforeResolving", stackBefore);
            if (boardBefore != null) {
                out.add("boardBeforeResolving", boardBefore);
            }
            out.add("steps", steps);
            out.add("final", finalState(ctx));
            out.add("changes", changes(ctx, zonesBefore, lifeBefore));
            out.add("log", gameLog(ctx, preludeLog));
            final JsonArray ev = new JsonArray();
            for (final var e : ctx.events.since(preludeEvents)) {
                ev.add(EventRecorder.line(e));
            }
            out.add("events", ev);
        }
        // The scenario's own checks (golden tests); they run on the finished result JSON.
        if (s.expect() != null) {
            out.add("expect", ExpectChecker.check(s.expect(), out));
        }
        return out;
    }

    // ---- checks after the run -----------------------------------------------------------------------

    /** Checks done after the stack is empty: game over, unknown cards that mattered, placeholder targets that left. Returns the status. */
    private static Status afterChecks(final RunContext ctx) {
        Status status = Status.RESOLVED;
        if (ctx.game.isGameOver()) {
            final List<String> losers = new ArrayList<>();
            for (final Player p : ctx.game.getRegisteredPlayers()) {
                if (p.hasLost()) {
                    losers.add(p.getName());
                }
            }
            ctx.warnings.add("the game ended" + (losers.isEmpty() ? "" : ": " + String.join(", ", losers) + " lost")
                    + "; the rest of the stack was not resolved");
        }
        // Unknown (hidden) cards that moved to a graveyard or exile are assumed not to matter; on the battlefield or stack they make the result incomplete.
        final Map<String, Integer> unknownMoved = new LinkedHashMap<>();
        // getCardsIn collects all cards in the given zones, from both players.
        for (final Card c : ctx.game.getCardsIn(List.of(ZoneType.Battlefield, ZoneType.Stack, ZoneType.Graveyard, ZoneType.Exile))) {
            if (SyntheticCards.isUnknown(c)) {
                if (c.isInZone(ZoneType.Battlefield) || c.isInZone(ZoneType.Stack)) {
                    status = Status.INCOMPLETE_INFORMATION;
                    ctx.warnings.add("an unknown card of " + c.getOwner().getName() + " was put onto the "
                            + c.getZone().getZoneType().name().toLowerCase() + ": the result depends on which card it is;"
                            + " list the relevant cards of that zone");
                } else {
                    unknownMoved.merge(c.getOwner().getName() + "'s " + c.getZone().getZoneType().name().toLowerCase(), 1, Integer::sum);
                }
            }
        }
        unknownMoved.forEach((where, n) -> ctx.assumptions.add(n + " unknown card(s) went to " + where
                + "; assumed their identity does not matter"));
        for (final Map.Entry<String, Integer> e : ctx.ids().entrySet()) {
            final Card c = ctx.game.findById(e.getValue());
            if (c != null && SyntheticCards.isPlaceholder(c) && !c.isInZone(ZoneType.Battlefield)) {
                ctx.warnings.add("the placeholder target [" + e.getKey() + "] left the battlefield (to "
                        + c.getZone().getZoneType().name().toLowerCase() + "): if that matters, name the real target");
            }
        }
        return status;
    }

    // ---- JSON pieces ------------------------------------------------------------------------------

    /** The problems as a JSON list of {path, message}. */
    private static JsonArray problems(final List<ScenarioException.Problem> ps) {
        final JsonArray a = new JsonArray();
        for (final ScenarioException.Problem p : ps) {
            final JsonObject o = new JsonObject();
            o.addProperty("path", p.path());
            o.addProperty("message", p.message());
            a.add(o);
        }
        return a;
    }

    /** A question for the user as JSON: index, options, the default, and a sentence on how to answer. */
    private static JsonObject questionJson(final DecisionLog.Question q) {
        final JsonObject o = new JsonObject();
        o.addProperty("index", q.index());
        o.addProperty("player", q.player());
        o.addProperty("kind", q.kind());
        if (q.source() != null) {
            o.addProperty("source", q.source());
        }
        o.addProperty("prompt", q.prompt());
        final JsonArray opts = new JsonArray();
        for (final DecisionLog.Option op : q.options()) {
            final JsonObject x = new JsonObject();
            x.addProperty("value", op.value());
            x.addProperty("label", op.label());
            opts.add(x);
        }
        o.add("options", opts);
        if (q.order()) {
            o.addProperty("order", true);
        } else {
            o.addProperty("min", q.min());
            o.addProperty("max", q.max());
        }
        final JsonArray d = new JsonArray();
        q.dflt().forEach(d::add);
        o.add("default", d);
        o.addProperty("howToAnswer", q.order()
                ? "add to \"choices\" the list of all option values in the order you want"
                : q.max() == 1 && q.min() == 1 ? "add the option value to \"choices\" (or \"default\")"
                : "add to \"choices\" a list of " + (q.min() == q.max() ? q.min() : q.min() + " to " + q.max())
                + " option values (or \"default\")");
        return o;
    }

    /** A list of texts as a JSON array. */
    private static JsonArray strings(final List<String> l) {
        final JsonArray a = new JsonArray();
        l.forEach(a::add);
        return a;
    }

    /** The AI's decisions as JSON. */
    private static JsonArray decisions(final List<DecisionLog.Decision> ds) {
        final JsonArray a = new JsonArray();
        for (final DecisionLog.Decision d : ds) {
            final JsonObject o = new JsonObject();
            o.addProperty("player", d.player());
            o.addProperty("kind", d.kind());
            if (d.source() != null) {
                o.addProperty("source", d.source());
            }
            if (d.prompt() != null) {
                o.addProperty("prompt", d.prompt());
            }
            o.addProperty("choice", d.choice());
            a.add(o);
        }
        return a;
    }

    /** A short name for something in the result: a player's id, a card's scenario id, or a description. */
    private static String ref(final RunContext ctx, final Object o) {
        if (o instanceof Player p) {
            return p.getName();
        }
        if (o instanceof Card c) {
            return ctx.idOf(c);
        }
        return ctx.describe(o);
    }

    /** The stack as JSON, top first: position, source, kind (spell, ability, trigger, copy), controller, text, targets. */
    private static JsonArray stack(final RunContext ctx) {
        final JsonArray a = new JsonArray();
        int pos = 1;
        // A MagicStack iterates from the top down; position 1 is the object that resolves next.
        for (final SpellAbilityStackInstance si : ctx.game.getStack()) {
            final SpellAbility sa = si.getSpellAbility();
            final JsonObject o = new JsonObject();
            o.addProperty("position", pos++);
            o.addProperty("source", ctx.idOf(si.getSourceCard()));
            o.addProperty("name", si.getSourceCard().getName());
            // A trigger is a stack entry of its own kind; a copy is marked on the ability; otherwise a spell or an activated ability.
            o.addProperty("kind", si.isTrigger() ? "trigger" : sa.isCopied() ? "copy" : sa.isSpell() ? "spell" : "ability");
            o.addProperty("controller", sa.getActivatingPlayer() == null ? null : sa.getActivatingPlayer().getName());
            o.addProperty("text", ctx.clean(si.getStackDescription()));
            final JsonArray targets = new JsonArray();
            // Targets can belong to the ability or to its sub-abilities.
            for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
                if (s.usesTargeting()) {
                    for (final GameObject t : s.getTargets()) {
                        targets.add(ref(ctx, t));
                    }
                }
            }
            if (!targets.isEmpty()) {
                o.add("targets", targets);
            }
            a.add(o);
        }
        return a;
    }

    /** Resolves the top object and describes the step, including what it changed on the board. */
    private static JsonObject resolveStep(final RunContext ctx, final int n, final boolean board) {
        final Map<String, String> zones = new HashMap<>();
        snapshotZones(ctx, zones);
        final Map<String, Integer> life = new LinkedHashMap<>();
        ctx.players.forEach((id, p) -> life.put(id, p.getLife()));
        final JsonObject o = step(ctx, StepRunner.resolveNext(ctx), n);
        o.add("changes", changes(ctx, zones, life));
        if (board) {
            o.add("board", finalState(ctx));
        }
        return o;
    }

    /** One resolution as JSON: what resolved, how it ended, what is left on the stack. */
    private static JsonObject step(final RunContext ctx, final StepRunner.Step st, final int n) {
        final JsonObject o = new JsonObject();
        o.addProperty("step", n);
        o.addProperty("resolved", st.resolvedText());
        o.addProperty("source", ctx.idOf(st.resolved().getSourceCard()));
        o.addProperty("name", st.resolved().getSourceCard().getName());
        o.addProperty("outcome", st.fizzled() ? "countered on resolution (all targets illegal)" : "resolved");
        if (!st.removedWithoutResolving().isEmpty()) {
            o.add("removedFromStack", strings(st.removedWithoutResolving()));
        }
        o.add("stackAfter", stack(ctx));
        return o;
    }

    /** Remembers where every card is ("A's hand", "stack", ...), to compare before and after. */
    private static void snapshotZones(final RunContext ctx, final Map<String, String> into) {
        // getCardsInGame includes hidden unknown cards; they are told apart by their name later.
        for (final Card c : ctx.game.getCardsInGame()) {
            into.put(ctx.idOf(c), where(c)); // unknown cards too ("unknown#<n>"), counted together in changes
        }
    }

    /** Human-readable position of a card: "A's battlefield", "stack", "B's graveyard". */
    private static String where(final Card c) {
        final ZoneType z = c.getZone() == null ? null : c.getZone().getZoneType();
        final String zone = z == null ? "outside the game" : z.name().toLowerCase();
        return z == ZoneType.Battlefield ? c.getController().getName() + "'s battlefield"
                : z == ZoneType.Stack ? "stack" : c.getOwner().getName() + "'s " + zone;
    }

    /** The board as JSON: life, poison, permanents, and the other zones (unknown cards are only counted). */
    private static JsonObject finalState(final RunContext ctx) {
        final JsonObject players = new JsonObject();
        for (final Map.Entry<String, Player> e : ctx.players.entrySet()) {
            final Player p = e.getValue();
            final JsonObject po = new JsonObject();
            po.addProperty("life", p.getLife());
            if (p.getPoisonCounters() > 0) {
                po.addProperty("poison", p.getPoisonCounters());
            }
            final JsonArray bf = new JsonArray();
            for (final Card c : sorted(ctx, p.getCardsIn(ZoneType.Battlefield))) {
                bf.add(permanent(ctx, c));
            }
            po.add("battlefield", bf);
            for (final ZoneType z : List.of(ZoneType.Hand, ZoneType.Graveyard, ZoneType.Exile)) {
                final JsonArray list = new JsonArray();
                int unknown = 0;
                for (final Card c : sorted(ctx, p.getCardsIn(z))) {
                    if (SyntheticCards.isUnknown(c)) {
                        unknown++;
                        continue;
                    }
                    final JsonObject co = new JsonObject();
                    co.addProperty("id", ctx.idOf(c));
                    co.addProperty("name", c.getName());
                    list.add(co);
                }
                po.add(z.name().toLowerCase(), list);
                if (unknown > 0) {
                    po.addProperty(z.name().toLowerCase() + "Unknown", unknown);
                }
            }
            po.addProperty("librarySize", p.getCardsIn(ZoneType.Library).size());
            players.add(e.getKey(), po);
        }
        final JsonObject o = new JsonObject();
        o.add("players", players);
        o.addProperty("stackEmpty", ctx.game.getStack().isEmpty());
        return o;
    }

    /** Cards in a stable order (by scenario id), so results are the same on every run. */
    private static List<Card> sorted(final RunContext ctx, final Iterable<Card> cards) {
        final List<Card> l = new ArrayList<>();
        cards.forEach(l::add);
        l.sort((x, y) -> ctx.idOf(x).compareTo(ctx.idOf(y)));
        return l;
    }

    /** One permanent as JSON, with only the fields that are not default (tapped, damage, counters, ...). */
    private static JsonObject permanent(final RunContext ctx, final Card c) {
        final JsonObject o = new JsonObject();
        o.addProperty("id", ctx.idOf(c));
        o.addProperty("name", c.getName());
        if (c.getOwner() != c.getController()) {
            o.addProperty("owner", c.getOwner().getName());
        }
        if (c.isToken()) {
            o.addProperty("token", true);
        }
        if (c.isCreature()) {
            o.addProperty("power", c.getNetPower());
            o.addProperty("toughness", c.getNetToughness());
        }
        if (c.isTapped()) {
            o.addProperty("tapped", true);
        }
        if (c.getDamage() > 0) {
            o.addProperty("damage", c.getDamage());
        }
        if (!c.getCounters().isEmpty()) {
            final JsonObject co = new JsonObject();
            for (final var e : c.getCounters().entrySet()) {
                co.addProperty(e.getElement().getName(), e.getCount());
            }
            o.add("counters", co);
        }
        if (c.getAttachedTo() != null) {
            o.addProperty("attachedTo", ref(ctx, c.getAttachedTo()));
        }
        return o;
    }

    /**
     * What changed between a snapshot and now: life deltas, cards that moved between zones, and cards that
     * appeared (tokens, copies). Unknown cards are counted together instead of listed.
     */
    private static JsonObject changes(final RunContext ctx, final Map<String, String> before, final Map<String, Integer> lifeBefore) {
        final JsonObject o = new JsonObject();
        final JsonObject life = new JsonObject();
        for (final Map.Entry<String, Player> e : ctx.players.entrySet()) {
            final Integer b = lifeBefore.get(e.getKey());
            if (b != null && b != e.getValue().getLife()) {
                life.addProperty(e.getKey(), e.getValue().getLife() - b);
            }
        }
        o.add("life", life);
        final JsonArray moved = new JsonArray();
        final JsonArray created = new JsonArray();
        final Map<String, String> after = new HashMap<>();
        snapshotZones(ctx, after);
        // Cards a "cast by name" action created in a hand etc. count as having been there before.
        ctx.createdByActions.forEach(before::putIfAbsent);
        final List<String> ids = new ArrayList<>(after.keySet());
        Collections.sort(ids);
        final Map<String, Integer> unknownMoves = new LinkedHashMap<>();
        for (final String id : ids) {
            if (id.startsWith("unknown#")) {
                final String was = before.get(id);
                if (was != null && !was.equals(after.get(id))) {
                    // A \u0000 character joins "from" and "to" into one key so identical moves can be counted.
                    unknownMoves.merge(was + "\u0000" + after.get(id), 1, Integer::sum);
                }
                continue;
            }
            final String now = after.get(id);
            final String was = before.get(id);
            final Card c = ctx.card(id);
            if (was == null) {
                if (c != null && (SyntheticCards.isPlaceholder(c) || c.isCopiedSpell())) {
                    continue; // placeholders are not news; copies of spells are on the stack only
                }
                final JsonObject x = new JsonObject();
                x.addProperty("id", id);
                x.addProperty("name", c == null ? id : c.getName());
                x.addProperty("to", now);
                created.add(x);
            } else if (!was.equals(now)) {
                final JsonObject x = new JsonObject();
                x.addProperty("id", id);
                x.addProperty("name", c == null ? id : c.getName());
                x.addProperty("from", was);
                x.addProperty("to", now);
                moved.add(x);
            }
        }
        // Cards that were in the game before and are gone now (e.g. a token that ceased to exist, a spell copy).
        for (final String id : before.keySet()) {
            if (!after.containsKey(id) && !id.startsWith("unknown#") && !"stack".equals(before.get(id))) {
                final JsonObject x = new JsonObject();
                x.addProperty("id", id);
                x.addProperty("from", before.get(id));
                x.addProperty("to", "outside the game");
                moved.add(x);
            }
        }
        for (final Map.Entry<String, Integer> e : unknownMoves.entrySet()) {
            final String[] fromTo = e.getKey().split("\u0000");
            final JsonObject x = new JsonObject();
            x.addProperty("name", e.getValue() + " unknown card" + (e.getValue() == 1 ? "" : "s"));
            x.addProperty("count", e.getValue());
            x.addProperty("from", fromTo[0]);
            x.addProperty("to", fromTo[1]);
            moved.add(x);
        }
        o.add("moved", moved);
        o.add("created", created);
        return o;
    }

    /** Forge's game log as JSON text lines, oldest first, skipping the first {@code skip} (the prelude). */
    private static JsonArray gameLog(final RunContext ctx, final int skip) {
        // getLogEntries(null) returns every entry, newest first, so reverse it.
        final List<GameLogEntry> entries = new ArrayList<>(ctx.game.getGameLog().getLogEntries(null));
        Collections.reverse(entries);
        final JsonArray a = new JsonArray();
        for (int i = skip; i < entries.size(); i++) {
            a.add(entries.get(i).type() + ": " + ctx.clean(entries.get(i).message()));
        }
        return a;
    }
}
