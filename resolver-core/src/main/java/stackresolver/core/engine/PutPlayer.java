/*
 * PutPlayer.java: stack mode. Puts a spell or ability directly on the stack, as already cast.
 *
 * Who uses it: ActionPlayer.play hands every "put" action to PutPlayer.put (the main way to
 * build a stack in the app). Compared with board mode (ActionPlayer): nothing is cast "for
 * real", so nothing is paid and no "whenever you cast" or "becomes the target" trigger fires;
 * the user adds those triggers to the stack himself, as separate "put" actions.
 *
 * How it keeps triggers quiet: Forge's TriggerHandler can be told to ignore every event
 * (setSuppressAllTriggers); withoutTriggers() switches that on only around the calls that move
 * a card or add to the stack. A spell whose source is not on the board lives in Forge's "None"
 * zone (outside the game), so nothing on the board can see it.
 */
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

    /**
     * Puts the object described by a "put" action on top of the stack, then lets the run settle
     * (StepRunner.settle) so that triggers caused by the new object end up on the stack too.
     *
     * @throws ScenarioException if the card, ability, targets or costs are wrong or missing
     */
    public static void put(final RunContext ctx, final Play a) {
        final Game game = ctx.game;
        final String path = a.path();
        // The source card: an id from the scenario, or a new card made from the name, kept outside the game.
        final Card host = source(ctx, a);
        // Who controls the object: the "player" field, else whoever controls the source card.
        final Player player = a.player() != null ? ctx.players.get(a.player()) : host.getController();
        final SpellAbility toAdd;
        if (a.isTrigger()) {
            toAdd = trigger(ctx, a, host, player);
        } else {
            // Same choosing logic as board mode (face, alternative cost, activated ability number, ...).
            final SpellAbility base = ActionPlayer.choose(ctx, a, host, player);
            base.setActivatingPlayer(player);
            final String what = ctx.describe(base);
            // Kicker and X, exactly as in board mode; returns a copy of the spell ability we can change freely.
            final SpellAbility sa = ActionPlayer.kickerAndX(a, base, player, what);
            // Costs the effect depends on (Fling) must be named by the scenario; they are moved as if paid.
            paidObjects(ctx, a, sa, what);
            if (sa.isSpell()) {
                host.setSplitStateToPlayAbility(sa);
                // A spell on the stack is represented by its card moved to the Stack zone; that Card object is the one we return.
                final Card onStack = withoutTriggers(game, () -> game.getAction().moveToStack(host, sa));
                // Remember that this card started on the stack, so the result does not claim it came from a hand.
                sa.setHostCard(onStack);
                ctx.createdByActions.putIfAbsent(ctx.idOf(onStack), "stack");
            }
            ActionPlayer.chooseModes(ctx, a, sa, what);
            ActionPlayer.chooseTargets(ctx, a, sa, player, what);
            toAdd = sa;
        }

        final int before = game.getStack().size();
        // MagicStack.add puts the spell or ability on the stack. Unlike addAndUnfreeze (board mode) it
        // does not run cast triggers, which is what we want here.
        withoutTriggers(game, () -> {
            game.getStack().add(toAdd);
            return null;
        });
        final SpellAbilityStackInstance top = game.getStack().peek();
        // Forge refused it, usually because a chosen target is not legal.
        if (game.getStack().size() <= before || top == null) {
            throw ScenarioException.invalid(path, "Forge did not put " + ctx.describe(toAdd) + " on the stack (illegal targets?)");
        }
        if (a.id() != null) {
            ctx.actionStackObjects.put(a.id(), top.getSpellAbility());
        }
        // settle() has to ignore this instance later: it is the user's, not a trigger it should report as new.
        ctx.userStackObjects.add(top.getSpellAbility());
        // Look for triggers caused by anything that happened, and put them on the stack (see StepRunner.settle).
        ctx.seenStackInstances.add(top.getId());
        StepRunner.settle(ctx);
    }

    /** Runs an engine action with every trigger switched off (what it would trigger already happened). */
    // try/finally guarantees triggers are switched back on even if the action throws.
    private static <T> T withoutTriggers(final Game game, final java.util.function.Supplier<T> action) {
        game.getTriggerHandler().setSuppressAllTriggers(true);
        try {
            return action.get();
        } finally {
            game.getTriggerHandler().setSuppressAllTriggers(false);
        }
    }

    // ---- the source ---------------------------------------------------------------------------------

    /** The card the action is about: a scenario id, or a new card made from the name. */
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

    /** The text of a trigger as printed on the card ("Whenever you cast..."), with the card's name filled in. */
    private static String triggerText(final Trigger t, final Card host) {
        final String d = t.getParam("TriggerDescription");
        return (d == null ? t.toString() : d).replace("CARDNAME", host.getName());
    }

    /** Builds the triggered ability the action describes (a WrappedAbility ready to go on the stack). */
    private static SpellAbility trigger(final RunContext ctx, final Play a, final Card host, final Player player) {
        final String path = a.path() + ".trigger";
        // Triggers of the card, as listed in its script (T: lines); they differ from activated abilities.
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
        // "Execute" names the SVar (script line) holding the ability the trigger runs when it resolves.
        if (!t.hasParam("Execute")) {
            throw ScenarioException.unsupported(path, what + " has no effect of its own to put on the stack");
        }
        // AbilityFactory.getAbility builds a SpellAbility from the script line named by Execute, for this card.
        final SpellAbility sa = AbilityFactory.getAbility(host, t.getParam("Execute"));
        sa.setActivatingPlayer(player);
        // Remember which trigger it came from; some effects look at it.
        sa.setTrigger(t);
        if (t.isIntrinsic()) {
            sa.setIntrinsic(true);
        }
        // Triggers that need to know the event ("that creature") cannot be rebuilt here, so we say so rather than guess.
        if (usesTriggeringObjects(sa)) {
            throw ScenarioException.unsupported(path, what + " refers to what triggered it (\"that spell\", \"that creature\", ...);"
                    + " this is not supported yet in stack mode: build the board and cast the spell that triggers it");
        }
        ActionPlayer.chooseModes(ctx, a, sa, what);
        ActionPlayer.chooseTargets(ctx, a, sa, player, what);
        // How the ability reads on the stack.
        sa.setStackDescription(sa.toString());
        Player decider = null;
        // "you may" triggers: the trigger's controller is asked when it resolves.
        if (t.hasParam("OptionalDecider")) {
            sa.setOptionalTrigger(true);
            decider = player;
        }
        // WrappedAbility is how Forge holds a triggered ability on the stack: the trigger, its effect and who decides optional parts.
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
        // Cost parts are the pieces of a cost ("{T}", "Sacrifice a creature", mana, ...).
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
                // Forge remembers what was paid in lists kept on the ability: a copy of the card as it was before paying ("last-known information") ...
                sa.addCostToHashList(CardCopyService.getLKICopy(c), cpl.getHashForLKIList(), true);
                // Move the card to where paying the cost would have put it, with triggers off (they already happened).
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
                // ... and the card itself. Effects such as Fling read these lists.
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
