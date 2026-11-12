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

    public static final String FORMAT = "stack-scenario/1";

    /** Zones a scenario can fill, in the order they are set up. */
    public static final List<String> ZONES = List.of("battlefield", "hand", "graveyard", "exile", "library");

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
     * @param zones zone name → cards; the library is listed top first. A missing library means
     *              {@link #DEFAULT_LIBRARY_SIZE} unknown cards.
     */
    public record PlayerSpec(String id, int life, Map<String, List<CardSpec>> zones, String path) {
        public static final int DEFAULT_LIFE = 20;
        public static final int DEFAULT_LIBRARY_SIZE = 40;
    }

    /**
     * One entry of a zone list: a card ({@code card}), a token ({@code token}, a Forge token script
     * name), or {@code unknown} hidden cards. {@code count} repeats the entry.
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

    /** An entry of {@code prelude} or {@code actions}. */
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

        public boolean put() {
            return verb == Verb.PUT;
        }
    }

    /** Resolve the top {@code count} objects of the stack ({@code -1}: until it is empty). */
    public record Resolve(int count, String path) implements Action {
    }
}
