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
        public String message() {
            return "no card named \"" + wanted + "\""
                    + (suggestions.isEmpty() ? "" : " (did you mean " + String.join(" or ",
                    suggestions.stream().map(s -> "\"" + s + "\"").toList()) + "?)");
        }
    }

    private static final Map<String, PaperCard> CACHE = new ConcurrentHashMap<>();

    /** The card, or {@code null}. */
    public static PaperCard find(final String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        final String key = Names.normalize(name);
        final PaperCard cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final StaticData data = StaticData.instance();
        PaperCard pc = data.getCommonCards().getCard(name);
        if (pc == null) {
            data.attemptToLoadCard(name);
            pc = data.getCommonCards().getCard(name);
        }
        if (pc == null) {
            // the database is keyed by the full name: find what the lazy index resolved this name to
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

    public static NotFound notFound(final String name) {
        return new NotFound(name, suggestions(name, 3));
    }

    /** Card names close to {@code name}. */
    public static List<String> suggestions(final String name, final int max) {
        final Set<String> candidates = new LinkedHashSet<>();
        final CardStorageReader reader = ForgeBootstrap.cardReader();
        if (reader != null) {
            for (final String k : reader.getLookupKeys()) {
                candidates.add(k.replace('_', ' '));
            }
        }
        if (candidates.isEmpty()) {
            for (final PaperCard pc : StaticData.instance().getCommonCards().getUniqueCards()) {
                candidates.add(pc.getName());
            }
        }
        final List<String> out = new ArrayList<>();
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
        return StaticData.instance().getAllTokens().getToken(script);
    }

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
