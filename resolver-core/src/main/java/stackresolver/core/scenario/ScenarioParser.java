/*
 * ScenarioParser.java: turns the scenario JSON text into a Scenario object, or a list of problems.
 *
 * Who uses it: Resolver.run (first step of every run), the CLI's "validate" command, and the app
 * (through Resolver). It never touches Forge and never looks at card names: it only checks the
 * shape of the file (known field names, right types, exactly one of "put"/"cast"/"activate", ...)
 * and that ids and references are consistent. Card names are checked later, in ScenarioLoader.
 *
 * Design: instead of stopping at the first mistake, every check calls problem(...) and goes on,
 * so the user sees all mistakes at once, each with its JSON path (such as "actions[1].targets").
 * The parser object is created per parse call and holds the list of problems found so far.
 *
 * The field names are documented in docs/scenario-format.md; the JSON library is Gson
 * (JsonObject, JsonArray, JsonPrimitive are its tree types).
 */
package stackresolver.core.scenario;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import stackresolver.core.scenario.Scenario.Action;
import stackresolver.core.scenario.Scenario.CardSpec;
import stackresolver.core.scenario.Scenario.Options;
import stackresolver.core.scenario.Scenario.Play;
import stackresolver.core.scenario.Scenario.PlayerSpec;
import stackresolver.core.scenario.Scenario.Resolve;
import stackresolver.core.util.Names;

/**
 * Reads a scenario from JSON and checks its structure and internal consistency (layers 1 and 2:
 * shape and types, then ids and references). Card names and engine legality are checked later,
 * when the game is built. All problems found are reported together, each with its JSON path.
 */
public final class ScenarioParser {

    /** Problems found so far; if non-empty at the end of parse(), they are thrown together. */
    private final List<ScenarioException.Problem> problems = new ArrayList<>();

    /** Only used through the static parse methods. */
    private ScenarioParser() {
    }

    /**
     * Parses and checks scenario JSON text.
     *
     * @throws ScenarioException with status invalid_scenario if the text is not JSON or the scenario has problems
     */
    public static Scenario parse(final String json) {
        final JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (final JsonParseException e) {
            throw ScenarioException.invalid("", "not valid JSON: " + rootCause(e));
        }
        return parse(root);
    }

    /** Same as {@link #parse(String)} for JSON that is already parsed (the app builds scenarios as a tree). */
    public static Scenario parse(final JsonElement root) {
        final ScenarioParser p = new ScenarioParser();
        final Scenario s = p.scenario(root);
        if (!p.problems.isEmpty()) {
            throw new ScenarioException(Status.INVALID_SCENARIO, p.problems);
        }
        return s;
    }

    /** The innermost cause of an exception: Gson wraps the useful message several levels down. */
    private static String rootCause(final Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage();
    }

    // ---- small typed accessors that record problems instead of throwing -------------------------

    /** Records a problem at a JSON path; parsing goes on. */
    private void problem(final String path, final String message) {
        problems.add(new ScenarioException.Problem(path, message));
    }

    /** Path of a field: "actions[1]" + "targets" gives "actions[1].targets". */
    private static String at(final String path, final String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    /** Path of a list element: "players" + 0 gives "players[0]". */
    private static String at(final String path, final int i) {
        return path + "[" + i + "]";
    }

    /** The element as an object, or null (with a problem recorded) if it is something else. */
    private JsonObject object(final JsonElement e, final String path) {
        if (e == null || !e.isJsonObject()) {
            problem(path, "expected an object");
            return null;
        }
        return e.getAsJsonObject();
    }

    /** Records a problem for every key of the object that is not in the allowed set: catches typos such as "tagets". */
    private void onlyKeys(final JsonObject o, final String path, final Set<String> allowed) {
        for (final String k : o.keySet()) {
            if (!allowed.contains(k)) {
                problem(at(path, k), "unknown field" + Names.didYouMean(k, allowed));
            }
        }
    }

    /** A string field (numbers are accepted and read as text); null if absent, with a problem if it is required. */
    private String str(final JsonObject o, final String key, final String path, final boolean required) {
        final JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) {
            if (required) {
                problem(at(path, key), "required");
            }
            return null;
        }
        if (e.isJsonPrimitive() && (e.getAsJsonPrimitive().isString() || e.getAsJsonPrimitive().isNumber())) {
            return e.getAsString();
        }
        problem(at(path, key), "expected a string");
        return null;
    }

    /** A whole-number field at least {@code min}; null if absent, or if invalid (with a problem recorded). */
    private Integer integer(final JsonObject o, final String key, final String path, final int min) {
        final JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) {
            return null;
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
            final double d = e.getAsDouble();
            if (d == Math.rint(d) && d >= min && d <= Integer.MAX_VALUE) {
                return (int) d;
            }
        }
        problem(at(path, key), "expected a whole number" + (min > Integer.MIN_VALUE ? " ≥ " + min : ""));
        return null;
    }

    /** A true/false field with a default for the absent case. */
    private boolean bool(final JsonObject o, final String key, final String path, final boolean dflt) {
        final JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) {
            return dflt;
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()) {
            return e.getAsBoolean();
        }
        problem(at(path, key), "expected true or false");
        return dflt;
    }

    /** A list field; null if absent (or not a list, with a problem recorded). */
    private JsonArray array(final JsonObject o, final String key, final String path) {
        final JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) {
            return null;
        }
        if (!e.isJsonArray()) {
            problem(at(path, key), "expected a list");
            return null;
        }
        return e.getAsJsonArray();
    }

    /** A list of strings; a single string is accepted as a one-element list. */
    private List<String> strings(final JsonElement e, final String path) {
        final List<String> out = new ArrayList<>();
        if (e == null || e.isJsonNull()) {
            return out;
        }
        if (e.isJsonPrimitive()) {
            out.add(e.getAsString());
            return out;
        }
        if (!e.isJsonArray()) {
            problem(path, "expected a string or a list of strings");
            return out;
        }
        int i = 0;
        for (final JsonElement x : e.getAsJsonArray()) {
            if (x.isJsonPrimitive()) {
                out.add(x.getAsString());
            } else {
                problem(at(path, i), "expected a string");
            }
            i++;
        }
        return out;
    }

    // ---- the scenario ------------------------------------------------------------------------------

    private static final Set<String> TOP_KEYS = Set.of("format", "name", "description", "rngSeed", "turn", "players",
            "prelude", "actions", "options", "expect", "forgeCommit", "choices");

    /** Parses the whole top-level object, field by field; returns null only if the root is not an object. */
    private Scenario scenario(final JsonElement rootEl) {
        final JsonObject root = object(rootEl, "");
        if (root == null) {
            return null;
        }
        onlyKeys(root, "", TOP_KEYS);
        final String format = str(root, "format", "", true);
        if (format != null && !format.equals(Scenario.FORMAT)) {
            problem("format", "unsupported format \"" + format + "\" (this version reads \"" + Scenario.FORMAT + "\")");
        }
        final String name = str(root, "name", "", false);
        final JsonElement seedEl = root.get("rngSeed");
        long seed = 0;
        if (seedEl != null && !seedEl.isJsonNull()) {
            if (seedEl.isJsonPrimitive() && seedEl.getAsJsonPrimitive().isNumber()) {
                seed = seedEl.getAsLong();
            } else {
                problem("rngSeed", "expected a number");
            }
        }

        // players
        final List<PlayerSpec> players = new ArrayList<>();
        final JsonArray pa = array(root, "players", "");
        if (pa == null) {
            if (!root.has("players")) {
                problem("players", "required");
            }
        } else {
            for (int i = 0; i < pa.size(); i++) {
                final PlayerSpec ps = player(pa.get(i), at("players", i));
                if (ps != null) {
                    players.add(ps);
                }
            }
            if (pa.size() != 2) {
                problem("players", "exactly two players are supported for now (got " + pa.size() + ")");
            }
        }

        // turn
        String active = players.isEmpty() ? null : players.get(0).id();
        String phase = "MAIN1";
        final JsonElement turnEl = root.get("turn");
        if (turnEl != null) {
            final JsonObject turn = object(turnEl, "turn");
            if (turn != null) {
                onlyKeys(turn, "turn", Set.of("active", "phase"));
                final String a = str(turn, "active", "turn", false);
                if (a != null) {
                    active = a;
                }
                final String ph = str(turn, "phase", "turn", false);
                if (ph != null) {
                    phase = phaseName(ph, "turn.phase");
                }
            }
        }

        // "prelude" and "actions" share the same action syntax.
        final List<Action> prelude = actions(array(root, "prelude", ""), "prelude");
        final List<Action> actions = actions(array(root, "actions", ""), "actions");
        if (!root.has("actions")) {
            problem("actions", "required");
        }

        // Defaults: not strict, check timing, ask questions, no boards.
        Options options = new Options(false, true, true, false);
        final JsonElement optEl = root.get("options");
        if (optEl != null) {
            final JsonObject o = object(optEl, "options");
            if (o != null) {
                onlyKeys(o, "options", Set.of("strict", "checkTiming", "decisions", "boards"));
                final String d = str(o, "decisions", "options", false);
                if (d != null && !d.equals("ask") && !d.equals("auto")) {
                    problem("options.decisions", "\"ask\" (questions, the default) or \"auto\" (the AI decides)");
                }
                options = new Options(bool(o, "strict", "options", false), bool(o, "checkTiming", "options", true),
                        !"auto".equals(d), bool(o, "boards", "options", false));
            }
        }

        // answers to the questions asked during resolution, in order
        final List<JsonElement> choices = new ArrayList<>();
        final JsonArray ca = array(root, "choices", "");
        if (ca != null) {
            for (int i = 0; i < ca.size(); i++) {
                final JsonElement c = ca.get(i);
                boolean ok = c.isJsonPrimitive();
                if (c.isJsonArray()) {
                    ok = true;
                    for (final JsonElement x : c.getAsJsonArray()) {
                        ok &= x.isJsonPrimitive();
                    }
                }
                if (!ok) {
                    problem(at("choices", i), "expected a value (\"yes\", 2, \"bears\", \"default\") or a list of values");
                }
                choices.add(c);
            }
        }

        JsonObject expect = null;
        final JsonElement exEl = root.get("expect");
        if (exEl != null) {
            expect = object(exEl, "expect");
            if (expect != null) {
                onlyKeys(expect, "expect", Set.of("status", "life", "battlefield", "hand", "graveyard", "exile",
                        "stack", "fizzled", "countered", "warnings", "assumptions", "aiDecisions", "question", "answers"));
            }
        }

        final Scenario s = new Scenario(format, name, seed, active, phase, players, prelude, actions, options, choices, expect);
        // Second pass: ids unique, "@id" references point to an earlier action, players exist.
        crossCheck(s);
        return s;
    }

    /** Phase names Forge's PhaseType knows (the scenario uses the same words). */
    private static final List<String> PHASES = List.of("UNTAP", "UPKEEP", "DRAW", "MAIN1", "COMBAT_BEGIN",
            "COMBAT_DECLARE_ATTACKERS", "COMBAT_DECLARE_BLOCKERS", "COMBAT_FIRST_STRIKE_DAMAGE", "COMBAT_DAMAGE",
            "COMBAT_END", "MAIN2", "END_OF_TURN", "CLEANUP");
    /** Friendlier spellings ("main", "end step") that map to a real phase. */
    private static final Map<String, String> PHASE_ALIASES = Map.of("MAIN", "MAIN1", "PRECOMBAT_MAIN", "MAIN1",
            "POSTCOMBAT_MAIN", "MAIN2", "END", "END_OF_TURN", "END_STEP", "END_OF_TURN", "COMBAT", "COMBAT_BEGIN",
            "ATTACKERS", "COMBAT_DECLARE_ATTACKERS", "BLOCKERS", "COMBAT_DECLARE_BLOCKERS", "DAMAGE", "COMBAT_DAMAGE");

    /** Normalizes a phase name ("end step" becomes END_STEP then END_OF_TURN) and rejects unknown ones with a hint. */
    private String phaseName(final String s, final String path) {
        final String u = s.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        if (PHASES.contains(u)) {
            return u;
        }
        if (PHASE_ALIASES.containsKey(u)) {
            return PHASE_ALIASES.get(u);
        }
        problem(path, "unknown phase \"" + s + "\"" + Names.didYouMean(s, PHASES));
        return "MAIN1";
    }

    private static final Set<String> PLAYER_KEYS = Set.of("id", "life", "battlefield", "hand", "graveyard", "exile", "library");

    /** One entry of {@code players}: id, life and one list per zone present in the JSON. */
    private PlayerSpec player(final JsonElement e, final String path) {
        final JsonObject o = object(e, path);
        if (o == null) {
            return null;
        }
        onlyKeys(o, path, PLAYER_KEYS);
        final String id = str(o, "id", path, true);
        final Integer life = integer(o, "life", path, Integer.MIN_VALUE);
        final Map<String, List<CardSpec>> zones = new LinkedHashMap<>();
        for (final String z : Scenario.ZONES) {
            final JsonArray a = array(o, z, path);
            if (a == null) {
                continue;
            }
            final List<CardSpec> cards = new ArrayList<>();
            for (int i = 0; i < a.size(); i++) {
                final CardSpec c = card(a.get(i), at(at(path, z), i), z);
                if (c != null) {
                    cards.add(c);
                }
            }
            zones.put(z, cards);
        }
        return new PlayerSpec(id, life == null ? PlayerSpec.DEFAULT_LIFE : life, zones, path);
    }

    private static final Set<String> CARD_KEYS = Set.of("id", "card", "token", "unknown", "count", "tapped", "counters",
            "damage", "summoningSick", "attachedTo", "faceDown", "transformed", "controller");

    /**
     * One card entry of a zone. A plain string is a shorthand for {@code {"card": name}}; an object
     * can have counters, tapped, etc. but only one of card, token or unknown.
     */
    private CardSpec card(final JsonElement e, final String path, final String zone) {
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            // shorthand: just the card name
            return new CardSpec(null, e.getAsString(), null, 0, 1, false, Map.of(), 0, false, null, false, false, null, path);
        }
        final JsonObject o = object(e, path);
        if (o == null) {
            return null;
        }
        onlyKeys(o, path, CARD_KEYS);
        final String id = str(o, "id", path, false);
        final String card = str(o, "card", path, false);
        final String token = str(o, "token", path, false);
        final Integer unknown = integer(o, "unknown", path, 1);
        final int kinds = (card != null ? 1 : 0) + (token != null ? 1 : 0) + (unknown != null ? 1 : 0);
        if (kinds != 1) {
            problem(path, "give exactly one of \"card\", \"token\" or \"unknown\"");
        }
        // Hidden cards make sense only where a player does not see the cards: library and hand.
        if (unknown != null && !(zone.equals("library") || zone.equals("hand"))) {
            problem(at(path, "unknown"), "unknown cards can only be in a library or a hand");
        }
        final Integer count = integer(o, "count", path, 1);
        // An id names exactly one card, so "count" would create several cards with the same id.
        if (count != null && id != null && count > 1) {
            problem(at(path, "count"), "an entry with an id stands for one card; drop \"count\" or \"id\"");
        }
        final Map<String, Integer> counters = new LinkedHashMap<>();
        final JsonElement ce = o.get("counters");
        if (ce != null) {
            final JsonObject co = object(ce, at(path, "counters"));
            if (co != null) {
                for (final String k : co.keySet()) {
                    final Integer n = integer(co, k, at(path, "counters"), 0);
                    if (n != null) {
                        counters.put(k, n);
                    }
                }
            }
        }
        final Integer damage = integer(o, "damage", path, 0);
        final boolean onBattlefield = zone.equals("battlefield");
        // These fields describe a permanent; in a hand or library they would be silently ignored, so reject them.
        for (final String k : List.of("tapped", "counters", "damage", "summoningSick", "attachedTo", "faceDown", "transformed", "controller")) {
            if (o.has(k) && !onBattlefield) {
                problem(at(path, k), "only for cards on the battlefield");
            }
        }
        return new CardSpec(id, card, token, unknown == null ? 0 : unknown, count == null ? 1 : count,
                bool(o, "tapped", path, false), counters, damage == null ? 0 : damage,
                bool(o, "summoningSick", path, false), str(o, "attachedTo", path, false),
                bool(o, "faceDown", path, false), bool(o, "transformed", path, false),
                str(o, "controller", path, false), path);
    }

    /** A list of actions ({@code prelude} or {@code actions}). */
    private List<Action> actions(final JsonArray a, final String path) {
        final List<Action> out = new ArrayList<>();
        if (a == null) {
            return out;
        }
        for (int i = 0; i < a.size(); i++) {
            final Action act = action(a.get(i), at(path, i));
            if (act != null) {
                out.add(act);
            }
        }
        return out;
    }

    private static final Set<String> PLAY_KEYS = Set.of("id", "player", "cast", "activate", "put", "from", "face", "alt",
            "ability", "trigger", "targets", "modes", "x", "kicker", "costs", "note");
    private static final Set<String> COST_KINDS = Set.of("sacrifice", "discard", "exile", "tap", "return");

    /**
     * One action: a "resolve" step, or a Play with exactly one verb (put, cast, activate). Returns null
     * if the structure is too broken to build anything.
     */
    private Action action(final JsonElement e, final String path) {
        final JsonObject o = object(e, path);
        if (o == null) {
            return null;
        }
        if (o.has("resolve")) {
            onlyKeys(o, path, Set.of("resolve", "note"));
            final JsonElement r = o.get("resolve");
            if (r.isJsonPrimitive() && r.getAsJsonPrimitive().isString() && r.getAsString().equals("all")) {
                return new Resolve(-1, path);
            }
            final Integer n = integer(o, "resolve", path, 1);
            return new Resolve(n == null ? 1 : n, path);
        }
        onlyKeys(o, path, PLAY_KEYS);
        final int verbs = (o.has("cast") ? 1 : 0) + (o.has("activate") ? 1 : 0) + (o.has("put") ? 1 : 0);
        if (verbs != 1) {
            problem(path, "give exactly one of \"put\", \"cast\", \"activate\" or \"resolve\"");
            return null;
        }
        // The verb's own key ("put", "cast" or "activate") holds the source: a card name or an instance id.
        final Scenario.Verb verb = o.has("put") ? Scenario.Verb.PUT : o.has("cast") ? Scenario.Verb.CAST : Scenario.Verb.ACTIVATE;
        final String verbKey = verb.name().toLowerCase(Locale.ROOT);
        final String source = str(o, verbKey, path, true);

        // "ability" / "trigger": true (the only one), a number (1-based) or a text fragment
        String ability = null;
        Integer abilityIndex = null;
        String trigger = null;
        Integer triggerIndex = null;
        for (final String k : List.of("ability", "trigger")) {
            final JsonElement ab = o.get(k);
            if (ab == null || ab.isJsonNull()) {
                continue;
            }
            String text = null;
            Integer index = null;
            if (ab.isJsonPrimitive() && ab.getAsJsonPrimitive().isBoolean()) {
                text = ab.getAsBoolean() ? "" : null;
            } else if (ab.isJsonPrimitive() && ab.getAsJsonPrimitive().isNumber()) {
                index = integer(o, k, path, 1);
            } else {
                text = str(o, k, path, false);
            }
            if (k.equals("ability")) {
                ability = text;
                abilityIndex = index;
            } else {
                trigger = text;
                triggerIndex = index;
            }
        }
        final boolean isAbility = ability != null || abilityIndex != null;
        final boolean isTrigger = trigger != null || triggerIndex != null;
        if (isTrigger && verb != Scenario.Verb.PUT) {
            problem(at(path, "trigger"), "only with \"put\": a triggered ability cannot be cast or activated");
        }
        if (isAbility && verb == Scenario.Verb.CAST) {
            problem(at(path, "ability"), "only for \"activate\" or \"put\"; use \"alt\" or \"face\" to pick how a spell is cast");
        }
        if (isAbility && isTrigger) {
            problem(path, "give \"ability\" or \"trigger\", not both");
        }
        if ((verb == Scenario.Verb.ACTIVATE || isAbility || isTrigger) && (o.has("from") || o.has("face") || o.has("alt") || o.has("kicker"))) {
            problem(path, "\"from\", \"face\", \"alt\" and \"kicker\" are only for spells");
        }
        if (verb == Scenario.Verb.PUT && o.has("from")) {
            problem(at(path, "from"), "only for \"cast\": a spell put on the stack does not come from a zone");
        }

        // targets: a flat list (one targeting part, or one target per part), or a list of lists
        List<List<String>> targets = null;
        final JsonElement te = o.get("targets");
        if (te != null && !te.isJsonNull()) {
            targets = new ArrayList<>();
            if (te.isJsonArray()) {
                final JsonArray ta = te.getAsJsonArray();
                boolean nested = false;
                for (final JsonElement x : ta) {
                    nested |= x.isJsonArray();
                }
                if (nested) {
                    for (int i = 0; i < ta.size(); i++) {
                        targets.add(strings(ta.get(i), at(at(path, "targets"), i)));
                    }
                } else {
                    targets.add(strings(ta, at(path, "targets")));
                }
            } else {
                targets.add(strings(te, at(path, "targets")));
            }
        }

        final List<String> modes = o.has("modes") ? strings(o.get("modes"), at(path, "modes")) : List.of();
        final Integer x = integer(o, "x", path, 0);
        int kicker = 0;
        final JsonElement ke = o.get("kicker");
        if (ke != null) {
            if (ke.isJsonPrimitive() && ke.getAsJsonPrimitive().isBoolean()) {
                kicker = ke.getAsBoolean() ? 1 : 0;
            } else {
                final Integer k = integer(o, "kicker", path, 0);
                kicker = k == null ? 0 : k;
            }
        }
        final Map<String, List<String>> costs = new LinkedHashMap<>();
        final JsonElement cel = o.get("costs");
        if (cel != null) {
            final JsonObject co = object(cel, at(path, "costs"));
            if (co != null) {
                onlyKeys(co, at(path, "costs"), COST_KINDS);
                for (final String k : co.keySet()) {
                    costs.put(k, strings(co.get(k), at(at(path, "costs"), k)));
                }
            }
        }
        return new Play(str(o, "id", path, false), verb, str(o, "player", path, false), source,
                str(o, "from", path, false), str(o, "face", path, false), str(o, "alt", path, false),
                ability, abilityIndex, trigger, triggerIndex, targets, modes, x, kicker, costs, path);
    }

    // ---- layer 2: ids unique, references point somewhere ------------------------------------------

    /** Cross-checks that need the whole scenario: duplicate ids, unknown players, "@id" pointing at a later action. */
    private void crossCheck(final Scenario s) {
        final Set<String> playerIds = new HashSet<>();
        for (final PlayerSpec p : s.players()) {
            if (p.id() != null && !playerIds.add(p.id())) {
                problem(at(p.path(), "id"), "duplicate player id \"" + p.id() + "\"");
            }
        }
        if (s.activePlayer() != null && !playerIds.isEmpty() && !playerIds.contains(s.activePlayer())) {
            problem("turn.active", "no player \"" + s.activePlayer() + "\"" + Names.didYouMean(s.activePlayer(), playerIds));
        }
        final Set<String> ids = new HashSet<>();
        for (final PlayerSpec p : s.players()) {
            for (final List<CardSpec> zone : p.zones().values()) {
                for (final CardSpec c : zone) {
                    if (c.id() == null) {
                        continue;
                    }
                    if (playerIds.contains(c.id())) {
                        problem(at(c.path(), "id"), "\"" + c.id() + "\" is already a player id");
                    } else if (!ids.add(c.id())) {
                        problem(at(c.path(), "id"), "duplicate id \"" + c.id() + "\"");
                    } else if (c.id().startsWith("@") || c.id().startsWith("?") || c.id().startsWith("stack:")) {
                        problem(at(c.path(), "id"), "ids cannot start with @, ? or stack:");
                    }
                    if (c.controller() != null && !playerIds.contains(c.controller())) {
                        problem(at(c.path(), "controller"), "no player \"" + c.controller() + "\"");
                    }
                }
            }
        }
        // "@id" references can only point backwards: the action must already have been seen in this loop.
        final Set<String> actionIds = new HashSet<>();
        final List<Action> all = new ArrayList<>(s.prelude());
        all.addAll(s.actions());
        for (final Action a : all) {
            if (!(a instanceof Play p)) {
                continue;
            }
            if (p.id() != null && (!actionIds.add(p.id()) || ids.contains(p.id()) || playerIds.contains(p.id()))) {
                problem(at(p.path(), "id"), "duplicate id \"" + p.id() + "\"");
            }
            if (p.player() != null && !playerIds.isEmpty() && !playerIds.contains(p.player())) {
                problem(at(p.path(), "player"), "no player \"" + p.player() + "\"" + Names.didYouMean(p.player(), playerIds));
            }
            if (p.targets() != null) {
                for (final List<String> group : p.targets()) {
                    for (final String t : group) {
                        if (t.startsWith("@") && !actionIds.contains(t.substring(1))) {
                            problem(at(p.path(), "targets"), "\"" + t + "\" does not name an earlier action");
                        }
                    }
                }
            }
        }
    }
}
