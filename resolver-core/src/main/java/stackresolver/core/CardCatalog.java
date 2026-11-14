/*
 * CardCatalog.java: what the app needs to know about a card before anything is resolved.
 *
 * Who uses it: the app (EngineHost and the card search and "add to stack" screens: search box,
 * card details, the options of "what can I put on the stack from this card"), the CLI's "search"
 * and "card" commands, and CardCatalogTest. It returns plain typed records (CardInfo,
 * StackOption, TargetSpec) instead of JSON so Kotlin can use them directly.
 *
 * Nothing here decides a rule. To find out what a card offers, it builds a small throw-away
 * Forge game (like Abilities does) with the card in hand, graveyard and battlefield and asks
 * Forge's own objects (SpellAbility, Trigger, TargetRestrictions) what they say.
 */
package stackresolver.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import forge.CardStorageReader;
import forge.StaticData;
import forge.card.CardRules;
import forge.card.CardSplitType;
import forge.card.CardStateName;
import forge.card.ColorSet;
import forge.card.ICardFace;
import forge.card.mana.ManaCost;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.cost.CostPartMana;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetRestrictions;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import stackresolver.core.engine.ActionPlayer;
import stackresolver.core.engine.CardLookup;
import stackresolver.core.engine.PutPlayer;
import stackresolver.core.engine.RunContext;
import stackresolver.core.engine.ScenarioLoader;
import stackresolver.core.scenario.ScenarioParser;
import stackresolver.core.util.Names;

/**
 * What the app needs to know about cards before anything is resolved: name search over the whole
 * card database, and for one card its printed characteristics and everything from it that can go
 * on the stack (the spell and its faces and alternative costs, each activated ability, each
 * triggered ability), with what has to be chosen when it is added (targets, X, modes, kicker).
 * Mana abilities are listed too, flagged, because they never use the stack.
 *
 * <p>Everything here is in scenario terms: a {@link StackOption} maps one to one onto a
 * {@code put} action ({@code face}, {@code alt}, {@code ability}, {@code trigger}).
 */
public final class CardCatalog {
    private CardCatalog() {
    }

    /**
     * One face of a card as printed (a single-faced card has one). Fields are display text; power,
     * toughness and loyalty are null when the face has none.
     */
    public record Face(String name, String manaCost, String typeLine, String text, String power, String toughness,
                       String loyalty) {
    }

    /**
     * One targeting part of a spell or ability.
     *
     * @param prompt  Forge's description ("any target", "target spell", ...)
     * @param kinds   lower-case kinds of legal targets: player, creature, planeswalker, battle, permanent,
     *                artifact, enchantment, land, spell, card, ... (approximate: the engine has the last word)
     * @param zones   zones the targets are in: battlefield, stack, graveyard, ... (players have none)
     * @param min     fewest targets
     * @param max     most targets
     * @param generic the reference to use when the target does not matter ({@code "?"}), or {@code null}
     *                when an unspecified target is not possible (a spell on the stack, a card in a graveyard)
     */
    public record TargetSpec(String prompt, List<String> kinds, List<String> zones, int min, int max, String generic) {
        /** Whether a player is a legal target. */
        public boolean canTargetPlayers() {
            return kinds.contains("player") || kinds.contains("opponent") || kinds.contains("any");
        }

        /** Whether the targets are spells or abilities on the stack. */
        public boolean onStack() {
            return zones.contains("stack");
        }
    }

    /**
     * Something from a card that can be put on the stack.
     *
     * @param kind        {@code spell}, {@code ability} or {@code trigger}
     * @param label       short label ("Spell", "Stomp (adventure)", "Flashback", "Ability 2", "Trigger")
     * @param text        the rules text of this spell, ability or trigger
     * @param cost        the printed cost ("{1}{R}", "{T}, Sacrifice ~"); empty for triggers
     * @param face        for spells: the face cast (the {@code face} field of a put action), or {@code null}
     * @param alt         for spells: the alternative cost (the {@code alt} field), or {@code null}
     * @param index       1-based ability or trigger number (the {@code ability} or {@code trigger} field); 0 for spells
     * @param mana        a mana ability: shown, but it never uses the stack
     * @param unsupported why it cannot be put on the stack yet, or {@code null}
     * @param xRequired   the cost has X: it must be chosen when the object is added
     * @param modes       the modes of a modal spell or ability (empty if not modal)
     * @param minModes    fewest modes to choose (0 if not modal)
     * @param maxModes    most modes to choose (0 if not modal)
     * @param kicker      kicker costs ("Kicker {4}"), in scenario order (kicker 1, kicker 2)
     * @param targets     the targeting parts, in scenario order (for a modal object: none, see modeTargets)
     * @param modeTargets for a modal object: the targeting parts of each mode; the scenario lists the
     *                    targets of the chosen modes one after the other
     */
    public record StackOption(String kind, String label, String text, String cost, String face, String alt, int index,
                              boolean mana, String unsupported, boolean xRequired, List<String> modes, int minModes,
                              int maxModes, List<String> kicker, List<TargetSpec> targets,
                              List<List<TargetSpec>> modeTargets) {
        /** Whether the app can offer this option: not a mana ability and nothing unsupported. */
        public boolean addable() {
            return !mana && unsupported == null;
        }
    }

    /**
     * A card as printed.
     *
     * @param name      the card's full name
     * @param manaCost  the mana cost as Forge writes it; for split cards both halves joined by " // "
     * @param typeLine  "Creature — Human Shaman"
     * @param text      rules text, one line per ability
     * @param imageName the name to look the card up by on Scryfall (the full card name)
     * @param colors    W, U, B, R, G in that order; empty for colourless
     * @param permanent whether it can be on the battlefield (not an instant or sorcery)
     * @param faces     each face (one for ordinary cards)
     * @param options   everything that can go on the stack from this card
     */
    public record CardInfo(String name, String manaCost, String typeLine, String text, String power, String toughness,
                           String loyalty, List<String> colors, boolean permanent, boolean creature, boolean land,
                           List<Face> faces, List<StackOption> options, String imageName) {
    }

    /** Card info already built, by full card name (building one runs a small Forge game). */
    private static final Map<String, CardInfo> INFO = new ConcurrentHashMap<>();
    /** The search index, built on first use: {normalized name, lookup key} pairs. "volatile" makes the lazy build safe across threads. */
    private static volatile List<String[]> searchIndex;

    // ---- search ----------------------------------------------------------------------------------------

    /**
     * Card names for a search box: exact match first, then names starting with the text, then names
     * with a word starting with it, then names containing it; close names (typos) only when nothing
     * matches. Each card appears once (a face name finds the whole card).
     */
    public static List<String> search(final String query, final int max) {
        final String q = Names.normalize(query == null ? "" : query);
        if (q.isEmpty()) {
            return List.of();
        }
        final List<String[]> index = index();
        // Four tiers, best match first: exact, prefix, a word starts with it, substring (only from 3 letters, to avoid noise).
        final List<List<String>> tiers = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (final String[] e : index) {
            final String n = e[0];
            if (n.equals(q)) {
                tiers.get(0).add(e[1]);
            } else if (n.startsWith(q)) {
                tiers.get(1).add(e[1]);
            } else if (n.contains(" " + q)) {
                tiers.get(2).add(e[1]);
            } else if (q.length() >= 3 && n.contains(q)) {
                tiers.get(3).add(e[1]);
            }
        }
        final Set<String> out = new LinkedHashSet<>();
        for (final List<String> tier : tiers) {
            // shorter names first within a tier: "Bolt" before "Boltwing Marauder"
            tier.sort((a, b) -> a.length() != b.length() ? Integer.compare(a.length(), b.length()) : a.compareTo(b));
            for (final String key : tier) {
                if (out.size() >= max) {
                    break;
                }
                final String name = displayName(key);
                if (name != null) {
                    out.add(name);
                }
            }
        }
        if (out.isEmpty() && q.length() >= 3) {
            out.addAll(CardLookup.suggestions(query, Math.min(max, 5)));
        }
        return new ArrayList<>(out);
    }

    // ---- matching text read from a photo --------------------------------------------------------------------

    /**
     * One card a piece of OCR text may stand for.
     *
     * @param name     the card's proper name (what the app adds to the board)
     * @param matched  the name that was actually matched: the card's name, or one face of it ("Stomp" for Bonecrusher Giant)
     * @param distance edit distance between the normalized text and {@code matched} (0 for an exact match)
     * @param exact    whether the normalized text equals the normalized name (or face name) letter for letter
     * @param gap      how far this card is ahead of every other different card, in edits: 0 means a tie with another card,
     *                 negative means another card is closer; 99 when there is no other candidate
     */
    public record TitleMatch(String name, String matched, int distance, boolean exact, int gap) {
        /** True when the text matched a face name rather than the card's own name (split, adventure, double-faced cards). */
        public boolean faceOnly() {
            return !Names.normalize(name).equals(Names.normalize(matched));
        }
    }

    /** Words that start a type line ("Legendary Creature — Elf") or are one on their own ("Instant"). */
    private static final Set<String> TYPE_WORDS = Set.of("legendary", "basic", "snow", "world", "tribal", "kindred", "artifact",
            "creature", "enchantment", "instant", "sorcery", "land", "planeswalker", "battle", "token");
    /** Real card names have at most about 8 words; longer lines are rules text. */
    private static final int MAX_TITLE_WORDS = 9;
    /** Typo matching is only tried on lines of up to this many words: rules text has more, and fuzzy matching is the slow part. */
    private static final int MAX_FUZZY_WORDS = 6;
    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern MANA_TOKEN = java.util.regex.Pattern.compile("[0-9wubrgxc]{1,3}");
    private static final int MAX_TITLE_CHARS = 45;
    /** How many different cards {@link #matchTitle(String)} returns at most. */
    private static final int MAX_MATCHES = 5;
    /** Normalized name → every lookup key with that name, built on first use from the search index. */
    private static volatile Map<String, List<String>> exactIndex;

    /** Candidate cards for a line of text read from a photo; see {@link #matchTitle(String, boolean)}. */
    public static List<TitleMatch> matchTitle(final String ocrText) {
        return matchTitle(ocrText, false);
    }

    /**
     * Candidate cards for a line of text read from a photo of a card (its title), best first; empty when
     * the text does not look like a title or nothing is close enough.
     *
     * <p>The rules, all about text and none about Magic: the text and the names are normalized (case,
     * accents, punctuation); an exact full-title match wins; otherwise names within one edit per six
     * characters of the text are candidates (a text of five characters or fewer, and names shorter than
     * six, must match exactly, because one edit turns one short card into another); ties in distance
     * prefer the longer name. Lines that look like a type line ("Legendary Creature — Elf") or like rules
     * text (many words, very long) are dropped. A mana cost glued on the end by the reader ("Lightning
     * Bolt R") is stripped when the full text matches nothing. A face name ("Stomp", "Ice") gives its
     * whole card. Each card appears once, with its best distance. Call it on the engine thread: it may
     * load card scripts.
     *
     * @param exactOnly only exact full-title matches (cheap; used to look for a title inside a longer line)
     */
    public static List<TitleMatch> matchTitle(final String ocrText, final boolean exactOnly) {
        final String raw = ocrText == null ? "" : ocrText.trim();
        if (!looksLikeTitleShape(raw)) {
            return List.of();
        }
        // Forge writes the ligature as "Ae" ("Aether Vial"); normalize() would keep it as one letter
        final String q = Names.normalize(raw.replace("Æ", "Ae").replace("æ", "ae"));
        if (looksLikeTypeLine(raw, q)) {
            return List.of();
        }
        final List<String> variants = titleVariants(q);
        // exact matches first, on the full text and then without a trailing mana cost; a fuzzy hit on the full
        // text ("lightning bolt r" is 2 edits from "lightning bolt") must not hide an exact one without the cost
        for (final String variant : variants) {
            final List<TitleMatch> found = matchNormalized(variant, true);
            if (!found.isEmpty()) {
                return found;
            }
        }
        if (!exactOnly) {
            for (final String variant : variants) {
                final List<TitleMatch> found = matchNormalized(variant, false);
                if (!found.isEmpty()) {
                    return found;
                }
            }
        }
        return List.of();
    }

    /**
     * Whether a line read from a photo could be a card title at all, judged by its shape only (capital start, not a
     * sentence, not a type line, not too long). Cheap: use it to skip lines before asking the engine to match them.
     */
    public static boolean mayBeTitle(final String ocrText) {
        final String raw = ocrText == null ? "" : ocrText.trim();
        if (!looksLikeTitleShape(raw) || raw.length() > MAX_TITLE_CHARS) {
            return false;
        }
        final String q = Names.normalize(raw);
        return q.length() >= 3 && !looksLikeTypeLine(raw, q) && q.split(" ").length <= MAX_TITLE_WORDS;
    }

    /**
     * Cheap shape test before any matching: a card title starts with a capital letter or a digit
     * ("glory." from flavour text does not), does not end with a full stop, comma or colon (a sentence
     * does), and is not just a dash. Leading one- or two-letter lowercase junk ("o Counterspell", a symbol
     * the reader took for a letter) is skipped before looking at the first real word.
     */
    private static boolean looksLikeTitleShape(final String raw) {
        if (raw.isEmpty()) {
            return false;
        }
        final char last = raw.charAt(raw.length() - 1);
        if (last == '.' || last == ',' || last == ';' || last == ':') {
            return false;
        }
        for (final String token : WHITESPACE.split(raw)) {
            int i = 0;
            while (i < token.length() && !Character.isLetterOrDigit(token.charAt(i))) {
                i++; // leading quote, bullet or dash
            }
            if (i == token.length()) {
                continue; // a token with no letters at all ("-", "|"): ignore it
            }
            final char c = token.charAt(i);
            final int alnum = (int) token.chars().filter(Character::isLetterOrDigit).count();
            if (alnum <= 2 && Character.isLowerCase(c)) {
                continue; // junk before the title
            }
            return Character.isUpperCase(c) || Character.isDigit(c);
        }
        return false;
    }

    /**
     * The text itself, then without 1 or 2 trailing tokens that look like mana symbols ("1", "2r", "ub"), then
     * each of those without a leading token of one or two characters (reader junk before the title).
     */
    private static List<String> titleVariants(final String q) {
        final List<String> out = new ArrayList<>();
        out.add(q);
        String cur = q;
        for (int i = 0; i < 2; i++) {
            final int sp = cur.lastIndexOf(' ');
            if (sp < 0 || !MANA_TOKEN.matcher(cur.substring(sp + 1)).matches()) {
                break;
            }
            cur = cur.substring(0, sp);
            out.add(cur);
        }
        for (final String v : new ArrayList<>(out)) {
            final int sp = v.indexOf(' ');
            if (sp > 0 && sp <= 2) {
                out.add(v.substring(sp + 1));
            }
        }
        return out;
    }

    /** Any dash a reader may produce for the one in "Creature (em dash) Elf": em, en, minus, figure dash, hyphen, tilde. */
    private static boolean isDash(final char c) {
        return c == '—' || c == '–' || c == '−' || c == '‒' || c == '-' || c == '~';
    }

    /**
     * Type lines and bare type words are not titles: "Instant", "Basic Land", "Legendary Creature",
     * "Artifact Creature", "Snow Land" (two type words in a row at the start), a type word followed by a
     * dash anywhere ("Creature - Elf Druid"), or a line that starts with a dash ("- Forest").
     */
    private static boolean looksLikeTypeLine(final String raw, final String q) {
        if (q.isEmpty()) {
            return false;
        }
        final String trimmed = raw.trim();
        if (!trimmed.isEmpty() && isDash(trimmed.charAt(0))) {
            return true;
        }
        final String[] words = q.split(" ");
        boolean allType = true;
        for (final String w : words) {
            allType &= TYPE_WORDS.contains(w);
        }
        boolean dash = false;
        for (int i = 0; i < raw.length(); i++) {
            // a hyphen inside a word ("Will-o'-the-Wisp") is not a type line's dash; one with a space beside it is
            final boolean spaced = (i > 0 && raw.charAt(i - 1) == ' ') || (i + 1 < raw.length() && raw.charAt(i + 1) == ' ');
            dash |= isDash(raw.charAt(i)) && (raw.charAt(i) != '-' || spaced);
        }
        final boolean twoTypeWords = words.length >= 2 && TYPE_WORDS.contains(words[0]) && TYPE_WORDS.contains(words[1]);
        return allType || twoTypeWords || (TYPE_WORDS.contains(words[0]) && dash);
    }

    /**
     * Whether a piece of text read from a photo looks like (the left part of) a type line: a whole type line,
     * or text ending in a dash after a type word. The reader sometimes cuts "Basic Land - Forest" in two, and
     * the right part ("Forest") must then not be taken for a title.
     */
    public static boolean isTypeLineFragment(final String ocrText) {
        final String raw = ocrText == null ? "" : ocrText.trim();
        if (raw.isEmpty()) {
            return false;
        }
        final String q = Names.normalize(raw);
        if (q.isEmpty()) {
            return isDash(raw.charAt(raw.length() - 1)); // just a dash
        }
        if (looksLikeTypeLine(raw, q)) {
            return true;
        }
        // "Basic Land -" and "Legendary -" end with a dash; the last word before it is a type word
        return isDash(raw.charAt(raw.length() - 1)) && TYPE_WORDS.contains(q.substring(q.lastIndexOf(' ') + 1));
    }

    /** The matching proper, on already normalized text. */
    private static List<TitleMatch> matchNormalized(final String q, final boolean exactOnly) {
        if (q.length() < 3 || q.chars().filter(Character::isLetter).count() < 3) {
            return List.of();
        }
        // per card: smallest distance and the name (card or face) that gave it
        final Map<String, Integer> bestDistance = new LinkedHashMap<>();
        final Map<String, String> bestMatched = new LinkedHashMap<>();
        final List<String> exactKeys = exactIndex().get(q);
        if (exactKeys != null) {
            for (final String key : exactKeys) {
                addCandidate(bestDistance, bestMatched, key, 0);
            }
        }
        if (bestDistance.isEmpty() && !exactOnly) {
            // not an exact title: rules text is long, titles are not
            if (q.length() > MAX_TITLE_CHARS || q.split(" ").length > MAX_FUZZY_WORDS) {
                return List.of();
            }
            final int maxEdits = q.length() / 6; // integer division: 0 for 5 characters or fewer
            if (maxEdits > 0) {
                final byte[] qh = histogram(q);
                final List<Fuzzy>[] buckets = fuzzyIndex();
                // only names whose length is within maxEdits of the text's can be that close
                for (int len = Math.max(6, q.length() - maxEdits); len <= Math.min(buckets.length - 1, q.length() + maxEdits); len++) {
                    for (final Fuzzy f : buckets[len]) {
                        if (histogramGap(qh, f.hist()) > 2 * maxEdits) {
                            continue; // a cheap lower bound on the edit distance rules this name out
                        }
                        final int d = Names.distanceAtMost(q, f.norm(), maxEdits);
                        if (d <= maxEdits) {
                            addCandidate(bestDistance, bestMatched, f.key(), d);
                        }
                    }
                }
            }
        }
        final List<String> names = new ArrayList<>(bestDistance.keySet());
        // closest first; among equals the longer name (more specific), then alphabetical for a stable order
        names.sort((a, b) -> {
            final int c = Integer.compare(bestDistance.get(a), bestDistance.get(b));
            if (c != 0) {
                return c;
            }
            final int len = Integer.compare(Names.normalize(b).length(), Names.normalize(a).length());
            return len != 0 ? len : a.compareTo(b);
        });
        final List<TitleMatch> out = new ArrayList<>();
        for (final String name : names) {
            if (out.size() >= MAX_MATCHES) {
                break;
            }
            final int d = bestDistance.get(name);
            int bestOther = Integer.MAX_VALUE;
            for (final String other : names) {
                if (!other.equals(name)) {
                    bestOther = Math.min(bestOther, bestDistance.get(other));
                }
            }
            out.add(new TitleMatch(name, bestMatched.get(name), d, d == 0, bestOther == Integer.MAX_VALUE ? 99 : bestOther - d));
        }
        return out;
    }

    /** Records a lookup key as a candidate for its card, keeping the smallest distance seen for that card. */
    private static void addCandidate(final Map<String, Integer> distance, final Map<String, String> matched, final String key, final int d) {
        final String name = displayName(key);
        if (name == null) {
            return;
        }
        final Integer old = distance.get(name);
        if (old == null || d < old) {
            distance.put(name, d);
            matched.put(name, key.replace('_', ' '));
        }
    }

    /** A name for fuzzy matching: normalized text, lookup key, and how often each letter occurs (for a quick bound). */
    private record Fuzzy(String norm, String key, byte[] hist) {
    }

    /** Names of 6 or more characters, bucketed by length (the array index is the length), built on first use. */
    private static volatile List<Fuzzy>[] fuzzyBuckets;

    @SuppressWarnings("unchecked")
    private static List<Fuzzy>[] fuzzyIndex() {
        List<Fuzzy>[] b = fuzzyBuckets;
        if (b == null) {
            synchronized (CardCatalog.class) {
                b = fuzzyBuckets;
                if (b == null) {
                    final List<Fuzzy>[] built = new List[MAX_TITLE_CHARS + 8];
                    for (int i = 0; i < built.length; i++) {
                        built[i] = new ArrayList<>();
                    }
                    for (final String[] e : index()) {
                        if (e[0].length() >= 6 && e[0].length() < built.length) {
                            built[e[0].length()].add(new Fuzzy(e[0], e[1], histogram(e[0])));
                        }
                    }
                    b = built;
                    fuzzyBuckets = b;
                }
            }
        }
        return b;
    }

    /** Counts of a-z (slots 0-25), digits (26) and anything else (27) in normalized text. */
    private static byte[] histogram(final String s) {
        final byte[] h = new byte[28];
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            final int slot = c >= 'a' && c <= 'z' ? c - 'a' : Character.isDigit(c) ? 26 : 27;
            if (h[slot] < 127) {
                h[slot]++;
            }
        }
        return h;
    }

    /**
     * Sum of the differences of letter counts. One edit changes this by at most 2, so the edit distance
     * is at least half of it: names whose gap exceeds twice the allowed edits cannot match.
     */
    private static int histogramGap(final byte[] a, final byte[] b) {
        int sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs(a[i] - b[i]);
        }
        return sum;
    }

    /**
     * Whether the card can be on the battlefield (not an instant or sorcery), judged from its printed
     * type only; cheap (no game is built), unlike {@link #info}. False when there is no such card.
     */
    public static boolean isPermanent(final String cardName) {
        final PaperCard pc = CardLookup.find(cardName);
        return pc != null && pc.getRules().getType().isPermanent();
    }

    /** Normalized name → lookup keys, built once from {@link #index()}. */
    private static Map<String, List<String>> exactIndex() {
        Map<String, List<String>> m = exactIndex;
        if (m == null) {
            synchronized (CardCatalog.class) {
                m = exactIndex;
                if (m == null) {
                    final Map<String, List<String>> built = new java.util.HashMap<>();
                    for (final String[] e : index()) {
                        built.computeIfAbsent(e[0], k -> new ArrayList<>(1)).add(e[1]);
                    }
                    m = built;
                    exactIndex = m;
                }
            }
        }
        return m;
    }

    /** Normalized name → lookup key, built once from the card name index. */
    private static List<String[]> index() {
        // Double-checked locking: the unsynchronized first test keeps the common case fast, the synchronized block makes sure only one thread builds the index.
        List<String[]> idx = searchIndex;
        if (idx == null) {
            synchronized (CardCatalog.class) {
                idx = searchIndex;
                if (idx == null) {
                    final List<String[]> list = new ArrayList<>();
                    // The card reader's lookup keys are every name the lazy index knows, including face names (our overlay of CardStorageReader).
                    final CardStorageReader reader = ForgeBootstrap.cardReader();
                    if (reader != null) {
                        for (final String k : reader.getLookupKeys()) {
                            list.add(new String[] {Names.normalize(k.replace('_', ' ')), k});
                        }
                    }
                    if (list.isEmpty()) {
                        for (final PaperCard pc : StaticData.instance().getCommonCards().getUniqueCards()) {
                            list.add(new String[] {Names.normalize(pc.getName()), pc.getName()});
                        }
                    }
                    idx = Collections.unmodifiableList(list);
                    searchIndex = idx;
                }
            }
        }
        return idx;
    }

    /** The card's proper name for a lookup key, or null if it cannot be loaded. */
    private static String displayName(final String key) {
        final PaperCard pc = CardLookup.find(key.replace('_', ' '));
        return pc == null ? null : pc.getName();
    }

    // ---- one card ----------------------------------------------------------------------------------------

    /** The card's characteristics and stack options, or {@code null} if there is no such card. */
    public static CardInfo info(final String cardName) {
        final PaperCard paper = CardLookup.find(cardName);
        if (paper == null) {
            return null;
        }
        // computeIfAbsent: build once per card; later calls (and other threads) get the stored value.
        return INFO.computeIfAbsent(paper.getName(), n -> build(paper));
    }

    /** Reads a PaperCard's printed data (CardRules is Forge's parsed card script) and lists its stack options. */
    private static CardInfo build(final PaperCard paper) {
        final CardRules rules = paper.getRules();
        final List<Face> faces = new ArrayList<>();
        // getAllFaces: front, back, adventure half, split halves.
        for (final ICardFace f : rules.getAllFaces()) {
            if (f != null) {
                faces.add(face(f));
            }
        }
        final ICardFace main = rules.getMainPart();
        // A split card (Fire // Ice) shows both halves in one line.
        final boolean split = rules.getSplitType() == CardSplitType.Split && rules.getOtherPart() != null;
        final String manaCost = split ? cost(main.getManaCost()) + " // " + cost(rules.getOtherPart().getManaCost())
                : cost(main.getManaCost());
        final String text = split ? clean(main.getOracleText()) + "\n//\n" + clean(rules.getOtherPart().getOracleText())
                : clean(main.getOracleText());
        final List<String> colors = colors(rules.getColor());
        final var type = rules.getType();
        return new CardInfo(paper.getName(), manaCost, typeLine(rules.getType().toString()), text,
                blankToNull(main.getPower()), blankToNull(main.getToughness()), blankToNull(main.getInitialLoyalty()),
                colors, type.isPermanent(), type.isCreature(), type.isLand(), faces, options(paper.getName()), paper.getName());
    }

    private static Face face(final ICardFace f) {
        return new Face(f.getName(), cost(f.getManaCost()), typeLine(f.getType().toString()), clean(f.getOracleText()),
                blankToNull(f.getPower()), blankToNull(f.getToughness()), blankToNull(f.getInitialLoyalty()));
    }

    private static String cost(final ManaCost c) {
        return c == null || c.isNoCost() ? "" : c.toString();
    }

    private static String typeLine(final String t) {
        return t.replace(" - ", " — ");
    }

    private static String clean(final String s) {
        return s == null ? "" : s.replace("\\n", "\n").replace("\r", "").trim();
    }

    private static String blankToNull(final String s) {
        return s == null || s.isBlank() ? null : s;
    }

    /** The colours of a card as W, U, B, R, G letters, in that order. */
    private static List<String> colors(final ColorSet c) {
        final List<String> out = new ArrayList<>();
        if (c.hasWhite()) {
            out.add("W");
        }
        if (c.hasBlue()) {
            out.add("U");
        }
        if (c.hasBlack()) {
            out.add("B");
        }
        if (c.hasRed()) {
            out.add("R");
        }
        if (c.hasGreen()) {
            out.add("G");
        }
        return out;
    }

    // ---- stack options ---------------------------------------------------------------------------------

    /**
     * Everything that can be put on the stack from the named card, built by loading a throw-away
     * game and asking Forge: spells (every face and alternative cost), activated and mana abilities,
     * triggered abilities. The order and numbering are the scenario format's.
     */
    private static List<StackOption> options(final String name) {
        final String json = "{\"format\":\"stack-scenario/1\",\"players\":[{\"id\":\"A\",\"hand\":[{\"id\":\"inhand\",\"card\":"
                + Resolver.GSON.toJson(name) + "}],\"graveyard\":[{\"id\":\"ingrave\",\"card\":" + Resolver.GSON.toJson(name)
                + "}],\"battlefield\":[{\"id\":\"inplay\",\"card\":" + Resolver.GSON.toJson(name)
                // empty libraries: nothing here draws, and 2 x 40 placeholder cards would only cost time
                + "}],\"library\":[]},{\"id\":\"B\",\"library\":[]}],\"actions\":[]}";
        final RunContext ctx = new RunContext(ScenarioParser.parse(json));
        ScenarioLoader.load(ctx);
        final Player a = ctx.players.get("A");
        final Card inHand = ctx.card("inhand");
        final Card inPlay = ctx.card("inplay");
        final List<StackOption> out = new ArrayList<>();

        // spells: every face and alternative cost (from the hand, plus those cast from a graveyard: flashback, ...)
        final List<SpellAbility> spells = new ArrayList<>(ActionPlayer.candidates(inHand, a, false));
        final Card inGrave = ctx.card("ingrave");
        if (inGrave != null) {
            for (final SpellAbility sa : ActionPlayer.candidates(inGrave, a, false)) {
                if (sa.getAlternativeCost() != null
                        && PutPlayer.GRAVEYARD_ALT_COSTS.contains(Names.normalize(sa.getAlternativeCost().name()))
                        && spells.stream().noneMatch(x -> x.getAlternativeCost() == sa.getAlternativeCost())) {
                    spells.add(sa);
                }
            }
        }
        final Set<String> faceNames = new LinkedHashSet<>();
        for (final SpellAbility sa : spells) {
            faceNames.add(faceName(inHand, sa));
        }
        for (final SpellAbility sa : spells) {
            final String face = faceName(inHand, sa);
            final String alt = sa.getAlternativeCost() == null ? null : sa.getAlternativeCost().name();
            String label = faceNames.size() > 1 ? face + faceKind(inHand, sa) : "Spell";
            if (alt != null) {
                label += " · " + altLabel(alt);
            }
            out.add(option("spell", label, sa.getHostCard() == null ? inHand : sa.getHostCard(), sa, faceNames.size() > 1 ? face : null, alt, 0,
                    false, null));
        }

        // activated abilities (numbered as the scenario format counts them), then mana abilities
        if (inPlay != null && inPlay.isInZone(ZoneType.Battlefield)) {
            final List<SpellAbility> acts = ActionPlayer.candidates(inPlay, a, true);
            int i = 1;
            for (final SpellAbility sa : acts) {
                final String label = acts.size() > 1 ? "Ability " + i : "Ability";
                out.add(option("ability", label, inPlay, sa, null, null, i++, false, null));
            }
            // Mana abilities are listed for completeness but never go on the stack.
            for (final SpellAbility sa : inPlay.getManaAbilities()) {
                sa.setActivatingPlayer(a);
                out.add(option("ability", "Mana ability", inPlay, sa, null, null, 0, true, null));
            }
        }

        // triggered abilities
        // Triggered abilities: each is turned into the ability the trigger would put on the stack (what PutPlayer builds), and those that cannot be put on a stack alone are marked unsupported.
        final List<Trigger> triggers = new ArrayList<>(inHand.getTriggers());
        int t = 1;
        for (final Trigger tr : triggers) {
            final String label = triggers.size() > 1 ? "Trigger " + t : "Trigger";
            final String text = Abilities.clean(tr.getParam("TriggerDescription") == null ? tr.toString()
                    : tr.getParam("TriggerDescription"), inHand);
            SpellAbility sa = null;
            String unsupported = null;
            if (!tr.hasParam("Execute")) {
                unsupported = "it has no effect of its own to put on the stack";
            } else {
                try {
                    sa = AbilityFactory.getAbility(inHand, tr.getParam("Execute"));
                    sa.setActivatingPlayer(a);
                    sa.setTrigger(tr);
                    if (PutPlayer.usesTriggeringObjects(sa)) {
                        unsupported = "it refers to what triggered it, which the stack alone does not say:"
                                + " put the card on the board and cast the spell that triggers it";
                    }
                } catch (final RuntimeException e) {
                    unsupported = "Forge could not build this ability (" + e.getMessage() + ")";
                }
            }
            if (sa == null) {
                out.add(new StackOption("trigger", label, text, "", null, null, t, false, unsupported, false, List.of(), 0, 0,
                        List.of(), List.of(), List.of()));
            } else {
                final StackOption o = option("trigger", label, inHand, sa, null, null, t, false, unsupported);
                out.add(new StackOption(o.kind(), o.label(), text, "", null, null, t, false, unsupported, false, o.modes(),
                        o.minModes(), o.maxModes(), List.of(), o.targets(), o.modeTargets()));
            }
            t++;
        }
        return List.copyOf(out);
    }

    /** The name of the face this spell belongs to. */
    private static String faceName(final Card host, final SpellAbility sa) {
        final CardStateName st = sa.getCardStateName() == null ? CardStateName.Original : sa.getCardStateName();
        return host.hasState(st) ? host.getState(st).getName() : host.getName();
    }

    /** " (adventure)", " (back)" or similar, to tell the faces of one card apart. */
    private static String faceKind(final Card host, final SpellAbility sa) {
        final CardStateName st = sa.getCardStateName() == null ? CardStateName.Original : sa.getCardStateName();
        return switch (st) {
            case Secondary -> " (" + host.getRules().getSplitType().name().toLowerCase(Locale.ROOT) + ")";
            case Backside -> " (back)";
            default -> "";
        };
    }

    private static String altLabel(final String alt) {
        // AlternativeCost names are CamelCase ("Flashback", "MorphUp"): add spaces
        return alt.replaceAll("([a-z])([A-Z])", "$1 $2");
    }

    /** Builds one StackOption from a Forge spell or ability: text, cost, X, modes, kicker, targets. */
    private static StackOption option(final String kind, final String label, final Card host, final SpellAbility sa,
                                      final String face, final String alt, final int index, final boolean mana,
                                      final String unsupported) {
        final String text = Abilities.clean(sa.getDescription(), host);
        final String cost = sa.getPayCosts() == null ? "" : sa.getPayCosts().toSimpleString();
        final CostPartMana manaPart = sa.getPayCosts() == null ? null : sa.getPayCosts().getCostMana();
        final boolean x = manaPart != null && manaPart.getAmountOfX() > 0;
        final List<String> modes = new ArrayList<>();
        final List<List<TargetSpec>> modeTargets = new ArrayList<>();
        int minModes = 0;
        int maxModes = 0;
        if (sa.getApi() == ApiType.Charm) {
            for (final AbilitySub m : sa.getAdditionalAbilityList("Choices")) {
                modes.add(Abilities.clean(m.getDescription(), host));
                modeTargets.add(targets(host, m));
            }
            maxModes = parseInt(sa.getParamOrDefault("CharmNum", "1"), 1);
            minModes = sa.hasParam("MinCharmNum") ? parseInt(sa.getParam("MinCharmNum"), maxModes) : maxModes;
        }
        final List<String> kicker = new ArrayList<>();
        if ("spell".equals(kind)) {
            for (final OptionalCostValue v : GameActionUtil.getOptionalCostValues(sa)) {
                if (v.getType() == OptionalCost.Kicker1 || v.getType() == OptionalCost.Kicker2) {
                    kicker.add("Kicker " + v.getCost().toSimpleString());
                }
            }
        }
        final List<TargetSpec> targets = modes.isEmpty() ? targets(host, sa) : List.of();
        return new StackOption(kind, label, text, cost, face, alt, index, mana, unsupported, x, List.copyOf(modes),
                minModes, maxModes, List.copyOf(kicker), targets, List.copyOf(modeTargets));
    }

    /** The targeting parts of a spell or ability and its sub-abilities. */
    private static List<TargetSpec> targets(final Card host, final SpellAbility sa) {
        final List<TargetSpec> targets = new ArrayList<>();
        for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
            if (s.usesTargeting() && s.getTargetRestrictions() != null) {
                targets.add(target(host, s));
            }
        }
        return List.copyOf(targets);
    }

    /** An integer from Forge script text, or the default if it is not a plain number (an expression such as "X"). */
    private static int parseInt(final String s, final int dflt) {
        try {
            return Integer.parseInt(s.trim());
        } catch (final RuntimeException e) {
            return dflt;
        }
    }

    /** Target spec of one targeting part; also used for the modes of a modal spell once chosen. */
    static TargetSpec target(final Card host, final SpellAbility s) {
        final TargetRestrictions tr = s.getTargetRestrictions();
        final Set<String> kinds = new LinkedHashSet<>();
        // ValidTgts entries look like "Creature.nonBlack" or "Any": the part before the first "." "+" or "$" is the kind of target.
        for (final String v : tr.getValidTgts()) {
            String k = v.split("[.+$]", 2)[0].trim().toLowerCase(Locale.ROOT);
            // "Any target" means player, creature, planeswalker or battle.
            if (k.equals("any")) {
                kinds.add("player");
                kinds.add("creature");
                kinds.add("planeswalker");
                kinds.add("battle");
                continue;
            }
            if (!k.isEmpty()) {
                kinds.add(k);
            }
        }
        final List<String> zones = new ArrayList<>();
        for (final ZoneType z : tr.getZone()) {
            zones.add(z.name().toLowerCase(Locale.ROOT));
        }
        if (zones.contains("stack")) {
            // what kind of stack object: TargetType$ Spell / Activated / Triggered (default: spells)
            kinds.clear();
            final String tt = s.getParamOrDefault("TargetType", "Spell");
            for (final String t : tt.split(",")) {
                switch (t.trim()) {
                    case "Activated" -> kinds.add("ability");
                    case "Triggered" -> kinds.add("trigger");
                    default -> kinds.add("spell");
                }
            }
        }
        int min;
        int max;
        // Some targeting counts are expressions Forge can only evaluate with a card in play; fall back to exactly one.
        try {
            min = tr.getMinTargets(host, s);
            max = tr.getMaxTargets(host, s);
        } catch (final RuntimeException e) {
            min = 1;
            max = 1;
        }
        // "?" (unspecified target) only makes sense when a player or a permanent can be the target.
        final boolean playerOk = kinds.contains("player") || kinds.contains("opponent");
        final boolean permanentOk = zones.contains("battlefield");
        final String generic = playerOk || permanentOk ? "?" : null;
        return new TargetSpec(ActionPlayer.targetPrompt(s), List.copyOf(kinds), List.copyOf(zones), min, max, generic);
    }

    /** For tests and tools: every card's options in one map (slow; never used by the app). */
    static Map<String, CardInfo> cached() {
        return new LinkedHashMap<>(INFO);
    }
}
