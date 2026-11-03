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
 * decisions).
 */
public final class RunContext {

    public final Scenario scenario;
    public final DecisionLog decisions = new DecisionLog();
    public final List<String> assumptions = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();
    public Game game;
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

    public RunContext(final Scenario scenario) {
        this.scenario = scenario;
        decisions.setDescriber(this::describe);
        decisions.setCleaner(this::clean);
        decisions.setValuer(o -> o instanceof Card c ? idOf(c) : o instanceof Player p ? p.getName() : describe(o));
    }

    // ---- ids ---------------------------------------------------------------------------------------

    /** Registered cards by Forge id, including those outside the game (stack-mode sources). */
    private final Map<Integer, Card> registeredCards = new HashMap<>();

    public void register(final String id, final Card c) {
        idToForge.put(id, c.getId());
        forgeToId.put(c.getId(), id);
        registeredCards.put(c.getId(), c);
    }

    /** A readable id for a card the scenario did not name: "mountain", "mountain2", ... */
    public String autoId(final String cardName) {
        String slug = Names.normalize(cardName).replace(' ', '-');
        if (slug.isEmpty()) {
            slug = "card";
        }
        int n = slugCounts.merge(slug, 1, Integer::sum);
        String id = n == 1 ? slug : slug + n;
        while (idToForge.containsKey(id) || players.containsKey(id)) {
            n = slugCounts.merge(slug, 1, Integer::sum);
            id = slug + n;
        }
        return id;
    }

    public boolean hasId(final String id) {
        return idToForge.containsKey(id);
    }

    /** The card's scenario id; cards created during the run (tokens, copies) get one on first use. */
    public String idOf(final Card c) {
        final String id = forgeToId.get(c.getId());
        if (id != null) {
            return id;
        }
        if (SyntheticCards.isUnknown(c)) {
            return "unknown#" + c.getId();
        }
        final String fresh = c.isToken() ? "token" + (++tokenCount) : autoId(c.getName());
        register(fresh, c);
        return fresh;
    }

    /** The card with this scenario id, as it is now (it may have changed zones). */
    public Card card(final String id) {
        final Integer fid = idToForge.get(id);
        return fid == null ? null : game.findById(fid);
    }

    public Map<String, Integer> ids() {
        return idToForge;
    }

    // ---- naming for logs and decisions -------------------------------------------------------------

    public String describe(final Object o) {
        if (o instanceof Card c) {
            return c.getName() + " [" + idOf(c) + "]";
        }
        if (o instanceof Player p) {
            return p.getName();
        }
        if (o instanceof SpellAbilityStackInstance si) {
            return describe(si.getSpellAbility());
        }
        if (o instanceof SpellAbility sa) {
            final Card host = sa.getHostCard();
            final String what = sa.isTrigger() ? "trigger of " : sa.isSpell() ? "" : "ability of ";
            return host == null ? sa.getDescription() : what + describe(host);
        }
        return String.valueOf(o);
    }

    private static final java.util.regex.Pattern FORGE_ID = java.util.regex.Pattern.compile("\\((\\d+)\\)");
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
            Card c = game.findById(fid);
            if (c == null) {
                c = registeredCards.get(fid);
            }
            final String before = t.substring(0, m.start()).stripTrailing();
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
        for (final Card c : game.getCardsIn(List.of(ZoneType.Battlefield, ZoneType.Stack, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Hand))) {
            if (Names.normalize(c.getName()).equals(n)) {
                out.add(c);
            }
        }
        return out;
    }
}
