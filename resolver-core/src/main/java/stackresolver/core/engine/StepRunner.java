/*
 * StepRunner.java: advances the game one step at a time: "settle" and "resolve the top object".
 *
 * Who uses it: ActionPlayer and PutPlayer call settle() after putting something on the stack;
 * Resolver.run calls resolveNext() for every resolve step, and canContinue() to know when the stack
 * is empty. The rules themselves are all Forge's: this class only calls Forge in the order a real
 * game does (docs/forge-api-notes.md section 4): resolve, check state-based actions, put waiting
 * triggers on the stack.
 */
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

    /**
     * What one resolution did.
     *
     * @param resolved               the stack entry that was on top
     * @param resolvedText           its description with scenario ids
     * @param fizzled                true if Forge reported it as countered on resolution (all targets illegal)
     * @param removedWithoutResolving other stack entries that left the stack during this step (countered by a spell)
     * @param eventsFrom             index of the first game event of this step in the EventRecorder
     * @param eventsTo               index after the last one
     */
    public record Step(SpellAbilityStackInstance resolved, String resolvedText, boolean fizzled,
                       List<String> removedWithoutResolving, int eventsFrom, int eventsTo) {
    }

    /**
     * What happens between two priority passes: state-based actions (CR 704), then triggers that are
     * waiting go on the stack (CR 603.3), then state-based actions again.
     */
    public static void settle(final RunContext ctx) {
        final Game game = ctx.game;
        // GameAction.checkStateEffects(true) applies state-based actions until nothing changes: lethal damage, 0 life, legend rule. The flag says the game is in normal play.
        game.getAction().checkStateEffects(true);
        // MagicStack.addAllTriggeredAbilitiesToStack moves triggers that fired and are waiting onto the stack: active player's first (APNAP), each player ordering theirs through the controller.
        game.getStack().addAllTriggeredAbilitiesToStack();
        // Putting a trigger on the stack can itself change the game (a token enters, a creature dies), so check again.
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
        // Iterating the stack gives the top first; seenStackInstances remembers what an earlier call already looked at.
        for (final SpellAbilityStackInstance si : ctx.game.getStack()) {
            if (ctx.seenStackInstances.add(si.getId())) {
                fresh.add(si);
            }
        }
        java.util.Collections.reverse(fresh); // in the order they were put on the stack
        for (final SpellAbilityStackInstance si : fresh) {
            final SpellAbility sa = si.getSpellAbility();
            // The user's own objects already have the targets the user chose; only engine-made ones are reviewed.
            if (ctx.userStackObjects.contains(sa) || !ctx.decisions.isEnabled()) {
                continue;
            }
            // A trigger can have sub-abilities with targets of their own; check each part.
            for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
                if (s.usesTargeting()) {
                    retarget(ctx, si, s);
                }
            }
        }
    }

    /**
     * Offers the user the targets the AI picked for a trigger or copy on the stack, when other legal
     * targets existed. A changed answer replaces the targets on the stack object.
     */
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
        // getAllCandidates lists everything the ability could legally target right now.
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
        // decide() asks the user (or applies the recorded answer, or the default) and returns the chosen values.
        final List<String> chosen = ctx.decisions.decide(player, kind, ctx.describe(si.getSourceCard()),
                "Choose the target" + (s.getMaxTargets() > 1 ? "s" : "") + " of " + what + " ("
                        + ActionPlayer.targetPrompt(s) + "): " + ctx.clean(si.getStackDescription()),
                opts, Math.max(1, s.getMinTargets()), Math.max(1, s.getMaxTargets()), false, dflt);
        if (chosen.equals(dflt)) {
            return;
        }
        final TargetChoices old = s.getTargets().clone();
        // SpellAbilityStackInstance.updateTarget tells Forge the stack entry's targets changed (the second argument is unused here).
        s.resetTargets();
        for (final String v : chosen) {
            for (final GameEntity c : candidates) {
                if (ctx.decisions.valueOf(c).equals(v)) {
                    s.getTargets().add(c);
                }
            }
        }
        // "Divided as you choose" damage: all of it goes to the single new target.
        if (s.isDividedAsYouChoose() && s.getTargets().size() == 1) {
            s.addDividedAllocation(s.getTargets().get(0), s.getTotalDividedValue());
        }
        s.getRootAbility().setStackDescription(s.getRootAbility().toString());
        si.updateTarget(old, new java.util.HashSet<>());
    }

    /**
     * Resolves the top object of the stack, then settles.
     *
     * @return what happened: used for the result's {@code steps} entry
     */
    public static Step resolveNext(final RunContext ctx) {
        final Game game = ctx.game;
        final SpellAbilityStackInstance top = game.getStack().peek();
        // A snapshot of the stack before: afterwards, anything missing apart from the top was countered or removed by some effect.
        final List<SpellAbilityStackInstance> before = new ArrayList<>();
        game.getStack().forEach(before::add);
        final String text = ctx.describe(top.getSpellAbility()) + ": " + ctx.clean(top.getStackDescription());
        // Position in the event list: everything after this index belongs to this step.
        final int from = ctx.events.size();
        // MagicStack.resolveStack: fizzle check, run the effects, move the card to its next zone, fire "resolved" events (see docs/forge-overview.md).
        game.getStack().resolveStack();
        settle(ctx);
        boolean fizzled = false;
        // GameEventSpellResolved carries hasFizzled(): true when the spell had targets and all of them became illegal.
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

    /** True while there is something to resolve and the game has not ended (a player at 0 life ends it). */
    public static boolean canContinue(final RunContext ctx) {
        return !ctx.game.getStack().isEmpty() && !ctx.game.isGameOver();
    }
}
