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

    public static final String UNKNOWN = "Unknown Card";
    public static final String PREFIX_UNSPECIFIED = "Unspecified ";

    /** Generic target kinds ({@code ?creature}) → placeholder script lines. */
    private static final Map<String, List<String>> PLACEHOLDERS = Map.of(
            "creature", List.of("Name:Unspecified Creature", "ManaCost:no cost", "Types:Creature", "PT:1/1", "Oracle:"),
            "artifact", List.of("Name:Unspecified Artifact", "ManaCost:no cost", "Types:Artifact", "Oracle:"),
            "enchantment", List.of("Name:Unspecified Enchantment", "ManaCost:no cost", "Types:Enchantment", "Oracle:"),
            "land", List.of("Name:Unspecified Land", "ManaCost:no cost", "Types:Land", "Oracle:"),
            "planeswalker", List.of("Name:Unspecified Planeswalker", "ManaCost:no cost", "Types:Planeswalker", "Loyalty:3", "Oracle:"));

    /** Placeholder kinds tried, in order, for a plain "?" that must be a permanent. */
    public static final List<String> PERMANENT_KINDS = List.of("creature", "artifact", "enchantment", "land", "planeswalker");

    private static final Map<String, PaperCard> PAPER = new ConcurrentHashMap<>();

    private static PaperCard paper(final String key, final List<String> script) {
        return PAPER.computeIfAbsent(key, k -> {
            final CardRules rules = CardRules.fromScript(script);
            return new PaperCard(rules, CardEdition.UNKNOWN.getCode(), CardRarity.Special);
        });
    }

    public static Card unknown(final Player owner, final Game game) {
        // An instant with no abilities: a type is needed for a valid card, and an instant cannot
        // be on the battlefield, so a hidden card can never silently become a permanent.
        final Card c = CardFactory.getCard(paper("unknown", List.of("Name:" + UNKNOWN, "ManaCost:no cost", "Types:Instant", "Oracle:")), owner, game);
        c.setGameTimestamp(game.getNextTimestamp());
        return c;
    }

    public static boolean isUnknown(final Card c) {
        return UNKNOWN.equals(c.getName());
    }

    public static boolean isPlaceholder(final Card c) {
        return c.getName().startsWith(PREFIX_UNSPECIFIED);
    }

    public static boolean isSynthetic(final Card c) {
        return isUnknown(c) || isPlaceholder(c);
    }

    public static boolean hasPlaceholderKind(final String kind) {
        return PLACEHOLDERS.containsKey(kind);
    }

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
