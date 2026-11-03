package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;

import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.spellability.TargetChoices;
import forge.game.event.GameEvent;
import forge.game.event.GameEventSpellResolved;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;

/**
 * Moves the game forward: "settle" (state-based actions, then waiting triggers go on the stack, as
 * happens before a player gets priority) and "resolve the top object".
 */
public final class StepRunner {
    private StepRunner() {
    }

    /** What one resolution did. */
    public record Step(SpellAbilityStackInstance resolved, String resolvedText, boolean fizzled,
                       List<String> removedWithoutResolving, int eventsFrom, int eventsTo) {
    }

    public static void settle(final RunContext ctx) {
        final Game game = ctx.game;
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        game.getAction().checkStateEffects(true);
        noteNewStackObjects(ctx);
    }

    /**
     * Triggers and copies are put on the stack by the engine, and when they target, the AI picked
     * the targets. Each such pick with an alternative becomes a decision like any other (answered,
     * asked, or left to the AI); a different answer re-targets the object on the stack.
     */
    private static void noteNewStackObjects(final RunContext ctx) {
        final List<SpellAbilityStackInstance> fresh = new ArrayList<>();
        for (final SpellAbilityStackInstance si : ctx.game.getStack()) {
            if (ctx.seenStackInstances.add(si.getId())) {
                fresh.add(si);
            }
        }
        java.util.Collections.reverse(fresh); // in the order they were put on the stack
        for (final SpellAbilityStackInstance si : fresh) {
            final SpellAbility sa = si.getSpellAbility();
            if (ctx.userStackObjects.contains(sa) || !ctx.decisions.isEnabled()) {
                continue;
            }
            for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
                if (s.usesTargeting()) {
                    retarget(ctx, si, s);
                }
            }
        }
    }

    private static void retarget(final RunContext ctx, final SpellAbilityStackInstance si, final SpellAbility s) {
        final List<GameObject> current = new ArrayList<>();
        s.getTargets().forEach(current::add);
        if (current.isEmpty() || s.getTargetRestrictions() == null) {
            return;
        }
        final String player = s.getActivatingPlayer() == null ? null : s.getActivatingPlayer().getName();
        final String kind = "targets of " + (si.isTrigger() ? "a trigger" : "a copy");
        final String what = ctx.describe(si.getSpellAbility());
        final boolean spellTargets = current.stream().anyMatch(o -> o instanceof SpellAbility);
        final List<GameEntity> candidates = spellTargets ? List.of() : s.getTargetRestrictions().getAllCandidates(s);
        if (spellTargets) {
            // targets on the stack (a copied counterspell): not asked yet, listed as the AI's choice
            ctx.decisions.add(new DecisionLog.Decision(player, kind, ctx.describe(si.getSourceCard()),
                    ctx.clean(si.getStackDescription()), String.join(", ", current.stream().map(ctx::describe).toList())));
            return;
        }
        if (candidates.size() <= current.size()) {
            return; // no alternative
        }
        final List<DecisionLog.Option> opts = new ArrayList<>();
        for (final GameEntity c : candidates) {
            opts.add(new DecisionLog.Option(ctx.decisions.valueOf(c), ctx.describe(c)));
        }
        final List<String> dflt = current.stream().map(ctx.decisions::valueOf).toList();
        final List<String> chosen = ctx.decisions.decide(player, kind, ctx.describe(si.getSourceCard()),
                "Choose the target" + (s.getMaxTargets() > 1 ? "s" : "") + " of " + what + " ("
                        + ActionPlayer.targetPrompt(s) + "): " + ctx.clean(si.getStackDescription()),
                opts, Math.max(1, s.getMinTargets()), Math.max(1, s.getMaxTargets()), false, dflt);
        if (chosen.equals(dflt)) {
            return;
        }
        final TargetChoices old = s.getTargets().clone();
        s.resetTargets();
        for (final String v : chosen) {
            for (final GameEntity c : candidates) {
                if (ctx.decisions.valueOf(c).equals(v)) {
                    s.getTargets().add(c);
                }
            }
        }
        if (s.isDividedAsYouChoose() && s.getTargets().size() == 1) {
            s.addDividedAllocation(s.getTargets().get(0), s.getTotalDividedValue());
        }
        s.getRootAbility().setStackDescription(s.getRootAbility().toString());
        si.updateTarget(old, new java.util.HashSet<>());
    }

    /** Resolves the top object, then settles. */
    public static Step resolveNext(final RunContext ctx) {
        final Game game = ctx.game;
        final SpellAbilityStackInstance top = game.getStack().peek();
        final List<SpellAbilityStackInstance> before = new ArrayList<>();
        game.getStack().forEach(before::add);
        final String text = ctx.describe(top.getSpellAbility()) + ": " + ctx.clean(top.getStackDescription());
        final int from = ctx.events.size();
        game.getStack().resolveStack();
        settle(ctx);
        boolean fizzled = false;
        for (final GameEvent e : ctx.events.since(from)) {
            if (e instanceof GameEventSpellResolved r && r.hasFizzled()) {
                fizzled = true;
            }
        }
        final List<String> removed = new ArrayList<>();
        for (final SpellAbilityStackInstance si : before) {
            if (si == top) {
                continue;
            }
            boolean still = false;
            for (final SpellAbilityStackInstance now : game.getStack()) {
                still |= now.getId() == si.getId();
            }
            if (!still) {
                removed.add(ctx.describe(si.getSpellAbility()));
            }
        }
        return new Step(top, text, fizzled, removed, from, ctx.events.size());
    }

    public static boolean canContinue(final RunContext ctx) {
        return !ctx.game.getStack().isEmpty() && !ctx.game.isGameOver();
    }
}
