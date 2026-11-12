package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import forge.card.CardStateName;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.effects.CharmEffect;
import forge.game.card.Card;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostPayment;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import stackresolver.core.scenario.Scenario.Play;
import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.util.Names;

/**
 * Puts one spell or ability on the stack the way the scenario says: chosen face or alternative
 * cost, modes, X, kicker, targets, and the cost policy of {@link CostPolicy} (no mana). The spell is
 * really cast, so "whenever you cast" triggers fire; they go on the stack when the run settles.
 */
public final class ActionPlayer {
    private ActionPlayer() {
    }

    public static void play(final RunContext ctx, final Play a, final boolean checkTiming) {
        if (a.put()) {
            PutPlayer.put(ctx, a);
            return;
        }
        final Game game = ctx.game;
        final String path = a.path();
        final Card host = sourceCard(ctx, a);
        final Player player = a.player() != null ? ctx.players.get(a.player())
                : a.activate() ? host.getController() : host.getOwner();

        final SpellAbility base = choose(ctx, a, host, player);
        base.setActivatingPlayer(player);
        final String what = describeAbility(ctx, base);

        SpellAbility sa = kickerAndX(a, base, player, what);

        // costs: no mana; choice costs only if named
        final Map<String, List<Card>> namedCosts = new LinkedHashMap<>();
        for (final Map.Entry<String, List<String>> e : a.costs().entrySet()) {
            final List<Card> cards = new ArrayList<>();
            for (int i = 0; i < e.getValue().size(); i++) {
                final Object o = RefResolver.resolve(ctx, e.getValue().get(i), path + ".costs." + e.getKey() + "[" + i + "]");
                if (!(o instanceof Card c)) {
                    throw ScenarioException.invalid(path + ".costs." + e.getKey() + "[" + i + "]", "expected a card");
                }
                cards.add(c);
            }
            namedCosts.put(e.getKey(), cards);
        }
        sa.setPayCosts(CostPolicy.apply(sa, a.costs(), ctx, path));
        // timing, zone and restrictions, checked on the cost the action really pays
        if (checkTiming && !sa.canPlay()) {
            throw ScenarioException.invalid(path, what + " cannot be " + (a.activate() ? "activated" : "cast")
                    + " now (timing, zone or a restriction); set options.checkTiming to false to allow it anyway");
        }

        // the card moves to the stack first (CR 601.2a), then modes, targets and costs
        Card onStack = host;
        if (sa.isSpell()) {
            host.setSplitStateToPlayAbility(sa);
            onStack = game.getAction().moveToStack(host, sa);
            sa.setHostCard(onStack);
        }
        sa.resetPaidHash();
        sa.setPaidLife(0);

        chooseModes(ctx, a, sa, what);
        chooseTargets(ctx, a, sa, player, what);

        game.getStack().freezeStack(sa);
        final CostPayment pay = new CostPayment(sa.getPayCosts(), sa);
        if (!pay.payComputerCosts(new CostPolicy.Decision(player, sa, namedCosts))) {
            throw ScenarioException.invalid(path + ".costs", what + ": the costs could not be paid with what is on the board");
        }
        final int before = game.getStack().size();
        game.getStack().addAndUnfreeze(sa);
        final SpellAbilityStackInstance top = game.getStack().peek();
        if (game.getStack().size() <= before || top == null || top.getSourceCard().getId() != onStack.getId()) {
            throw ScenarioException.invalid(path, "Forge did not put " + what + " on the stack (illegal targets?)");
        }
        if (a.id() != null) {
            ctx.actionStackObjects.put(a.id(), top.getSpellAbility());
        }
        ctx.userStackObjects.add(top.getSpellAbility());
        StepRunner.settle(ctx);
    }

    /** A fresh copy of the chosen spell or ability, with kicker and X applied. */
    static SpellAbility kickerAndX(final Play a, final SpellAbility base, final Player player, final String what) {
        final String path = a.path();
        // kicker and similar optional additional costs
        SpellAbility sa = base;
        if (a.kicker() > 0) {
            final List<OptionalCostValue> kickers = new ArrayList<>();
            for (final OptionalCostValue v : GameActionUtil.getOptionalCostValues(base)) {
                if (v.getType() == OptionalCost.Kicker1 || v.getType() == OptionalCost.Kicker2) {
                    kickers.add(v);
                }
            }
            if (kickers.isEmpty()) {
                throw ScenarioException.invalid(path + ".kicker", what + " has no kicker");
            }
            if (a.kicker() > kickers.size()) {
                throw ScenarioException.unsupported(path + ".kicker", what + ": kicked " + a.kicker()
                        + " times is not supported yet (multikicker)");
            }
            sa = GameActionUtil.addOptionalCosts(base, kickers.subList(0, a.kicker()));
        }
        sa = sa.copy(player);
        sa.setActivatingPlayer(player);

        // X: asked as soon as the card has X in its cost
        final CostPartMana mana = base.getPayCosts().getCostMana();
        final boolean hasX = mana != null && mana.getAmountOfX() > 0;
        if (hasX && a.x() == null) {
            throw ScenarioException.needsInput(path + ".x", what + ": choose X");
        }
        if (!hasX && a.x() != null) {
            throw ScenarioException.invalid(path + ".x", what + " has no X in its cost");
        }
        if (hasX) {
            sa.setXManaCostPaid(a.x());
        }

        return sa;
    }

    // ---- which card -------------------------------------------------------------------------------

    private static Card sourceCard(final RunContext ctx, final Play a) {
        final String path = a.path();
        final String src = a.source();
        if (ctx.hasId(src)) {
            final Card c = ctx.card(src);
            if (c == null) {
                throw ScenarioException.invalid(path, "\"" + src + "\" is no longer in the game");
            }
            if (!a.activate() && c.isInZone(ZoneType.Battlefield)) {
                throw ScenarioException.invalid(path, src + " is on the battlefield; use \"activate\" for its abilities");
            }
            return c;
        }
        if (a.activate()) {
            final List<Card> found = new ArrayList<>();
            for (final Card c : ctx.cardsNamed(src)) {
                if (c.isInZone(ZoneType.Battlefield) && (a.player() == null || c.getController() == ctx.players.get(a.player()))) {
                    found.add(c);
                }
            }
            if (found.size() == 1) {
                return found.get(0);
            }
            if (found.isEmpty()) {
                throw ScenarioException.invalid(path + ".activate", "no \"" + src + "\" on the battlefield" + Names.didYouMean(src, ctx.ids().keySet()));
            }
            throw ScenarioException.invalid(path + ".activate", "several \"" + src + "\" on the battlefield; use an id: "
                    + String.join(", ", found.stream().map(ctx::idOf).toList()));
        }
        // cast by name: an existing copy in the zone it is cast from, or a new card there
        if (a.player() == null) {
            throw ScenarioException.invalid(path + ".player", "who casts " + src + "?");
        }
        final Player p = ctx.players.get(a.player());
        final ZoneType from = a.from() == null ? ZoneType.Hand : ScenarioLoader.zoneType(a.from());
        if (from == null || from == ZoneType.Battlefield) {
            throw ScenarioException.invalid(path + ".from", "cast from hand, graveyard, exile or library");
        }
        for (final Card c : p.getCardsIn(from)) {
            if (Names.normalize(c.getName()).equals(Names.normalize(src))) {
                return c;
            }
        }
        final var paper = CardLookup.find(src);
        if (paper == null) {
            throw ScenarioException.invalid(path + ".cast", CardLookup.notFound(src).message());
        }
        final Card c = Card.fromPaperCard(paper, p);
        c.setGameTimestamp(ctx.game.getNextTimestamp());
        final String id = a.id() != null && !ctx.hasId(a.id()) ? a.id() : ctx.autoId(c.getName());
        ctx.register(id, c);
        p.getZone(from).add(c);
        ctx.createdByActions.put(id, p.getName() + "'s " + from.name().toLowerCase());
        return c;
    }

    // ---- which spell or ability of the card -------------------------------------------------------

    /** The card's spells (for "cast") or activated abilities (for "activate"), as Forge offers them. */
    public static List<SpellAbility> candidates(final Card host, final Player player, final boolean activate) {
        final List<SpellAbility> out = new ArrayList<>();
        if (activate) {
            for (final SpellAbility sa : host.getNonManaAbilities()) {
                if (sa.isActivatedAbility()) {
                    out.add(sa);
                }
            }
        } else {
            // like Card.getAllPossibleAbilities, but without dropping what cannot be paid right now
            // (Deadly Dispute with nothing to sacrifice is still castable here: its cost was paid earlier)
            final java.util.function.Consumer<SpellAbility> add = sa -> {
                if (sa.isSpell()) {
                    sa.setActivatingPlayer(player);
                    out.add(sa);
                    for (final SpellAbility alt : GameActionUtil.getAlternativeCosts(sa, player, false)) {
                        alt.setActivatingPlayer(player);
                        out.add(alt);
                    }
                }
            };
            host.getSpellAbilities().forEach(add);
            if (host.isModal() && host.hasState(CardStateName.Backside)) {
                host.getState(CardStateName.Backside).getSpellAbilities().forEach(add);
            }
            if (!host.isInPlay() && host.hasState(CardStateName.Secondary) && host.getCurrentStateName() == CardStateName.Original) {
                host.getState(CardStateName.Secondary).getSpellAbilities().forEach(add);
            }
        }
        return out;
    }

    static SpellAbility choose(final RunContext ctx, final Play a, final Card host, final Player player) {
        final String path = a.path();
        final List<SpellAbility> all = candidates(host, player, a.activate());
        if (all.isEmpty()) {
            throw ScenarioException.invalid(path, host.getName() + (a.activate() ? " has no activated abilities" : " cannot be cast"));
        }
        if (a.activate()) {
            if (a.abilityIndex() != null) {
                if (a.abilityIndex() > all.size()) {
                    throw ScenarioException.invalid(path + ".ability", host.getName() + " has " + all.size() + " activated abilities: " + list(all));
                }
                return all.get(a.abilityIndex() - 1);
            }
            List<SpellAbility> found = all;
            if (a.ability() != null) {
                final String want = Names.normalize(a.ability());
                found = all.stream().filter(sa -> Names.normalize(text(sa)).contains(want)).toList();
                if (found.isEmpty()) {
                    throw ScenarioException.invalid(path + ".ability", "no ability of " + host.getName() + " matches \"" + a.ability() + "\": " + list(all));
                }
            }
            if (found.size() > 1) {
                throw ScenarioException.needsInput(path + ".ability", "which ability of " + host.getName() + "? " + list(found));
            }
            return found.get(0);
        }

        List<SpellAbility> found = new ArrayList<>(all);
        if (a.face() != null) {
            final String f = Names.normalize(a.face());
            found = found.stream().filter(sa -> faceMatches(host, sa, f)).toList();
            if (found.isEmpty()) {
                throw ScenarioException.invalid(path + ".face", host.getName() + " has no face \"" + a.face() + "\": " + faces(host, all));
            }
        }
        if (a.alt() != null) {
            final String want = Names.normalize(a.alt());
            found = found.stream().filter(sa -> sa.getAlternativeCost() != null
                    && (Names.normalize(sa.getAlternativeCost().name()).contains(want) || Names.normalize(text(sa)).contains(want))).toList();
            if (found.isEmpty()) {
                throw ScenarioException.invalid(path + ".alt", host.getName() + " cannot be cast with \"" + a.alt() + "\": " + list(all));
            }
        } else {
            final List<SpellAbility> normal = found.stream().filter(sa -> sa.getAlternativeCost() == null).toList();
            if (!normal.isEmpty()) {
                found = normal;
            }
        }
        if (a.face() == null && found.size() > 1) {
            // MDFCs and adventurers: the front face unless asked otherwise; split cards: ask
            final List<SpellAbility> front = found.stream().filter(sa -> stateOf(sa) == CardStateName.Original).toList();
            if (!front.isEmpty()) {
                found = front;
            } else {
                throw ScenarioException.needsInput(path + ".face", "which half of " + host.getName() + "? " + faces(host, found));
            }
        }
        return found.get(0);
    }

    private static CardStateName stateOf(final SpellAbility sa) {
        return sa.getCardStateName() == null ? CardStateName.Original : sa.getCardStateName();
    }

    private static boolean faceMatches(final Card host, final SpellAbility sa, final String f) {
        final CardStateName st = stateOf(sa);
        return switch (f) {
            case "front" -> st == CardStateName.Original;
            case "back" -> st == CardStateName.Backside;
            case "adventure" -> sa.isAdventure();
            case "left" -> st == CardStateName.LeftSplit;
            case "right" -> st == CardStateName.RightSplit;
            default -> host.hasState(st) && Names.normalize(host.getState(st).getName()).equals(f);
        };
    }

    private static String faces(final Card host, final List<SpellAbility> sas) {
        final List<String> out = new ArrayList<>();
        for (final SpellAbility sa : sas) {
            final CardStateName st = stateOf(sa);
            final String name = host.hasState(st) ? host.getState(st).getName() : host.getName();
            if (!out.contains("\"" + name + "\"")) {
                out.add("\"" + name + "\"");
            }
        }
        return String.join(", ", out);
    }

    static String text(final SpellAbility sa) {
        final String d = sa.getDescription();
        return d == null || d.isBlank() ? sa.toString() : d;
    }

    private static String list(final List<SpellAbility> sas) {
        final List<String> out = new ArrayList<>();
        for (int i = 0; i < sas.size(); i++) {
            out.add((i + 1) + ") " + text(sas.get(i)));
        }
        return String.join("  ", out);
    }

    static String describeAbility(final RunContext ctx, final SpellAbility sa) {
        return ctx.describe(sa);
    }

    // ---- modes --------------------------------------------------------------------------------------

    static void chooseModes(final RunContext ctx, final Play a, final SpellAbility sa, final String what) {
        final String path = a.path() + ".modes";
        if (sa.getApi() != ApiType.Charm) {
            if (!a.modes().isEmpty()) {
                throw ScenarioException.invalid(path, what + " is not modal");
            }
            return;
        }
        final List<AbilitySub> choices = new ArrayList<>(sa.getAdditionalAbilityList("Choices"));
        for (int i = 0; i < choices.size(); i++) {
            choices.get(i).setSVar("CharmOrder", Integer.toString(i + 1));
        }
        if (sa.isEntwine()) {
            CharmEffect.chainAbilities(sa, choices);
            return;
        }
        final Card source = sa.getHostCard();
        final int num = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("CharmNum", "1"), sa);
        final int min = sa.hasParam("MinCharmNum") ? AbilityUtils.calculateAmount(source, sa.getParam("MinCharmNum"), sa) : num;
        final boolean canRepeat = sa.hasParam("CanRepeatModes");
        final StringBuilder menu = new StringBuilder();
        for (int i = 0; i < choices.size(); i++) {
            menu.append("  ").append(i + 1).append(") ").append(choices.get(i).getDescription().replace("CARDNAME", source.getName()));
        }
        final String howMany = min == num ? Integer.toString(num) : min + " to " + num;
        if (a.modes().isEmpty()) {
            throw ScenarioException.needsInput(path, what + ": choose " + howMany + " mode" + (num == 1 ? "" : "s") + ":" + menu);
        }
        final List<AbilitySub> chosen = new ArrayList<>();
        for (int i = 0; i < a.modes().size(); i++) {
            final String m = a.modes().get(i);
            AbilitySub pick = null;
            if (m.matches("\\d+")) {
                final int k = Integer.parseInt(m);
                if (k >= 1 && k <= choices.size()) {
                    pick = choices.get(k - 1);
                }
            } else {
                final String want = Names.normalize(m);
                final List<AbilitySub> hits = choices.stream().filter(c -> Names.normalize(c.getDescription()).contains(want)).toList();
                if (hits.size() > 1) {
                    throw ScenarioException.invalid(path + "[" + i + "]", "\"" + m + "\" matches several modes:" + menu);
                }
                pick = hits.isEmpty() ? null : hits.get(0);
            }
            if (pick == null) {
                throw ScenarioException.invalid(path + "[" + i + "]", "no mode \"" + m + "\":" + menu);
            }
            if (chosen.contains(pick) && !canRepeat) {
                throw ScenarioException.invalid(path + "[" + i + "]", "the same mode cannot be chosen twice");
            }
            chosen.add(pick);
        }
        if (chosen.size() < min || chosen.size() > num) {
            throw ScenarioException.invalid(path, what + ": choose " + howMany + " mode" + (num == 1 ? "" : "s") + " (got " + chosen.size() + ")");
        }
        CharmEffect.chainAbilities(sa, chosen);
    }

    // ---- targets ------------------------------------------------------------------------------------

    static void chooseTargets(final RunContext ctx, final Play a, final SpellAbility sa, final Player player,
                                      final String what) {
        final String path = a.path() + ".targets";
        final List<SpellAbility> targeting = new ArrayList<>();
        for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
            if (s.usesTargeting()) {
                targeting.add(s);
            }
        }
        List<List<String>> given = a.targets();
        if (targeting.isEmpty()) {
            if (given != null && given.stream().anyMatch(g -> !g.isEmpty())) {
                throw ScenarioException.invalid(path, what + " has no targets");
            }
            return;
        }
        if (given == null) {
            final List<String> needed = new ArrayList<>();
            for (final SpellAbility t : targeting) {
                if (t.getMinTargets() > 0) {
                    needed.add(targetPrompt(t));
                }
            }
            if (needed.isEmpty()) {
                return;
            }
            throw ScenarioException.needsInput(path, what + ": choose " + String.join("; then ", needed)
                    + " (use \"?\" for an unspecified target when it does not matter)");
        }
        if (given.size() == 1 && targeting.size() > 1) {
            final List<String> flat = given.get(0);
            if (flat.size() != targeting.size()) {
                throw ScenarioException.invalid(path, what + " targets " + targeting.size() + " times ("
                        + String.join("; ", targeting.stream().map(ActionPlayer::targetPrompt).toList())
                        + "): give one list per target, e.g. [[\"B\"], [\"bears1\"]]");
            }
            given = flat.stream().map(List::of).toList();
        }
        if (given.size() != targeting.size()) {
            throw ScenarioException.invalid(path, what + " targets " + targeting.size() + " time(s), got " + given.size() + " lists");
        }
        for (int i = 0; i < targeting.size(); i++) {
            final SpellAbility t = targeting.get(i);
            t.resetTargets();
            final List<String> group = given.get(i);
            for (int j = 0; j < group.size(); j++) {
                final String p = path + (given.size() > 1 ? "[" + i + "][" + j + "]" : "[" + j + "]");
                final GameObject obj = RefResolver.target(ctx, group.get(j), t, player, p, what);
                if (!t.canTarget(obj)) {
                    throw ScenarioException.invalid(p, what + " cannot target " + ctx.describe(obj) + " (" + targetPrompt(t) + ")");
                }
                t.getTargets().add(obj);
            }
            if (!t.isTargetNumberValid()) {
                throw ScenarioException.invalid(path, what + ": " + targetPrompt(t) + " needs between "
                        + t.getMinTargets() + " and " + t.getMaxTargets() + " target(s), got " + group.size());
            }
            if (t.isDividedAsYouChoose() && group.size() > 1) {
                throw ScenarioException.unsupported(path, what + ": dividing among several targets is not supported yet");
            }
            if (t.isDividedAsYouChoose() && group.size() == 1) {
                t.addDividedAllocation(t.getTargets().get(0), t.getTotalDividedValue());
            }
        }
    }

    public static String targetPrompt(final SpellAbility t) {
        final String d = t.getTargetRestrictions() == null ? null : t.getTargetRestrictions().getVTSelection();
        return d == null || d.isBlank() ? "a target" : d.replaceFirst("^Select ", "").toLowerCase();
    }
}
