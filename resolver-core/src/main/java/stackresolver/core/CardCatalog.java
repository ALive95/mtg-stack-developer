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

    /** One face of a card as printed (a single-faced card has one). */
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
     * @param generic the reference to use when the target does not matter ({@code "?"}), or {@code null}
     *                when an unspecified target is not possible (a spell on the stack, a card in a graveyard)
     */
    public record TargetSpec(String prompt, List<String> kinds, List<String> zones, int min, int max, String generic) {
        public boolean canTargetPlayers() {
            return kinds.contains("player") || kinds.contains("opponent") || kinds.contains("any");
        }

        public boolean onStack() {
            return zones.contains("stack");
        }
    }

    /**
     * Something from a card that can be put on the stack.
     *
     * @param kind        {@code spell}, {@code ability} or {@code trigger}
     * @param label       short label ("Spell", "Stomp (adventure)", "Flashback", "Ability 2", "Trigger")
     * @param face        for spells: the face cast ({@code put}'s {@code face}), or {@code null}
     * @param alt         for spells: the alternative cost ({@code put}'s {@code alt}), or {@code null}
     * @param index       1-based ability or trigger number ({@code put}'s {@code ability}/{@code trigger}); 0 for spells
     * @param mana        a mana ability: shown, but it never uses the stack
     * @param unsupported why it cannot be put on the stack yet, or {@code null}
     * @param xRequired   the cost has X: it must be chosen when the object is added
     * @param modes       the modes of a modal spell or ability (empty if not modal)
     * @param kicker      kicker costs ("Kicker {4}"), in scenario order (kicker 1, kicker 2)
     * @param targets     the targeting parts, in scenario order (for a modal object: none, see modeTargets)
     * @param modeTargets for a modal object: the targeting parts of each mode; the scenario lists the
     *                    targets of the chosen modes one after the other
     */
    public record StackOption(String kind, String label, String text, String cost, String face, String alt, int index,
                              boolean mana, String unsupported, boolean xRequired, List<String> modes, int minModes,
                              int maxModes, List<String> kicker, List<TargetSpec> targets,
                              List<List<TargetSpec>> modeTargets) {
        public boolean addable() {
            return !mana && unsupported == null;
        }
    }

    /**
     * A card as printed.
     *
     * @param imageName the name to look the card up by on Scryfall (the full card name)
     * @param colors    W, U, B, R, G in that order; empty for colourless
     */
    public record CardInfo(String name, String manaCost, String typeLine, String text, String power, String toughness,
                           String loyalty, List<String> colors, boolean permanent, boolean creature, boolean land,
                           List<Face> faces, List<StackOption> options, String imageName) {
    }

    private static final Map<String, CardInfo> INFO = new ConcurrentHashMap<>();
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

    /** Normalized name → lookup key, built once from the card name index. */
    private static List<String[]> index() {
        List<String[]> idx = searchIndex;
        if (idx == null) {
            synchronized (CardCatalog.class) {
                idx = searchIndex;
                if (idx == null) {
                    final List<String[]> list = new ArrayList<>();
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
        return INFO.computeIfAbsent(paper.getName(), n -> build(paper));
    }

    private static CardInfo build(final PaperCard paper) {
        final CardRules rules = paper.getRules();
        final List<Face> faces = new ArrayList<>();
        for (final ICardFace f : rules.getAllFaces()) {
            if (f != null) {
                faces.add(face(f));
            }
        }
        final ICardFace main = rules.getMainPart();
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
            for (final SpellAbility sa : inPlay.getManaAbilities()) {
                sa.setActivatingPlayer(a);
                out.add(option("ability", "Mana ability", inPlay, sa, null, null, 0, true, null));
            }
        }

        // triggered abilities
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

    private static String faceName(final Card host, final SpellAbility sa) {
        final CardStateName st = sa.getCardStateName() == null ? CardStateName.Original : sa.getCardStateName();
        return host.hasState(st) ? host.getState(st).getName() : host.getName();
    }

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

    private static List<TargetSpec> targets(final Card host, final SpellAbility sa) {
        final List<TargetSpec> targets = new ArrayList<>();
        for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
            if (s.usesTargeting() && s.getTargetRestrictions() != null) {
                targets.add(target(host, s));
            }
        }
        return List.copyOf(targets);
    }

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
        for (final String v : tr.getValidTgts()) {
            String k = v.split("[.+$]", 2)[0].trim().toLowerCase(Locale.ROOT);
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
        try {
            min = tr.getMinTargets(host, s);
            max = tr.getMaxTargets(host, s);
        } catch (final RuntimeException e) {
            min = 1;
            max = 1;
        }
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
