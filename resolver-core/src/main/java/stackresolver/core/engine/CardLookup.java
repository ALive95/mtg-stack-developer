/*
 * CardLookup.java: card name in, Forge card object out.
 *
 * Who uses it: ScenarioLoader (cards of the board), ActionPlayer and PutPlayer (cards named in
 * actions), Abilities and CardCatalog (what the app and CLI show for a card), and the CLI's
 * "search" command.
 *
 * Forge keeps every printed card as a PaperCard (the card as it appears in a set; the game later
 * turns it into a live Card). With lazy loading, a card script is parsed only when first asked
 * for, which is why find() goes through attemptToLoadCard before giving up.
 */
package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import forge.CardStorageReader;
import forge.StaticData;
import forge.card.CardRules;
import forge.item.PaperCard;
import forge.item.PaperToken;
import stackresolver.core.ForgeBootstrap;
import stackresolver.core.util.Names;

/**
 * Finds cards and tokens by name in Forge's database: case and accents do not matter, a face name
 * ("Stomp", "Ice") finds the whole card, and misspelled names get "did you mean" suggestions.
 */
public final class CardLookup {
    private CardLookup() {
    }

    /** A card that was not found, with close names. */
    public record NotFound(String wanted, List<String> suggestions) {
        /** The text for an error message: no card with this name, plus up to three suggestions. */
        public String message() {
            return "no card named \"" + wanted + "\""
                    + (suggestions.isEmpty() ? "" : " (did you mean " + String.join(" or ",
                    suggestions.stream().map(s -> "\"" + s + "\"").toList()) + "?)");
        }
    }

    /** Names already resolved, by normalized name, so repeated lookups skip Forge entirely. */
    private static final Map<String, PaperCard> CACHE = new ConcurrentHashMap<>();

    /**
     * The card, or {@code null}. The name may differ in case, accents or apostrophes from the card's
     * real name, and may be just one face of a double-faced, split or adventure card.
     */
    public static PaperCard find(final String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        final String key = Names.normalize(name);
        final PaperCard cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        // StaticData is Forge's global database (set up by ForgeBootstrap); getCommonCards() is the part
        // holding ordinary cards (as opposed to tokens). getCard(name) looks up an already-loaded card.
        final StaticData data = StaticData.instance();
        PaperCard pc = data.getCommonCards().getCard(name);
        if (pc == null) {
            // With lazy loading the card may not be parsed yet: this asks Forge to parse its script now.
            data.attemptToLoadCard(name);
            pc = data.getCommonCards().getCard(name);
        }
        if (pc == null) {
            // the database is keyed by the full name: find what the lazy index resolved this name to
            // The lazy index maps every name Forge accepts (including face names) to a script file. The
            // CardStorageReader returns the CardRules of the whole card, whose getName() is the full name
            // under which the database stores it.
            final CardStorageReader reader = ForgeBootstrap.cardReader();
            final CardRules rules = reader == null ? null : reader.attemptToLoadCard(name);
            if (rules != null) {
                data.attemptToLoadCard(rules.getName());
                pc = data.getCommonCards().getCard(rules.getName());
            }
        }
        if (pc != null) {
            CACHE.put(key, pc);
        }
        return pc;
    }

    /** A {@link NotFound} for this name, with at most three suggestions. */
    public static NotFound notFound(final String name) {
        return new NotFound(name, suggestions(name, 3));
    }

    /** Card names close to {@code name}. */
    public static List<String> suggestions(final String name, final int max) {
        final Set<String> candidates = new LinkedHashSet<>();
        final CardStorageReader reader = ForgeBootstrap.cardReader();
        // getLookupKeys is the list of all card names the index knows (added by our overlay of CardStorageReader);
        // scripts store names with underscores.
        if (reader != null) {
            for (final String k : reader.getLookupKeys()) {
                candidates.add(k.replace('_', ' '));
            }
        }
        // Fallback when the card reader is not available: names of all loaded unique cards.
        if (candidates.isEmpty()) {
            for (final PaperCard pc : StaticData.instance().getCommonCards().getUniqueCards()) {
                candidates.add(pc.getName());
            }
        }
        final List<String> out = new ArrayList<>();
        // Names.suggest picks close names; each is mapped back through find() to the card's proper display name (not a face).
        for (final String s : Names.suggest(name, candidates, max)) {
            final PaperCard pc = find(s);
            final String display = pc == null ? s : pc.getName();
            if (!out.contains(display)) {
                out.add(display);
            }
        }
        return out;
    }

    /** Card names starting with (or close to) {@code prefix}, for the CLI's {@code search}. */
    public static List<String> search(final String prefix, final int max) {
        return suggestions(prefix, max);
    }

    /** A token by Forge token script name ({@code r_1_1_elemental}), or {@code null}. */
    public static PaperToken token(final String script) {
        // getAllTokens() is Forge's token database; tokens are named by the script file name, not by a card name.
        return StaticData.instance().getAllTokens().getToken(script);
    }

    /** Token script names close to {@code script} (read from the tokenscripts folder), for error messages. */
    public static List<String> tokenSuggestions(final String script) {
        final Set<String> names = new LinkedHashSet<>();
        final java.io.File dir = ForgeBootstrap.resDir() == null ? null : new java.io.File(ForgeBootstrap.resDir(), "tokenscripts");
        final String[] files = dir == null ? null : dir.list();
        if (files != null) {
            for (final String f : files) {
                if (f.endsWith(".txt")) {
                    names.add(f.substring(0, f.length() - 4));
                }
            }
        }
        return Names.suggest(script, names, 3);
    }
}
