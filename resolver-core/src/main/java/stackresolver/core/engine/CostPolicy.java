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
        if (part.payCostFromSource() || part instanceof CostMill) {
            return false;
        }
        if (part instanceof CostDiscard d && ("Hand".equals(d.getType()) || "LastDrawn".equals(d.getType()))) {
            return false;
        }
        return part instanceof CostPartWithList || part instanceof CostRemoveAnyCounter;
    }

    /** Whether the effect refers to what was paid with this part ("Sacrificed$CardPower"). */
    static boolean effectUsesPaid(final SpellAbility sa, final CostPart part) {
        if (!(part instanceof CostPartWithList cpl)) {
            return false;
        }
        final List<String> keys = new ArrayList<>();
        if (cpl.getHashForLKIList() != null) {
            keys.add(cpl.getHashForLKIList());
        }
        if (cpl.getHashForCardList() != null) {
            keys.add(cpl.getHashForCardList());
        }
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
            it.remove();
            ctx.assumptions.add(what + ": additional cost \"" + part + "\" assumed paid before this stack,"
                    + " with something that left nothing behind");
        }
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

        public Decision(final Player payer, final SpellAbility sa, final Map<String, List<Card>> named) {
            super(payer, sa, false);
            this.named = named;
        }

        private PaymentDecision namedOr(final String kind, final CostPart part, final java.util.function.Supplier<PaymentDecision> dflt) {
            final List<Card> cards = part.payCostFromSource() ? null : named.get(kind);
            return cards == null ? dflt.get() : PaymentDecision.card(new CardCollection(cards));
        }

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
