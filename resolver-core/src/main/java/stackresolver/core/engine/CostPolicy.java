/*
 * CostPolicy.java: decides what "paying for a spell" means in a scenario.
 *
 * Who uses it: ActionPlayer (board mode) calls apply() to rewrite the cost before payment and
 * uses Decision to pay it; PutPlayer (stack mode) uses kindOf, involvesChoice and effectUsesPaid to
 * decide which cost parts the scenario must name.
 *
 * Why: the app describes a stack, not how it was paid for. Mana is therefore never paid. Costs
 * that pick objects ("sacrifice a creature") are only really paid if the scenario names the
 * objects (so their triggers, such as a death trigger, happen); otherwise they are dropped and
 * listed as an assumption. All the cost types below are Forge classes (forge.game.cost.*): a Cost
 * is a list of CostPart objects, one per piece of the printed cost.
 */
package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import forge.ai.AiCostDecision;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.cost.Cost;
import forge.game.cost.CostDiscard;
import forge.game.cost.CostExile;
import forge.game.cost.CostMill;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartWithList;
import forge.game.cost.CostRemoveAnyCounter;
import forge.game.cost.CostReturn;
import forge.game.cost.CostSacrifice;
import forge.game.cost.CostTapType;
import forge.game.cost.PaymentDecision;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import stackresolver.core.scenario.ScenarioException;

/**
 * How a spell or ability is paid for in a scenario.
 * <ul>
 * <li>Mana is never paid: the scenario describes the stack, not the mana.</li>
 * <li>Costs that involve no choice are paid normally: sacrificing or tapping the source itself,
 * paying life, removing counters from the source.</li>
 * <li>Costs that choose among objects (sacrifice "a creature", discard "a card") were paid before
 * the described stack: by default they are dropped, with nothing left behind, and the run notes the
 * assumption. They are paid for real only when the action names the objects ({@code costs}).</li>
 * <li>If the effect uses the paid object (Fling: "the sacrificed creature's power") the object must
 * be named: the run stops with {@code needs_input}.</li>
 * </ul>
 */
public final class CostPolicy {
    private CostPolicy() {
    }

    /** Scenario name of a cost kind the user can fill, or {@code null}. */
    static String kindOf(final CostPart part) {
        if (part instanceof CostSacrifice) {
            return "sacrifice";
        }
        if (part instanceof CostDiscard) {
            return "discard";
        }
        if (part instanceof CostExile) {
            return "exile";
        }
        if (part instanceof CostTapType) {
            return "tap";
        }
        if (part instanceof CostReturn) {
            return "return";
        }
        return null;
    }

    /** Whether paying this part means choosing among objects (as opposed to a fixed payment). */
    static boolean involvesChoice(final CostPart part) {
        // payCostFromSource: "sacrifice this", "tap this", ... name the source itself, so there is nothing to choose. Mill takes cards from the library top: no choice either.
        if (part.payCostFromSource() || part instanceof CostMill) {
            return false;
        }
        // "Discard your hand" and "discard the card you just drew" are fixed, not a choice.
        if (part instanceof CostDiscard d && ("Hand".equals(d.getType()) || "LastDrawn".equals(d.getType()))) {
            return false;
        }
        // CostPartWithList is the base of all costs that move or mark a list of cards (sacrifice, discard, exile, tap, return).
        return part instanceof CostPartWithList || part instanceof CostRemoveAnyCounter;
    }

    /**
     * Whether the effect refers to what was paid with this part ("Sacrificed$CardPower"). Forge
     * scripts read paid objects through a name stored on the cost part; if that name occurs in the
     * ability's script text, the effect depends on the paid object.
     */
    static boolean effectUsesPaid(final SpellAbility sa, final CostPart part) {
        if (!(part instanceof CostPartWithList cpl)) {
            return false;
        }
        // The two lists Forge keeps on the ability for this cost part: card copies as they were (last-known information) and the cards themselves.
        final List<String> keys = new ArrayList<>();
        if (cpl.getHashForLKIList() != null) {
            keys.add(cpl.getHashForLKIList());
        }
        if (cpl.getHashForCardList() != null) {
            keys.add(cpl.getHashForCardList());
        }
        // All parameters of the ability and its sub-abilities, plus the card's named script variables (SVars), are searched.
        final List<String> texts = new ArrayList<>();
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            texts.addAll(a.getMapParams().values());
        }
        if (sa.getHostCard() != null) {
            texts.addAll(sa.getHostCard().getSVars().values());
        }
        for (final String t : texts) {
            for (final String k : keys) {
                if (t != null && t.contains(k)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The cost the action actually pays: no mana, and only the choice parts the action names.
     *
     * @param named cost kind → objects named in the action
     * @param path  JSON path of the action, for errors
     */
    public static Cost apply(final SpellAbility sa, final Map<String, List<String>> named, final RunContext ctx,
                             final String path) {
        // copyWithNoMana: a copy of the cost without its mana part; the card's own cost is left untouched.
        final Cost cost = sa.getPayCosts().copyWithNoMana();
        final String what = ctx.describe(sa);
        final List<String> usedKinds = new ArrayList<>();
        for (final Iterator<CostPart> it = cost.getCostParts().iterator(); it.hasNext(); ) {
            final CostPart part = it.next();
            if (!involvesChoice(part)) {
                continue;
            }
            final String kind = kindOf(part);
            if (kind != null && named.containsKey(kind)) {
                usedKinds.add(kind);
                continue;
            }
            if (effectUsesPaid(sa, part)) {
                throw ScenarioException.needsInput(path + ".costs" + (kind == null ? "" : "." + kind),
                        what + ": the effect depends on what was paid for \"" + part.toString()
                                + "\"; name it" + (kind == null ? " (this kind of cost cannot be named yet)" : " in costs." + kind));
            }
            // Drop the part from the copy: nothing is paid for it and nothing happens.
            it.remove();
            ctx.assumptions.add(what + ": additional cost \"" + part + "\" assumed paid before this stack,"
                    + " with something that left nothing behind");
        }
        // A named cost kind that the card does not have (e.g. "discard" on a card with no discard cost) is a mistake.
        for (final String k : named.keySet()) {
            if (!usedKinds.contains(k)) {
                throw ScenarioException.invalid(path + ".costs." + k, what + " has no \"" + k + "\" cost to pay");
            }
        }
        return cost;
    }

    /**
     * Pays the remaining cost parts: the named objects for choice parts, and the AI's usual
     * (forced) choices for the rest, such as the source itself.
     */
    public static final class Decision extends AiCostDecision {
        private final Map<String, List<Card>> named;

        /**
         * @param payer the player paying
         * @param sa    the spell or ability being paid for
         * @param named cost kind → cards the scenario named for it
         */
        public Decision(final Player payer, final SpellAbility sa, final Map<String, List<Card>> named) {
            // Third argument false: not a "test payment" (the costs really are paid).
            super(payer, sa, false);
            this.named = named;
        }

        /** The named cards for this kind, as a decision for Forge; or the AI's own choice when nothing was named or the part is the source itself. */
        private PaymentDecision namedOr(final String kind, final CostPart part, final java.util.function.Supplier<PaymentDecision> dflt) {
            final List<Card> cards = part.payCostFromSource() ? null : named.get(kind);
            return cards == null ? dflt.get() : PaymentDecision.card(new CardCollection(cards));
        }

        // Forge calls the matching visit method for each kind of cost part (the "visitor" pattern). Only the choice kinds are overridden here.
        @Override
        public PaymentDecision visit(final CostSacrifice cost) {
            return namedOr("sacrifice", cost, () -> super.visit(cost));
        }

        @Override
        public PaymentDecision visit(final CostDiscard cost) {
            return namedOr("discard", cost, () -> super.visit(cost));
        }

        @Override
        public PaymentDecision visit(final CostExile cost) {
            return namedOr("exile", cost, () -> super.visit(cost));
        }

        @Override
        public PaymentDecision visit(final CostTapType cost) {
            return namedOr("tap", cost, () -> super.visit(cost));
        }

        @Override
        public PaymentDecision visit(final CostReturn cost) {
            return namedOr("return", cost, () -> super.visit(cost));
        }
    }
}
