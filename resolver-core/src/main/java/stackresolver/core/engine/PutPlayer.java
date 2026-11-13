package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.card.Card;
import forge.game.card.CardCopyService;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartWithList;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.trigger.Trigger;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;
import stackresolver.core.scenario.Scenario.Play;
import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.util.Names;

/**
 * Stack mode: puts a spell, an activated ability or a triggered ability straight on the stack, as
 * it is now. Everything there was already cast or activated: costs are paid, no "whenever you cast"
 * or "becomes the target" triggers fire (if they happened, they are on the stack too, put there by
 * the user), and the source does not have to be on the board. A source that is not on the board
 * is kept outside the game, so it is not part of the board and cannot be affected by anything.
 */
public final class PutPlayer {
    private PutPlayer() {
    }

    public static void put(final RunContext ctx, final Play a) {
        final Game game = ctx.game;
        final String path = a.path();
        final Card host = source(ctx, a);
        final Player player = a.player() != null ? ctx.players.get(a.player()) : host.getController();
        final SpellAbility toAdd;
        if (a.isTrigger()) {
            toAdd = trigger(ctx, a, host, player);
        } else {
            final SpellAbility base = ActionPlayer.choose(ctx, a, host, player);
            base.setActivatingPlayer(player);
            final String what = ctx.describe(base);
            final SpellAbility sa = ActionPlayer.kickerAndX(a, base, player, what);
            paidObjects(ctx, a, sa, what);
            if (sa.isSpell()) {
                host.setSplitStateToPlayAbility(sa);
                final Card onStack = withoutTriggers(game, () -> game.getAction().moveToStack(host, sa));
                sa.setHostCard(onStack);
                ctx.createdByActions.putIfAbsent(ctx.idOf(onStack), "stack");
            }
            ActionPlayer.chooseModes(ctx, a, sa, what);
            ActionPlayer.chooseTargets(ctx, a, sa, player, what);
            toAdd = sa;
        }

        final int before = game.getStack().size();
        withoutTriggers(game, () -> {
            game.getStack().add(toAdd);
            return null;
        });
        final SpellAbilityStackInstance top = game.getStack().peek();
        if (game.getStack().size() <= before || top == null) {
            throw ScenarioException.invalid(path, "Forge did not put " + ctx.describe(toAdd) + " on the stack (illegal targets?)");
        }
        if (a.id() != null) {
            ctx.actionStackObjects.put(a.id(), top.getSpellAbility());
        }
        ctx.userStackObjects.add(top.getSpellAbility());
        ctx.seenStackInstances.add(top.getId());
        StepRunner.settle(ctx);
    }

    /** Runs an engine action with every trigger switched off (what it would trigger already happened). */
    private static <T> T withoutTriggers(final Game game, final java.util.function.Supplier<T> action) {
        game.getTriggerHandler().setSuppressAllTriggers(true);
        try {
            return action.get();
        } finally {
            game.getTriggerHandler().setSuppressAllTriggers(false);
        }
    }

    // ---- the source ---------------------------------------------------------------------------------

    private static Card source(final RunContext ctx, final Play a) {
        final String src = a.source();
        if (ctx.hasId(src)) {
            final Card c = ctx.card(src);
            if (c == null) {
                throw ScenarioException.invalid(a.path() + ".put", "\"" + src + "\" is no longer in the game");
            }
            if (!a.activate() && !a.isTrigger() && (c.isInZone(ZoneType.Battlefield) || c.isInZone(ZoneType.Stack))) {
                throw ScenarioException.invalid(a.path() + ".put", src + " is on the " + c.getZone().getZoneType().name().toLowerCase()
                        + "; a spell put on the stack must come from a hand, graveyard, exile or library, or be named");
            }
            return c;
        }
        if (a.player() == null) {
            throw ScenarioException.invalid(a.path() + ".player", "whose is " + src + "?");
        }
        final Player p = ctx.players.get(a.player());
        final var paper = CardLookup.find(src);
        if (paper == null) {
            throw ScenarioException.invalid(a.path() + ".put", CardLookup.notFound(src).message());
        }
        final Card c = Card.fromPaperCard(paper, p);
        c.setGameTimestamp(ctx.game.getNextTimestamp());
        final String id = a.id() != null && !ctx.hasId(a.id()) ? a.id() : ctx.autoId(c.getName());
        ctx.register(id, c);
        // outside the game: not part of the board, so nothing on the board can see or affect it; a spell cast
        // with a cost that only works from a graveyard (flashback, escape, ...) starts in the graveyard instead
        p.getZone(castFromGraveyard(a) ? ZoneType.Graveyard : ZoneType.None).add(c);
        return c;
    }

    /** Alternative costs that cast a spell from its owner's graveyard. */
    public static final java.util.Set<String> GRAVEYARD_ALT_COSTS = java.util.Set.of("flashback", "escape", "disturb", "harmonize");

    private static boolean castFromGraveyard(final Play a) {
        return !a.activate() && !a.isTrigger() && a.alt() != null && GRAVEYARD_ALT_COSTS.contains(Names.normalize(a.alt()));
    }

    // ---- triggered abilities --------------------------------------------------------------------------

    private static String triggerText(final Trigger t, final Card host) {
        final String d = t.getParam("TriggerDescription");
        return (d == null ? t.toString() : d).replace("CARDNAME", host.getName());
    }

    private static SpellAbility trigger(final RunContext ctx, final Play a, final Card host, final Player player) {
        final String path = a.path() + ".trigger";
        final List<Trigger> all = new ArrayList<>(host.getTriggers());
        if (all.isEmpty()) {
            throw ScenarioException.invalid(path, host.getName() + " has no triggered abilities");
        }
        final StringBuilder menu = new StringBuilder();
        for (int i = 0; i < all.size(); i++) {
            menu.append("  ").append(i + 1).append(") ").append(triggerText(all.get(i), host));
        }
        Trigger t;
        if (a.triggerIndex() != null) {
            if (a.triggerIndex() > all.size()) {
                throw ScenarioException.invalid(path, host.getName() + " has " + all.size() + " triggered abilities:" + menu);
            }
            t = all.get(a.triggerIndex() - 1);
        } else {
            final String want = Names.normalize(a.trigger());
            final List<Trigger> found = all.stream().filter(x -> Names.normalize(triggerText(x, host)).contains(want)).toList();
            if (found.isEmpty()) {
                throw ScenarioException.invalid(path, "no triggered ability of " + host.getName() + " matches \"" + a.trigger() + "\":" + menu);
            }
            if (found.size() > 1) {
                throw ScenarioException.needsInput(path, "which triggered ability of " + host.getName() + "?" + menu);
            }
            t = found.get(0);
        }
        final String what = "trigger of " + ctx.describe(host);
        if (!t.hasParam("Execute")) {
            throw ScenarioException.unsupported(path, what + " has no effect of its own to put on the stack");
        }
        final SpellAbility sa = AbilityFactory.getAbility(host, t.getParam("Execute"));
        sa.setActivatingPlayer(player);
        sa.setTrigger(t);
        if (t.isIntrinsic()) {
            sa.setIntrinsic(true);
        }
        if (usesTriggeringObjects(sa)) {
            throw ScenarioException.unsupported(path, what + " refers to what triggered it (\"that spell\", \"that creature\", ...);"
                    + " this is not supported yet in stack mode: build the board and cast the spell that triggers it");
        }
        ActionPlayer.chooseModes(ctx, a, sa, what);
        ActionPlayer.chooseTargets(ctx, a, sa, player, what);
        sa.setStackDescription(sa.toString());
        Player decider = null;
        if (t.hasParam("OptionalDecider")) {
            sa.setOptionalTrigger(true);
            decider = player;
        }
        return new WrappedAbility(t, sa, decider);
    }

    /** Whether the ability's script refers to the event that triggered it (TriggeredCard, TriggeredSpellAbility, ...). */
    public static boolean usesTriggeringObjects(final SpellAbility sa) {
        for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
            for (final String v : s.getMapParams().values()) {
                if (v != null && v.contains("Triggered")) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- costs that the effect looks at ------------------------------------------------------------------

    /**
     * Costs are already paid. When the effect uses what was paid (Fling: the sacrificed creature's
     * power), the action must name it: it is recorded as paid, and moved to where paying put it
     * (with no triggers: if paying triggered something, that is on the stack too).
     */
    private static void paidObjects(final RunContext ctx, final Play a, final SpellAbility sa, final String what) {
        final String path = a.path();
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (!CostPolicy.involvesChoice(part)) {
                continue;
            }
            final String kind = CostPolicy.kindOf(part);
            if (kind == null || !a.costs().containsKey(kind)) {
                if (CostPolicy.effectUsesPaid(sa, part)) {
                    throw ScenarioException.needsInput(path + ".costs" + (kind == null ? "" : "." + kind),
                            what + ": the effect depends on what was paid for \"" + part + "\"; name it"
                                    + (kind == null ? " (this kind of cost cannot be named yet)" : " in costs." + kind));
                }
                continue;
            }
            final CostPartWithList cpl = (CostPartWithList) part;
            final List<String> refs = a.costs().get(kind);
            for (int i = 0; i < refs.size(); i++) {
                final Object o = RefResolver.resolve(ctx, refs.get(i), path + ".costs." + kind + "[" + i + "]");
                if (!(o instanceof Card c)) {
                    throw ScenarioException.invalid(path + ".costs." + kind + "[" + i + "]", "expected a card");
                }
                sa.addCostToHashList(CardCopyService.getLKICopy(c), cpl.getHashForLKIList(), true);
                withoutTriggers(ctx.game, () -> {
                    switch (kind) {
                        case "sacrifice", "discard" -> ctx.game.getAction().moveToGraveyard(c, null, (Map) null);
                        case "exile" -> ctx.game.getAction().exile(c, null, null);
                        case "return" -> ctx.game.getAction().moveToHand(c, null);
                        case "tap" -> c.setTapped(true);
                        default -> {
                        }
                    }
                    return null;
                });
                sa.addCostToHashList(c, cpl.getHashForCardList(), true);
            }
        }
        for (final String k : a.costs().keySet()) {
            final boolean has = sa.getPayCosts().getCostParts().stream().anyMatch(p -> k.equals(CostPolicy.kindOf(p)));
            if (!has) {
                throw ScenarioException.invalid(path + ".costs." + k, what + " has no \"" + k + "\" cost");
            }
        }
    }
}
