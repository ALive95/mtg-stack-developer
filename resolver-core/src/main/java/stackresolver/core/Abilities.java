package stackresolver.core;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import forge.card.CardStateName;
import forge.game.GameActionUtil;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartMana;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import stackresolver.core.engine.ActionPlayer;
import stackresolver.core.engine.CardLookup;
import stackresolver.core.engine.RunContext;
import stackresolver.core.engine.ScenarioLoader;
import stackresolver.core.scenario.ScenarioParser;

/**
 * Lists what a card can do, in scenario terms: the ways to cast it (faces, alternative costs,
 * kicker, X, modes, targets) and its activated abilities with their indices. Used by the CLI's
 * {@code abilities} command and, later, by the app's action editor.
 */
public final class Abilities {
    private Abilities() {
    }

    public static JsonObject describe(final String cardName) {
        final var paper = CardLookup.find(cardName);
        final JsonObject out = new JsonObject();
        if (paper == null) {
            out.addProperty("error", CardLookup.notFound(cardName).message());
            return out;
        }
        final String name = paper.getName();
        final String json = "{\"format\":\"stack-scenario/1\",\"players\":[{\"id\":\"A\",\"hand\":[{\"id\":\"inhand\",\"card\":"
                + Resolver.GSON.toJson(name) + "}],\"battlefield\":[{\"id\":\"inplay\",\"card\":" + Resolver.GSON.toJson(name)
                + "}]},{\"id\":\"B\"}],\"actions\":[]}";
        final RunContext ctx = new RunContext(ScenarioParser.parse(json));
        ScenarioLoader.load(ctx);
        final Player a = ctx.players.get("A");
        out.addProperty("name", name);
        final JsonArray cast = new JsonArray();
        final Card inHand = ctx.card("inhand");
        for (final SpellAbility sa : ActionPlayer.candidates(inHand, a, false)) {
            cast.add(describe(inHand, sa, true));
        }
        out.add("cast", cast);
        final JsonArray act = new JsonArray();
        final Card inPlay = ctx.card("inplay");
        if (inPlay != null && inPlay.isInZone(forge.game.zone.ZoneType.Battlefield)) {
            int i = 1;
            for (final SpellAbility sa : ActionPlayer.candidates(inPlay, a, true)) {
                final JsonObject o = describe(inPlay, sa, false);
                o.addProperty("ability", i++);
                act.add(o);
            }
        }
        out.add("activate", act);
        // triggered abilities, for {"put": ..., "trigger": n}
        final JsonArray trig = new JsonArray();
        int t = 1;
        for (final forge.game.trigger.Trigger tr : inHand.getTriggers()) {
            final JsonObject o = new JsonObject();
            o.addProperty("trigger", t++);
            final String d = tr.getParam("TriggerDescription");
            o.addProperty("text", clean(d == null ? tr.toString() : d, inHand));
            trig.add(o);
        }
        out.add("triggers", trig);
        return out;
    }

    static String clean(final String text, final Card host) {
        return text == null ? null : text.replace("CARDNAME", host.getName()).replace("\r", "").trim();
    }

    private static JsonObject describe(final Card host, final SpellAbility sa, final boolean spell) {
        final JsonObject o = new JsonObject();
        final CardStateName st = sa.getCardStateName() == null ? CardStateName.Original : sa.getCardStateName();
        if (spell) {
            o.addProperty("face", host.hasState(st) ? host.getState(st).getName() : host.getName());
            if (sa.getAlternativeCost() != null) {
                o.addProperty("alt", sa.getAlternativeCost().name());
            }
        }
        o.addProperty("text", clean(sa.getDescription(), host));
        o.addProperty("cost", sa.getPayCosts().toSimpleString());
        final CostPartMana mana = sa.getPayCosts().getCostMana();
        if (mana != null && mana.getAmountOfX() > 0) {
            o.addProperty("x", "required");
        }
        final List<String> extra = new ArrayList<>();
        for (final CostPart p : sa.getPayCosts().getCostParts()) {
            if (!(p instanceof CostPartMana)) {
                extra.add(p.toString());
            }
        }
        if (!extra.isEmpty()) {
            o.add("nonManaCosts", Resolver.GSON.toJsonTree(extra));
        }
        if (spell) {
            final List<String> optional = new ArrayList<>();
            for (final OptionalCostValue v : GameActionUtil.getOptionalCostValues(sa)) {
                optional.add(v.getType().name() + ": " + v.getCost().toSimpleString());
            }
            if (!optional.isEmpty()) {
                o.add("optionalCosts", Resolver.GSON.toJsonTree(optional));
            }
        }
        if (sa.getApi() == ApiType.Charm) {
            final JsonArray modes = new JsonArray();
            int i = 1;
            for (final AbilitySub m : sa.getAdditionalAbilityList("Choices")) {
                modes.add(i++ + ") " + clean(m.getDescription(), host));
            }
            o.add("modes", modes);
            o.addProperty("choose", sa.getParamOrDefault("CharmNum", "1"));
        }
        final JsonArray targets = new JsonArray();
        for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
            if (s.usesTargeting() && s.getTargetRestrictions() != null) {
                targets.add(s.getTargetRestrictions().getVTSelection());
            }
        }
        if (!targets.isEmpty()) {
            o.add("targets", targets);
        }
        return o;
    }
}
