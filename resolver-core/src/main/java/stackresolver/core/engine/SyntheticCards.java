/*
 * SyntheticCards.java: factory for blank stand-in cards that are not real Magic cards.
 *
 * Who uses it: ScenarioLoader (hidden "unknown" cards in hands and libraries), RefResolver
 * ("?creature"-style placeholder targets), RunContext (naming them), RecordingController and
 * Resolver (reporting when one of them matters).
 *
 * How: Forge builds a card from a script, a few lines of text such as "Name:...", "Types:...".
 * We write those lines ourselves, hand them to Forge's CardRules.fromScript, and wrap the result
 * the same way Forge wraps a real card, so the game engine cannot tell the difference.
 */
package stackresolver.core.engine;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import forge.card.CardEdition;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.player.Player;
import forge.item.PaperCard;

/**
 * Cards that are not real Magic cards: blank stand-ins for hidden cards ("Unknown Card") and for
 * targets the user chose not to specify ("Unspecified Creature", ...). They have no abilities, so
 * they cannot cause anything by themselves; the run reports it when one of them ends up mattering.
 */
public final class SyntheticCards {
    private SyntheticCards() {
    }

    /** Name of the stand-in for a hidden card. */
    public static final String UNKNOWN = "Unknown Card";
    /** All placeholder names start with this ("Unspecified Creature"). */
    public static final String PREFIX_UNSPECIFIED = "Unspecified ";

    // Each list is a minimal Forge card script: a name, a cost, card types, optionally power/toughness or loyalty, and empty rules text.
    /** Generic target kinds ({@code ?creature}) → placeholder script lines. */
    private static final Map<String, List<String>> PLACEHOLDERS = Map.of(
            "creature", List.of("Name:Unspecified Creature", "ManaCost:no cost", "Types:Creature", "PT:1/1", "Oracle:"),
            "artifact", List.of("Name:Unspecified Artifact", "ManaCost:no cost", "Types:Artifact", "Oracle:"),
            "enchantment", List.of("Name:Unspecified Enchantment", "ManaCost:no cost", "Types:Enchantment", "Oracle:"),
            "land", List.of("Name:Unspecified Land", "ManaCost:no cost", "Types:Land", "Oracle:"),
            "planeswalker", List.of("Name:Unspecified Planeswalker", "ManaCost:no cost", "Types:Planeswalker", "Loyalty:3", "Oracle:"));

    /** Placeholder kinds tried, in order, for a plain "?" that must be a permanent. */
    public static final List<String> PERMANENT_KINDS = List.of("creature", "artifact", "enchantment", "land", "planeswalker");

    /** Forge card objects already made, by key, so each kind is built once (and safely from several threads). */
    private static final Map<String, PaperCard> PAPER = new ConcurrentHashMap<>();

    /** The Forge "PaperCard" (a printed card, before it is bound to a game) for a script, built on first use. */
    private static PaperCard paper(final String key, final List<String> script) {
        return PAPER.computeIfAbsent(key, k -> {
            // CardRules parses the script lines into card characteristics (types, cost, abilities).
            final CardRules rules = CardRules.fromScript(script);
            // PaperCard is a card as printed in a set; the "unknown" edition and Special rarity mean "no real set".
            return new PaperCard(rules, CardEdition.UNKNOWN.getCode(), CardRarity.Special);
        });
    }

    /** A new hidden card owned by {@code owner}, not yet in any zone. */
    public static Card unknown(final Player owner, final Game game) {
        // An instant with no abilities: a type is needed for a valid card, and an instant cannot
        // be on the battlefield, so a hidden card can never silently become a permanent.
        // CardFactory.getCard turns a PaperCard into a live in-game Card owned by the player; it also assigns the card id.
        final Card c = CardFactory.getCard(paper("unknown", List.of("Name:" + UNKNOWN, "ManaCost:no cost", "Types:Instant", "Oracle:")), owner, game);
        // Forge orders effects by timestamp; each new card needs a fresh one from the game.
        c.setGameTimestamp(game.getNextTimestamp());
        return c;
    }

    /** Whether this card is the hidden-card stand-in. */
    public static boolean isUnknown(final Card c) {
        return UNKNOWN.equals(c.getName());
    }

    /** Whether this card is an "Unspecified ..." placeholder target. */
    public static boolean isPlaceholder(final Card c) {
        return c.getName().startsWith(PREFIX_UNSPECIFIED);
    }

    /** Either kind of stand-in. */
    public static boolean isSynthetic(final Card c) {
        return isUnknown(c) || isPlaceholder(c);
    }

    /** Whether {@code kind} ("creature", "artifact", ...) is a known placeholder kind. */
    public static boolean hasPlaceholderKind(final String kind) {
        return PLACEHOLDERS.containsKey(kind);
    }

    /** A new placeholder permanent of that kind, not yet in any zone. */
    public static Card placeholder(final String kind, final Player owner, final Game game) {
        final List<String> script = PLACEHOLDERS.get(kind);
        if (script == null) {
            throw new IllegalArgumentException(kind);
        }
        final Card c = CardFactory.getCard(paper(kind, script), owner, game);
        c.setGameTimestamp(game.getNextTimestamp());
        return c;
    }
}
