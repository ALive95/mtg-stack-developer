package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;

import forge.game.Game;
import forge.game.GameObject;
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
     * Triggers and copies are put on the stack by the engine; when they target, the AI chose the
     * targets. Those choices are listed with the other AI decisions.
     */
    private static void noteNewStackObjects(final RunContext ctx) {
        for (final SpellAbilityStackInstance si : ctx.game.getStack()) {
            if (!ctx.seenStackInstances.add(si.getId())) {
                continue;
            }
            final SpellAbility sa = si.getSpellAbility();
            if (ctx.userStackObjects.contains(sa)) {
                continue;
            }
            final List<String> targets = new ArrayList<>();
            for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
                if (s.usesTargeting()) {
                    for (final GameObject o : s.getTargets()) {
                        targets.add(ctx.describe(o));
                    }
                }
            }
            if (!targets.isEmpty()) {
                ctx.decisions.add(new DecisionLog.Decision(sa.getActivatingPlayer() == null ? null : sa.getActivatingPlayer().getName(),
                        "targets of " + (sa.isTrigger() ? "a trigger" : "a copy"), ctx.describe(si.getSourceCard()),
                        ctx.clean(si.getStackDescription()), String.join(", ", targets)));
            }
        }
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
