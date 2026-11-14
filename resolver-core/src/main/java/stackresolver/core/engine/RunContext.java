/*
 * RunContext.java: the bookkeeping of one run, shared by all the engine classes.
 *
 * Who uses it: Resolver.run creates one RunContext per run and passes it to ScenarioLoader (which
 * registers every card it creates), RefResolver (turns "bears" or "@bolt" into Forge objects),
 * ActionPlayer, PutPlayer, CostPolicy and StepRunner (which add assumptions, warnings and
 * stack-object records), and to RecordingController through DecisionLog.
 *
 * Why it exists: Forge identifies cards by an integer id it chooses; the scenario identifies
 * them by names such as "bears". The result JSON must speak the scenario's language, so this class
 * keeps the two-way map and also the notes (assumptions, warnings) that are reported at the end.
 * It holds no rules: only names, ids and lists.
 */
package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import stackresolver.core.scenario.Scenario;
import stackresolver.core.util.Names;

/**
 * Everything a run knows besides the Forge game: scenario ids ↔ Forge cards, the stack objects
 * created by each action, and the notes that end up in the result (assumptions, warnings, AI
 * decisions). One instance per run; not thread-safe (a run is single-threaded).
 */
public final class RunContext {

    /** The parsed scenario being run. */
    public final Scenario scenario;
    /** Records the engine's choices and the questions to ask the user (see DecisionLog). */
    public final DecisionLog decisions = new DecisionLog();
    /** Defaults the run applied that the user did not state ("unspecified target: B"); reported in the result. */
    public final List<String> assumptions = new ArrayList<>();
    /** Things worth flagging that are not errors (game ended, a placeholder left the battlefield). */
    public final List<String> warnings = new ArrayList<>();
    /** The Forge game; set by ScenarioLoader once it is built. */
    public Game game;
    /** Scenario player id ("A") → Forge Player. Insertion order is the scenario's order. */
    public final Map<String, Player> players = new LinkedHashMap<>();

    /** scenario id → Forge card id, and back. */
    private final Map<String, Integer> idToForge = new LinkedHashMap<>();
    private final Map<Integer, String> forgeToId = new HashMap<>();
    private final Map<String, Integer> slugCounts = new HashMap<>();
    private int tokenCount;

    /** action id → the spell or ability it put on the stack. */
    public final Map<String, SpellAbility> actionStackObjects = new HashMap<>();
    /** stack objects created by the user's actions (the rest are triggers and copies). */
    public final List<SpellAbility> userStackObjects = new ArrayList<>();
    /** ids of stack instances already looked at by {@link StepRunner#settle}. */
    final java.util.Set<Integer> seenStackInstances = new java.util.HashSet<>();
    /** every game event, in order. */
    public final EventRecorder events = new EventRecorder();

    /** Starts empty; the three lambdas teach DecisionLog how to print cards and strip Forge ids. */
    public RunContext(final Scenario scenario) {
        this.scenario = scenario;
        // Method references (this::describe) pass our methods as callbacks, so DecisionLog does not need to know about RunContext.
        decisions.setDescriber(this::describe);
        decisions.setCleaner(this::clean);
        // "valuer": the machine-readable value of an option (a card's scenario id, a player's name) that an answer can name.
        decisions.setValuer(o -> o instanceof Card c ? idOf(c) : o instanceof Player p ? p.getName() : describe(o));
    }

    // ---- ids ---------------------------------------------------------------------------------------

    /** Registered cards by Forge id, including those outside the game (stack-mode sources). */
    private final Map<Integer, Card> registeredCards = new HashMap<>();

    /** Records that scenario id {@code id} is Forge card {@code c}; both directions are kept. */
    public void register(final String id, final Card c) {
        idToForge.put(id, c.getId());
        forgeToId.put(c.getId(), id);
        registeredCards.put(c.getId(), c);
    }

    /** A readable id for a card the scenario did not name: "mountain", "mountain2", ... */
    // The slug is the normalized name with dashes: "Young Pyromancer" gives "young-pyromancer". The second one is "...2".
    public String autoId(final String cardName) {
        String slug = Names.normalize(cardName).replace(' ', '-');
        if (slug.isEmpty()) {
            slug = "card";
        }
        int n = slugCounts.merge(slug, 1, Integer::sum);
        String id = n == 1 ? slug : slug + n;
        // A scenario-chosen id may already use the generated name; keep counting until it is free.
        while (idToForge.containsKey(id) || players.containsKey(id)) {
            n = slugCounts.merge(slug, 1, Integer::sum);
            id = slug + n;
        }
        return id;
    }

    /** Whether a card with this scenario id is registered. */
    public boolean hasId(final String id) {
        return idToForge.containsKey(id);
    }

    /** The card's scenario id; cards created during the run (tokens, copies) get one on first use. */
    public String idOf(final Card c) {
        final String id = forgeToId.get(c.getId());
        if (id != null) {
            return id;
        }
        // Hidden "unknown" cards (SyntheticCards) are not named in results; they get a stable label.
        if (SyntheticCards.isUnknown(c)) {
            return "unknown#" + c.getId();
        }
        // Tokens and copies created by the game: "token1", "token2", ... in order of first appearance.
        final String fresh = c.isToken() ? "token" + (++tokenCount) : autoId(c.getName());
        register(fresh, c);
        return fresh;
    }

    /** The card with this scenario id, as it is now (it may have changed zones). */
    public Card card(final String id) {
        final Integer fid = idToForge.get(id);
        // findById asks Forge's Game for the card object with that id: the same card can be a different Java object after changing zones.
        return fid == null ? null : game.findById(fid);
    }

    /** Scenario id → Forge card id, for every registered card. */
    public Map<String, Integer> ids() {
        return idToForge;
    }

    // ---- naming for logs and decisions -------------------------------------------------------------

    /** A short label for a card, player or stack object: "Lightning Bolt [bolt]", "trigger of Young Pyromancer [pyro]". */
    public String describe(final Object o) {
        if (o instanceof Card c) {
            return c.getName() + " [" + idOf(c) + "]";
        }
        if (o instanceof Player p) {
            return p.getName();
        }
        // A stack entry (SpellAbilityStackInstance) wraps the spell or ability (SpellAbility) that it carries.
        if (o instanceof SpellAbilityStackInstance si) {
            return describe(si.getSpellAbility());
        }
        if (o instanceof SpellAbility sa) {
            // getHostCard is the card the ability comes from; isTrigger/isSpell tell triggered, spell and activated abilities apart.
            final Card host = sa.getHostCard();
            final String what = sa.isTrigger() ? "trigger of " : sa.isSpell() ? "" : "ability of ";
            return host == null ? sa.getDescription() : what + describe(host);
        }
        return String.valueOf(o);
    }

    // Forge writes card ids in its texts as "Name (82)"; this finds the "(82)".
    private static final java.util.regex.Pattern FORGE_ID = java.util.regex.Pattern.compile("\\((\\d+)\\)");
    // Forge appends "[Card: ..., Activator: ...]" bookkeeping to trigger texts; this matches and drops it.
    private static final java.util.regex.Pattern TRIGGER_INFO =
            java.util.regex.Pattern.compile("\\s*\\[(Card|Activator|Zone Changer|Triggered|SpellAbility|Attacker|Player|Source|Target|Cause)\\b[^\\]]*\\]\\s*$");

    /**
     * Forge's stack and log texts with scenario ids: "Lightning Bolt (82) deals 3 damage to B." →
     * "Lightning Bolt [bolt] deals 3 damage to B."; the leading "Card (id) - " repeat of the source
     * and the trailing trigger bookkeeping "[Card: ..., Activator: ...]" are dropped.
     */
    public String clean(final String text) {
        if (text == null) {
            return null;
        }
        String t = TRIGGER_INFO.matcher(text).replaceFirst("");
        t = t.replaceFirst("^[^()\\[\\]]+ \\(\\d+\\) - ", "");
        final java.util.regex.Matcher m = FORGE_ID.matcher(t);
        final StringBuilder b = new StringBuilder();
        while (m.find()) {
            final int fid = Integer.parseInt(m.group(1));
            // findById only finds cards in the game; a stack-mode source that never entered the game is looked up in registeredCards.
            Card c = game.findById(fid);
            if (c == null) {
                c = registeredCards.get(fid);
            }
            final String before = t.substring(0, m.start()).stripTrailing();
            // Replace "(id)" only right after the card's own name, so other numbers in parentheses stay as they are.
            if (c != null && before.endsWith(c.getName())) {
                m.appendReplacement(b, java.util.regex.Matcher.quoteReplacement("[" + idOf(c) + "]"));
            } else {
                m.appendReplacement(b, java.util.regex.Matcher.quoteReplacement(m.group()));
            }
        }
        m.appendTail(b);
        return b.toString().trim();
    }

    /** Where cards created by actions (cast by name) were before the actions: "A's hand". */
    public final Map<String, String> createdByActions = new LinkedHashMap<>();

    /** The other player (this game has two); the player itself if there is no other. */
    public Player opponentOf(final Player p) {
        for (final Player q : players.values()) {
            if (q != p) {
                return q;
            }
        }
        return p;
    }

    /** Cards in public zones and on the stack whose name matches, for references by name. */
    public List<Card> cardsNamed(final String name) {
        final String n = Names.normalize(name);
        final List<Card> out = new ArrayList<>();
        // getCardsIn collects the cards of several zones at once; the library is left out on purpose (hidden information).
        for (final Card c : game.getCardsIn(List.of(ZoneType.Battlefield, ZoneType.Stack, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Hand))) {
            if (Names.normalize(c.getName()).equals(n)) {
                out.add(c);
            }
        }
        return out;
    }
}
