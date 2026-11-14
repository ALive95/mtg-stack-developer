/*
 * Abilities.java: "what can this card do?" in scenario terms, as JSON.
 *
 * Who uses it: resolver-cli's "abilities" command (Main). CardCatalog does the same job for the
 * app with typed objects instead of JSON, and reuses ActionPlayer.candidates, the method that
 * lists a card's spells and abilities. The method works by building a tiny real game with the
 * card in A's hand and on A's battlefield, and then asking Forge what it offers.
 */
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

    /**
     * Describes a card: {@code name}, {@code cast} (ways to cast it from a hand), {@code activate}
     * (activated abilities, numbered as the scenario's {@code ability} field expects), {@code triggers}.
     *
     * @param cardName any spelling the lookup accepts
     * @return an object with an {@code error} field if the card does not exist
     */
    public static JsonObject describe(final String cardName) {
        final var paper = CardLookup.find(cardName);
        final JsonObject out = new JsonObject();
        if (paper == null) {
            out.addProperty("error", CardLookup.notFound(cardName).message());
            return out;
        }
        final String name = paper.getName();
        // A throw-away scenario: player A with one copy of the card in hand and one on the battlefield (so both casting and activating can be inspected), player B with nothing.
        final String json = "{\"format\":\"stack-scenario/1\",\"players\":[{\"id\":\"A\",\"hand\":[{\"id\":\"inhand\",\"card\":"
                + Resolver.GSON.toJson(name) + "}],\"battlefield\":[{\"id\":\"inplay\",\"card\":" + Resolver.GSON.toJson(name)
                + "}]},{\"id\":\"B\"}],\"actions\":[]}";
        final RunContext ctx = new RunContext(ScenarioParser.parse(json));
        // Builds the Forge game for that scenario (ScenarioLoader), just as a real run would.
        ScenarioLoader.load(ctx);
        final Player a = ctx.players.get("A");
        out.addProperty("name", name);
        final JsonArray cast = new JsonArray();
        // "cast": spells and alternative costs Forge offers for the copy in hand.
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
        // Card.getTriggers lists the triggered abilities written in the card's script (T: lines).
        for (final forge.game.trigger.Trigger tr : inHand.getTriggers()) {
            final JsonObject o = new JsonObject();
            o.addProperty("trigger", t++);
            // The trigger's printed text ("Whenever ..."), if the script has one.
            final String d = tr.getParam("TriggerDescription");
            o.addProperty("text", clean(d == null ? tr.toString() : d, inHand));
            trig.add(o);
        }
        out.add("triggers", trig);
        return out;
    }

    /** The ability text with the card's name filled in for the "CARDNAME" placeholder Forge scripts use. */
    static String clean(final String text, final Card host) {
        return text == null ? null : text.replace("CARDNAME", host.getName()).replace("\r", "").trim();
    }

    /** One spell or ability as JSON: text, cost, X, optional costs, modes, targets. */
    private static JsonObject describe(final Card host, final SpellAbility sa, final boolean spell) {
        final JsonObject o = new JsonObject();
        // Which face of the card this spell belongs to (front, back, adventure half, split half).
        final CardStateName st = sa.getCardStateName() == null ? CardStateName.Original : sa.getCardStateName();
        if (spell) {
            o.addProperty("face", host.hasState(st) ? host.getState(st).getName() : host.getName());
            if (sa.getAlternativeCost() != null) {
                o.addProperty("alt", sa.getAlternativeCost().name());
            }
        }
        o.addProperty("text", clean(sa.getDescription(), host));
        // The cost as Forge prints it ("{1}{R}", "{T}, Sacrifice ~").
        o.addProperty("cost", sa.getPayCosts().toSimpleString());
        // CostPartMana is the mana part of a cost; X in it means the scenario must give "x".
        final CostPartMana mana = sa.getPayCosts().getCostMana();
        if (mana != null && mana.getAmountOfX() > 0) {
            o.addProperty("x", "required");
        }
        // Every cost part that is not mana ("sacrifice a creature", "pay 2 life"): these are the ones a scenario can name in "costs".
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
            // Optional additional costs: kicker, buyback, entwine, ... (GameActionUtil is Forge's helper for them).
            for (final OptionalCostValue v : GameActionUtil.getOptionalCostValues(sa)) {
                optional.add(v.getType().name() + ": " + v.getCost().toSimpleString());
            }
            if (!optional.isEmpty()) {
                o.add("optionalCosts", Resolver.GSON.toJsonTree(optional));
            }
        }
        // A Charm is a modal spell ("choose one"): its modes are kept as "Choices" sub-abilities.
        if (sa.getApi() == ApiType.Charm) {
            final JsonArray modes = new JsonArray();
            int i = 1;
            for (final AbilitySub m : sa.getAdditionalAbilityList("Choices")) {
                modes.add(i++ + ") " + clean(m.getDescription(), host));
            }
            o.add("modes", modes);
            o.addProperty("choose", sa.getParamOrDefault("CharmNum", "1"));
        }
        // Each part of the spell that targets, with Forge's wording of what it can target ("any target").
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
