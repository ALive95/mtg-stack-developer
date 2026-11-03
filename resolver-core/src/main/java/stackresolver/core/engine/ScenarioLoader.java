package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import com.google.common.collect.HashMultiset;
import com.google.common.collect.Multiset;

import forge.card.CardStateName;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.card.CardFactory;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.item.PaperToken;
import forge.util.MyRandom;
import stackresolver.core.scenario.Scenario;
import stackresolver.core.scenario.Scenario.CardSpec;
import stackresolver.core.scenario.Scenario.PlayerSpec;
import stackresolver.core.scenario.ScenarioException;
import stackresolver.core.util.Names;

/**
 * Builds the Forge game described by a scenario: players, life, phase, and every zone with its
 * cards and their state. Unnamed cards get readable ids ("mountain2"); a missing library becomes
 * {@value PlayerSpec#DEFAULT_LIBRARY_SIZE} unknown cards. Requires {@code ForgeBootstrap} first.
 */
public final class ScenarioLoader {
    private ScenarioLoader() {
    }

    public static void load(final RunContext ctx) {
        final Scenario s = ctx.scenario;
        MyRandom.setRandom(new Random(s.rngSeed()));

        final List<RegisteredPlayer> registered = new ArrayList<>();
        for (final PlayerSpec ps : s.players()) {
            registered.add(new RegisteredPlayer(new Deck()).setPlayer(new ScenarioLobbyPlayer(ps.id(), ctx.decisions)));
        }
        final GameRules rules = new GameRules(GameType.Constructed);
        final Game game = new Game(registered, rules, new Match(rules, registered, "stack-resolver"));
        game.setAge(GameStage.Play);
        game.subscribeToEvents(ctx.events);
        ctx.game = game;
        for (int i = 0; i < s.players().size(); i++) {
            ctx.players.put(s.players().get(i).id(), game.getPlayers().get(i));
        }

        final Player active = ctx.players.get(s.activePlayer());
        game.getPhaseHandler().devModeSet(PhaseType.valueOf(s.phase()), active);
        game.getPhaseHandler().onStackResolved();

        final List<ScenarioException.Problem> problems = new ArrayList<>();
        final List<Runnable> attachments = new ArrayList<>();
        for (final PlayerSpec ps : s.players()) {
            final Player p = ctx.players.get(ps.id());
            p.setLife(ps.life(), null);
            for (final String zoneName : Scenario.ZONES) {
                final List<CardSpec> specs = ps.zones().get(zoneName);
                if (specs == null) {
                    if (zoneName.equals("library")) {
                        for (int i = 0; i < PlayerSpec.DEFAULT_LIBRARY_SIZE; i++) {
                            p.getZone(ZoneType.Library).add(SyntheticCards.unknown(p, game));
                        }
                    }
                    continue;
                }
                final ZoneType zone = zoneType(zoneName);
                for (final CardSpec spec : specs) {
                    addCards(ctx, p, zone, spec, problems, attachments);
                }
            }
        }
        if (problems.isEmpty()) {
            attachments.forEach(Runnable::run);
        }
        if (!problems.isEmpty()) {
            throw new ScenarioException(stackresolver.core.scenario.Status.INVALID_SCENARIO, problems);
        }
        game.getAction().checkStateEffects(true);
    }

    static ZoneType zoneType(final String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "battlefield" -> ZoneType.Battlefield;
            case "hand" -> ZoneType.Hand;
            case "graveyard" -> ZoneType.Graveyard;
            case "exile" -> ZoneType.Exile;
            case "library" -> ZoneType.Library;
            default -> null;
        };
    }

    private static void addCards(final RunContext ctx, final Player owner, final ZoneType zone, final CardSpec spec,
                                 final List<ScenarioException.Problem> problems, final List<Runnable> attachments) {
        final Game game = ctx.game;
        if (spec.unknown() > 0) {
            for (int i = 0; i < spec.unknown(); i++) {
                owner.getZone(zone).add(SyntheticCards.unknown(owner, game));
            }
            return;
        }
        PaperCard paper = null;
        PaperToken token = null;
        if (spec.card() != null) {
            paper = CardLookup.find(spec.card());
            if (paper == null) {
                problems.add(new ScenarioException.Problem(spec.path() + (spec.path().endsWith("]") ? "" : ""),
                        CardLookup.notFound(spec.card()).message()));
                return;
            }
        } else {
            token = CardLookup.token(spec.token());
            if (token == null) {
                final List<String> sug = CardLookup.tokenSuggestions(spec.token());
                problems.add(new ScenarioException.Problem(spec.path() + ".token", "no token script \"" + spec.token() + "\""
                        + (sug.isEmpty() ? "" : " (did you mean " + String.join(" or ", sug) + "?)")));
                return;
            }
        }
        final Player controller = spec.controller() == null ? owner : ctx.players.get(spec.controller());
        for (int i = 0; i < spec.count(); i++) {
            final Card c = paper != null ? Card.fromPaperCard(paper, owner) : CardFactory.getCard(token, owner, game);
            c.setGameTimestamp(game.getNextTimestamp());
            final String id = spec.id() != null ? spec.id() : ctx.autoId(c.getName());
            ctx.register(id, c);
            if (zone == ZoneType.Battlefield) {
                if (spec.transformed()) {
                    if (!c.isTransformable()) {
                        problems.add(new ScenarioException.Problem(spec.path() + ".transformed", c.getName() + " does not transform"));
                    } else {
                        c.changeCardState("Transform", null, null);
                    }
                }
                if (spec.faceDown()) {
                    c.turnFaceDown(true);
                }
                if (controller != owner) {
                    c.addTempController(controller, game.getNextTimestamp());
                }
                controller.getZone(ZoneType.Battlefield).add(c);
                c.setSickness(spec.summoningSick());
                c.setTapped(spec.tapped());
                if (spec.damage() > 0) {
                    c.setDamage(spec.damage());
                }
                setCounters(c, spec, problems);
                if (spec.attachedTo() != null) {
                    final String target = spec.attachedTo();
                    attachments.add(() -> {
                        final GameEntity host = ctx.players.containsKey(target) ? ctx.players.get(target) : ctx.card(target);
                        if (host == null) {
                            throw ScenarioException.invalid(spec.path() + ".attachedTo", "no card or player \"" + target + "\"");
                        }
                        c.attachToEntity(host, null);
                    });
                }
            } else {
                owner.getZone(zone).add(c);
            }
        }
    }

    private static void setCounters(final Card c, final CardSpec spec, final List<ScenarioException.Problem> problems) {
        final Multiset<CounterType> counters = HashMultiset.create();
        boolean loyaltyGiven = false;
        for (final Map.Entry<String, Integer> e : spec.counters().entrySet()) {
            final CounterType t = counterType(e.getKey());
            if (t == null) {
                problems.add(new ScenarioException.Problem(spec.path() + ".counters." + e.getKey(), "unknown counter type"));
                continue;
            }
            loyaltyGiven |= t.is(CounterEnumType.LOYALTY);
            counters.add(t, e.getValue());
        }
        if (!loyaltyGiven && c.isPlaneswalker() && c.getBaseLoyalty() != null && !c.getBaseLoyalty().isEmpty()) {
            try {
                counters.add(CounterEnumType.LOYALTY, Integer.parseInt(c.getBaseLoyalty()));
            } catch (final NumberFormatException ignored) {
                // "X" loyalty: leave it to the scenario
            }
        }
        if (!counters.isEmpty()) {
            c.setCounters(counters);
        }
    }

    /** "+1/+1", "P1P1", "p1p1", "-1/-1", "loyalty", "oil", ... */
    static CounterType counterType(final String name) {
        final String n = name.trim();
        switch (Names.normalize(n).replace(" ", "")) {
            case "11":
                return n.startsWith("-") ? CounterEnumType.M1M1 : CounterEnumType.P1P1;
            case "p1p1":
                return CounterEnumType.P1P1;
            case "m1m1":
                return CounterEnumType.M1M1;
            case "loyalty":
                return CounterEnumType.LOYALTY;
            default:
                break;
        }
        for (final CounterEnumType t : CounterEnumType.values()) {
            if (t.name().equalsIgnoreCase(n) || t.getName().equalsIgnoreCase(n)) {
                return t;
            }
        }
        return CounterType.getType(n.toUpperCase(Locale.ROOT));
    }
}
