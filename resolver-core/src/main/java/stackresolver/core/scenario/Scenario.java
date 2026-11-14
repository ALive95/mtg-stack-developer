/*
 * Scenario.java: the in-memory form of a scenario file ("stack-scenario/1").
 *
 * What it is: plain immutable data holders (Java "records") with no behaviour. They are the
 * output of ScenarioParser, which checks the JSON and builds them, and the input of everything
 * that runs a scenario: ScenarioLoader builds the board from PlayerSpec/CardSpec, ActionPlayer
 * and PutPlayer execute Play actions, StepRunner executes Resolve actions, and Resolver ties it
 * all together. The JSON format is described in docs/scenario-format.md.
 *
 * A Java record is a class whose fields are fixed at construction; Java generates the
 * constructor, the accessors (called like {@code record.name()}, without "get") and
 * equals/hashCode/toString.
 */
package stackresolver.core.scenario;

import java.util.List;
import java.util.Map;

import com.google.gson.JsonObject;

/**
 * A parsed scenario ({@code stack-scenario/1}). Built by {@link ScenarioParser}; every part keeps
 * the JSON path it came from, for error messages.
 * <p>
 * The board is described as it was before the actions. The actions are what was put on the stack,
 * in order (plus optional "resolve" steps in between); the engine adds the triggers.
 *
 * @param format       always {@link #FORMAT}
 * @param name         free text title (may be empty)
 * @param rngSeed      seed for anything random in the game (default 0, so runs are repeatable)
 * @param activePlayer id of the player whose turn it is
 * @param phase        turn phase name as in Forge's {@code PhaseType} ("MAIN1", "MAIN2", ...)
 * @param players      exactly two players with their starting zones
 * @param prelude      actions that happened earlier this turn; resolved silently before the real run
 * @param actions      what is put on the stack, in order, with optional resolve steps between
 * @param options      the {@code options} block
 * @param choices      answers to the questions asked during resolution, in order (raw JSON, since an
 *                     answer may be a string, a boolean or a list)
 * @param expect       the raw {@code expect} block, checked by {@code ExpectChecker} (may be null)
 */
public record Scenario(
        String format,
        String name,
        long rngSeed,
        String activePlayer,
        String phase,
        List<PlayerSpec> players,
        List<Action> prelude,
        List<Action> actions,
        Options options,
        List<com.google.gson.JsonElement> choices,
        JsonObject expect) {

    /** The only value accepted in the scenario's {@code format} field. */
    public static final String FORMAT = "stack-scenario/1";

    /** Zones a scenario can fill, in the order they are set up. */
    public static final List<String> ZONES = List.of("battlefield", "hand", "graveyard", "exile", "library");

    /**
     * Switches from the scenario's {@code options} block.
     *
    /**
     * @param strict      any choice left to the AI (even in auto mode) makes the status needs_input
     * @param checkTiming board mode: a sorcery cannot be cast with a spell on the stack, ...
     * @param askDecisions decisions during resolution become questions ("decisions": "ask", the
     *                    default); false ("auto"): the AI decides and the result lists its choices
     * @param boards      the result also gives the board before resolving and after each step (the
     *                    app's board view while stepping); off by default to keep results small
     */
    public record Options(boolean strict, boolean checkTiming, boolean askDecisions, boolean boards) {
    }

    /**
     * One player's starting position: id, life total and the cards in each zone.
     *
     * @param id    the player's name in the scenario ("A", "B"); references like {@code "targets": ["B"]} use it
     * @param life  starting life
     * @param zones zone name → cards; the library is listed top first. A missing library means
     *              {@link #DEFAULT_LIBRARY_SIZE} unknown cards.
     * @param path  JSON path of this player, for error messages
     */
    public record PlayerSpec(String id, int life, Map<String, List<CardSpec>> zones, String path) {
        /** Life total when the scenario gives none. */
        public static final int DEFAULT_LIFE = 20;
        /** Size of the library (all unknown cards) when the scenario gives none. */
        public static final int DEFAULT_LIBRARY_SIZE = 40;
    }

    /**
     * One entry of a zone list: a card ({@code card}), a token ({@code token}, a Forge token script
     * name), or {@code unknown} hidden cards. {@code count} repeats the entry.
     *
     * @param id            instance id used by references (null: ScenarioParser makes up a readable one)
     * @param card          card name, or null
     * @param token         Forge token script name (e.g. "r_1_1_elemental"), or null
     * @param unknown       number of hidden cards this entry stands for (0 if it is a card or a token)
     * @param count         how many copies of this entry to create
     * @param tapped        battlefield only: enters tapped
     * @param counters      battlefield only: counter type → amount (e.g. "+1/+1" → 1)
     * @param damage        battlefield only: damage already marked
     * @param summoningSick battlefield only: whether the creature is summoning sick
     * @param attachedTo    battlefield only: id of the permanent or player this Aura/Equipment is attached to
     * @param faceDown      battlefield only: enters face down
     * @param transformed   battlefield only: enters transformed
     * @param controller    battlefield only: id of the player controlling it when not the owner
     * @param path          JSON path of this entry, for error messages
     */
    public record CardSpec(
            String id,
            String card,
            String token,
            int unknown,
            int count,
            boolean tapped,
            Map<String, Integer> counters,
            int damage,
            boolean summoningSick,
            String attachedTo,
            boolean faceDown,
            boolean transformed,
            String controller,
            String path) {
    }

    /**
     * An entry of {@code prelude} or {@code actions}: either a {@link Play} or a {@link Resolve}. The
     * interface is "sealed": only those two implementations exist, so a {@code switch} over an Action
     * can be checked for completeness by the compiler.
     */
    public sealed interface Action permits Play, Resolve {
        String path();
    }

    /** How an action puts its object on the stack. */
    public enum Verb {
        /** cast for real from a zone: "whenever you cast" triggers fire (board mode) */
        CAST,
        /** activate for real a permanent on the battlefield (board mode) */
        ACTIVATE,
        /**
         * put directly on the stack, as already cast or activated: costs are already paid, no cast
         * triggers fire, and the source does not have to be on the board (stack mode)
         */
        PUT
    }

    /**
     * A spell or an ability put on the stack.
     *
     * @param source   an instance id or a card name. CAST by name: the card in the caster's hand, or a
     *                 new one there (or in {@code from}). ACTIVATE by name: a unique card on the
     *                 battlefield. PUT by name: a new card that is not on the board.
     * @param face     which face or half to cast: a face name, or "front", "back", "adventure"
     * @param alt      an alternative way to cast it, matched against the ability's description
     *                 ("Flashback", "Overload", "Evoke", ...)
     * @param ability  an activated ability: a fragment of its text ({@code ""}: the only one)
     * @param abilityIndex an activated ability: 1-based index among the card's activated abilities
     * @param trigger  PUT only, a triggered ability: a fragment of its text ({@code ""}: the only one)
     * @param triggerIndex PUT only: 1-based index among the card's triggered abilities
     * @param targets  one list of target references per targeting part of the spell, or
     *                 {@code null} when not given
     * @param modes    chosen modes of a modal spell: 1-based numbers or text fragments
     * @param kicker   0 = not kicked (default), 1 = kicked, 2 = both kickers
     * @param costs    objects used to pay non-mana costs: "sacrifice", "discard", "exile", "tap",
     *                 "return" → references
     */
    public record Play(
            String id,
            Verb verb,
            String player,
            String source,
            String from,
            String face,
            String alt,
            String ability,
            Integer abilityIndex,
            String trigger,
            Integer triggerIndex,
            List<List<String>> targets,
            List<String> modes,
            Integer x,
            int kicker,
            Map<String, List<String>> costs,
            String path) implements Action {

        /** An activated ability (ACTIVATE, or PUT with "ability"). */
        public boolean activate() {
            return verb == Verb.ACTIVATE || (verb == Verb.PUT && (ability != null || abilityIndex != null));
        }

        /** A triggered ability (PUT with "trigger"). */
        public boolean isTrigger() {
            return trigger != null || triggerIndex != null;
        }

        /** Stack mode: the object is put directly on the stack, as already cast. */
        public boolean put() {
            return verb == Verb.PUT;
        }
    }

    /** Resolve the top {@code count} objects of the stack ({@code -1}: until it is empty). */
    public record Resolve(int count, String path) implements Action {
    }
}
