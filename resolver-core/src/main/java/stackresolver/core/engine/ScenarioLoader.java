/*
 * ScenarioLoader.java: builds the Forge Game for a parsed scenario (the "board before the actions").
 *
 * Who uses it: Resolver.run calls ScenarioLoader.load(ctx) right after parsing. It creates the
 * game, the two players, puts every card in its zone with its state (tapped, counters, damage,
 * ...), and registers each card's scenario id in the RunContext. Afterwards ActionPlayer or
 * PutPlayer put things on the stack. Its Forge calls are the same ones Forge's own AI test
 * (AITest in forge-gui-desktop) uses to set up a position; see docs/forge-api-notes.md section 2.
 *
 * Problems with card names or counter types are collected and thrown together at the end
 * (as invalid_scenario), like the parser does for structure problems.
 */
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

    /**
     * Creates {@code ctx.game}, {@code ctx.players} and all cards.
     *
     * @throws ScenarioException (invalid_scenario) listing every unknown card, token or counter type
     */
    public static void load(final RunContext ctx) {
        final Scenario s = ctx.scenario;
        // Forge draws random numbers from one global generator (MyRandom); seeding it makes shuffles and
        // "random" effects repeat exactly, so the same scenario always gives the same result.
        MyRandom.setRandom(new Random(s.rngSeed()));

        final List<RegisteredPlayer> registered = new ArrayList<>();
        for (final PlayerSpec ps : s.players()) {
            // A RegisteredPlayer is "a player entering the match" with a deck (empty here: we place every
            // card by hand). setPlayer attaches the lobby player, whose controller will make the decisions.
            registered.add(new RegisteredPlayer(new Deck()).setPlayer(new ScenarioLobbyPlayer(ps.id(), ctx.decisions)));
        }
        // GameRules (Constructed) plus a Match form the context Forge's Game needs. The Game constructor
        // creates one in-game Player per RegisteredPlayer, in order.
        final GameRules rules = new GameRules(GameType.Constructed);
        final Game game = new Game(registered, rules, new Match(rules, registered, "stack-resolver"));
        // "Play" means the game has started (the other stages are mulligans etc.), so rules run normally.
        game.setAge(GameStage.Play);
        // Registers ctx.events (EventRecorder) as a listener on the game's event bus: every zone change, damage, etc. gets recorded for the result.
        game.subscribeToEvents(ctx.events);
        ctx.game = game;
        // The Forge players come back in the same order as the scenario's players.
        for (int i = 0; i < s.players().size(); i++) {
            ctx.players.put(s.players().get(i).id(), game.getPlayers().get(i));
        }

        final Player active = ctx.players.get(s.activePlayer());
        // devModeSet is Forge's "developer" shortcut to jump to a phase with a given active player without
        // playing the turn; the next call tells the phase handler the stack is empty so the players get priority there.
        game.getPhaseHandler().devModeSet(PhaseType.valueOf(s.phase()), active);
        game.getPhaseHandler().onStackResolved();

        final List<ScenarioException.Problem> problems = new ArrayList<>();
        // Attachments (Auras, Equipment) wait until all cards exist, because they may point at a card listed later.
        final List<Runnable> attachments = new ArrayList<>();
        for (final PlayerSpec ps : s.players()) {
            final Player p = ctx.players.get(ps.id());
            // The second argument is the source of the change (none here).
            p.setLife(ps.life(), null);
            for (final String zoneName : Scenario.ZONES) {
                final List<CardSpec> specs = ps.zones().get(zoneName);
                if (specs == null) {
                    if (zoneName.equals("library")) {
                        // No library given: 40 unknown cards, so draws and "look at the top" effects have something to take.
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
        // State-based actions now: e.g. a creature given more damage than its toughness is destroyed immediately, as in a real game.
        game.getAction().checkStateEffects(true);
    }

    /** The Forge zone for a scenario zone name, or null. */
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

    /**
     * Creates the card(s) of one zone entry and puts them in the zone. Problems are added to
     * {@code problems} instead of being thrown, so the caller can report all of them.
     */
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
            // Card.fromPaperCard builds a live Card for a printed card; CardFactory.getCard does the same for a token.
            final Card c = paper != null ? Card.fromPaperCard(paper, owner) : CardFactory.getCard(token, owner, game);
            c.setGameTimestamp(game.getNextTimestamp());
            final String id = spec.id() != null ? spec.id() : ctx.autoId(c.getName());
            ctx.register(id, c);
            if (zone == ZoneType.Battlefield) {
                // A transformable (double-faced) card enters on its front; this flips it to the back face.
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
                // addTempController: another player controls it (e.g. a stolen creature), with a timestamp for ordering effects.
                if (controller != owner) {
                    c.addTempController(controller, game.getNextTimestamp());
                }
                // Adding to the battlefield zone directly (not "putting it onto the battlefield") means no enter-the-battlefield triggers fire: it was already there.
                controller.getZone(ZoneType.Battlefield).add(c);
                c.setSickness(spec.summoningSick());
                c.setTapped(spec.tapped());
                if (spec.damage() > 0) {
                    c.setDamage(spec.damage());
                }
                setCounters(c, spec, problems);
                if (spec.attachedTo() != null) {
                    final String target = spec.attachedTo();
                    // Done after every card exists, so the host can be any card or player of the scenario.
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

    /** Sets the counters of a card; a planeswalker with no loyalty given starts at its printed loyalty. */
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

    /**
     * Maps the counter name written in a scenario ("+1/+1", "P1P1", "p1p1", "-1/-1", "loyalty",
     * "oil", ...) to Forge's counter type, or null if Forge has no such counter.
     */
    static CounterType counterType(final String name) {
        final String n = name.trim();
        // Names.normalize drops the signs and slashes, so "+1/+1" and "-1/-1" both become "11"; the leading "-" tells them apart.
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
        // Forge's named counters (oil, charge, ...) are looked up by their upper-case name; unknown ones give null.
        return CounterType.getType(n.toUpperCase(Locale.ROOT));
    }
}
