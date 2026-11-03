package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;

import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.util.Names;

/**
 * Turns the references used in actions into game objects:
 * <ul>
 * <li>{@code "B"} — a player id</li>
 * <li>{@code "bears1"} — an instance id; a card name works too when only one card has it</li>
 * <li>{@code "@a1"} — the spell or ability that action {@code a1} put on the stack</li>
 * <li>{@code "stack:1"} — the stack object at that position, top = 1</li>
 * <li>{@code "stack:pyro1"} — the topmost stack object whose source is that card (e.g. a trigger)</li>
 * <li>{@code "?"}, {@code "?player"}, {@code "?creature"}, ... — an unspecified target, for when it
 * does not matter: the opponent, or a blank placeholder permanent</li>
 * </ul>
 * A spell card used as a target means the spell on the stack.
 */
public final class RefResolver {
    private RefResolver() {
    }

    /** A player, a card or a stack object (spell or ability). */
    public static Object resolve(final RunContext ctx, final String ref, final String path) {
        final String r = ref.trim();
        if (ctx.players.containsKey(r)) {
            return ctx.players.get(r);
        }
        if (r.startsWith("@")) {
            final SpellAbility sa = ctx.actionStackObjects.get(r.substring(1));
            if (sa == null) {
                throw ScenarioException.invalid(path, "\"" + r + "\": that action did not put anything on the stack");
            }
            final SpellAbilityStackInstance si = instanceOf(ctx, sa);
            if (si == null) {
                throw ScenarioException.invalid(path, "\"" + r + "\" (" + ctx.describe(sa) + ") is no longer on the stack");
            }
            return si.getSpellAbility();
        }
        if (r.startsWith("stack:")) {
            return stackObject(ctx, r.substring("stack:".length()), path);
        }
        if (ctx.hasId(r)) {
            final Card c = ctx.card(r);
            if (c == null) {
                throw ScenarioException.invalid(path, "\"" + r + "\" is no longer in the game");
            }
            return c;
        }
        final List<Card> named = ctx.cardsNamed(r);
        if (named.size() == 1) {
            return named.get(0);
        }
        if (named.size() > 1) {
            throw ScenarioException.invalid(path, "several cards are named \"" + r + "\"; use an id: "
                    + String.join(", ", named.stream().map(ctx::idOf).toList()));
        }
        final List<String> known = new ArrayList<>(ctx.ids().keySet());
        known.addAll(ctx.players.keySet());
        throw ScenarioException.invalid(path, "\"" + r + "\" is not a player, an id or a card in the game" + Names.didYouMean(r, known));
    }

    private static SpellAbilityStackInstance instanceOf(final RunContext ctx, final SpellAbility sa) {
        for (final SpellAbilityStackInstance si : ctx.game.getStack()) {
            if (si.getSpellAbility() == sa || si.getSpellAbility().getId() == sa.getId()) {
                return si;
            }
        }
        return null;
    }

    private static SpellAbility stackObject(final RunContext ctx, final String what, final String path) {
        final List<SpellAbilityStackInstance> stack = new ArrayList<>();
        ctx.game.getStack().forEach(stack::add); // top first
        if (what.matches("\\d+")) {
            final int pos = Integer.parseInt(what);
            if (pos < 1 || pos > stack.size()) {
                throw ScenarioException.invalid(path, "the stack has " + stack.size() + " object(s); no position " + pos);
            }
            return stack.get(pos - 1).getSpellAbility();
        }
        // by id first: a source outside the game (stack mode) cannot be looked up as a card
        final Integer forgeId = ctx.ids().get(what);
        final int id;
        if (forgeId != null) {
            id = forgeId;
        } else {
            final Object src = resolve(ctx, what, path);
            if (!(src instanceof Card c)) {
                throw ScenarioException.invalid(path, "\"stack:" + what + "\" must name a card (the source of a stack object)");
            }
            id = c.getId();
        }
        for (final SpellAbilityStackInstance si : stack) {
            if (si.getSourceCard() != null && si.getSourceCard().getId() == id) {
                return si.getSpellAbility();
            }
        }
        throw ScenarioException.invalid(path, "nothing on the stack comes from \"" + what + "\"");
    }

    /** A target for {@code tsa}; creates a placeholder for {@code ?} references when needed. */
    public static GameObject target(final RunContext ctx, final String ref, final SpellAbility tsa, final Player caster,
                                    final String path, final String what) {
        final String r = ref.trim();
        if (r.startsWith("?")) {
            return generic(ctx, r.substring(1).trim().toLowerCase(), tsa, caster, path, what);
        }
        final Object o = resolve(ctx, r, path);
        if (o instanceof Card c && c.isInZone(ZoneType.Stack)) {
            final SpellAbility spell = ctx.game.getStack().getSpellMatchingHost(c);
            if (spell != null) {
                return spell;
            }
        }
        return (GameObject) o;
    }

    private static GameObject generic(final RunContext ctx, final String kind, final SpellAbility tsa, final Player caster,
                                      final String path, final String what) {
        final Player opp = ctx.opponentOf(caster);
        if (kind.isEmpty() || kind.equals("player") || kind.equals("opponent")) {
            for (final Player p : List.of(opp, caster)) {
                if (tsa.canTarget(p)) {
                    ctx.assumptions.add(what + ": target not specified, " + p.getName() + " chosen as the unspecified player");
                    return p;
                }
            }
            if (!kind.isEmpty()) {
                throw ScenarioException.invalid(path, what + " cannot target a player");
            }
        }
        final List<String> kinds = kind.isEmpty() || kind.equals("permanent") ? SyntheticCards.PERMANENT_KINDS : List.of(kind);
        if (!kinds.stream().allMatch(SyntheticCards::hasPlaceholderKind)) {
            throw ScenarioException.invalid(path, "unknown generic target \"?" + kind + "\" (use ?, ?player, ?creature, ?artifact,"
                    + " ?enchantment, ?land, ?planeswalker or ?permanent)");
        }
        for (final String k : kinds) {
            for (final Player controller : List.of(opp, caster)) {
                final Card c = SyntheticCards.placeholder(k, controller, ctx.game);
                controller.getZone(ZoneType.Battlefield).add(c);
                c.setSickness(false);
                ctx.game.getAction().checkStaticAbilities();
                if (tsa.canTarget(c)) {
                    ctx.register(ctx.autoId(c.getName()), c);
                    ctx.assumptions.add(what + ": target not specified, an unspecified " + k + " controlled by "
                            + controller.getName() + " [" + ctx.idOf(c) + "] stands in for it");
                    return c;
                }
                controller.getZone(ZoneType.Battlefield).remove(c);
            }
        }
        throw ScenarioException.needsInput(path, what + ": no unspecified target fits (" + ActionPlayer.targetPrompt(tsa) + "); name the target");
    }
}
