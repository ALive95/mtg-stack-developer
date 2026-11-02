package stackresolver.core;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import forge.StaticData;
import forge.ai.LobbyPlayerAi;
import forge.ai.PlayerControllerAi;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameLogEntry;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;

/**
 * Phase 1 proof of concept (plan.md, section 7).
 * <p>
 * A controls Young Pyromancer and casts Lightning Bolt targeting B. Pyromancer's trigger goes on the
 * stack on its own. B responds with Counterspell targeting Bolt. Expected stack, top first:
 * Counterspell, Pyromancer trigger, Lightning Bolt. Expected result: Bolt countered, A gets a 1/1
 * red Elemental token, B stays at 20, both instants in their owners' graveyards.
 * <p>
 * This deliberately uses Forge's own AI controller and plain engine calls: the point is to learn
 * how little glue the real engine needs, not to build the final API yet.
 */
public class PyromancerBoltCounterspellTest {

    @BeforeClass
    public void loadForge() {
        final long t0 = System.nanoTime();
        ForgeBootstrap.initializeFromSystemProperty(true);
        System.out.printf("Forge static data loaded in %d ms%n", (System.nanoTime() - t0) / 1_000_000);
    }

    /** Everything one run produces that we want to compare between runs. */
    record Outcome(List<String> stackTopFirst, int lifeA, int lifeB, List<String> battlefieldA,
                   List<String> graveyardA, List<String> graveyardB, List<String> log) {
    }

    private static Card card(final String name, final Player owner, final ZoneType zone) {
        PaperCard pc = StaticData.instance().getCommonCards().getCard(name);
        if (pc == null) {
            StaticData.instance().attemptToLoadCard(name);
            pc = StaticData.instance().getCommonCards().getCard(name);
        }
        assertNotNull(pc, "card not found: " + name);
        final Card c = Card.fromPaperCard(pc, owner);
        // a fresh timestamp, or static abilities of cards added together can collide
        c.setGameTimestamp(owner.getGame().getNextTimestamp());
        owner.getZone(zone).add(c);
        return c;
    }

    private static Game newTwoPlayerGame() {
        final List<RegisteredPlayer> players = new ArrayList<>();
        players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("A", null)));
        players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("B", null)));
        final GameRules rules = new GameRules(GameType.Constructed);
        final Match match = new Match(rules, players, "stack-resolver");
        final Game game = new Game(players, rules, match);
        game.setAge(GameStage.Play);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(0));
        game.getPhaseHandler().onStackResolved();
        return game;
    }

    /** Casts a spell through the AI controller's real cast path, with the given target. */
    private static void cast(final Player caster, final Card spellCard, final Object target) {
        final SpellAbility sa = spellCard.getFirstSpellAbility();
        sa.setActivatingPlayer(caster);
        final boolean ok = ((PlayerControllerAi) caster.getController()).playWithRollback(sa, chosen -> {
            chosen.resetTargets();
            chosen.getTargets().add((forge.game.GameObject) target);
        });
        assertTrue(ok, "could not cast " + spellCard.getName());
    }

    /** After a cast or a resolution: state-based actions, then put waiting triggers on the stack. */
    private static void settle(final Game game) {
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
    }

    private static List<String> stackTopFirst(final Game game) {
        final List<String> out = new ArrayList<>();
        for (final SpellAbilityStackInstance si : game.getStack()) {
            out.add(si.getSourceCard().getName() + ": " + si.getStackDescription());
        }
        return out;
    }

    private static List<String> names(final Player p, final ZoneType zone) {
        final List<String> out = new ArrayList<>();
        for (final Card c : p.getCardsIn(zone)) {
            out.add(c.getName() + (c.isCreature() ? " " + c.getNetPower() + "/" + c.getNetToughness() : ""));
        }
        out.sort(null);
        return out;
    }

    private static Outcome runScenario() {
        final Game game = newTwoPlayerGame();
        final Player a = game.getPlayers().get(0);
        final Player b = game.getPlayers().get(1);

        final Card pyromancer = card("Young Pyromancer", a, ZoneType.Battlefield);
        pyromancer.setSickness(false);
        card("Mountain", a, ZoneType.Battlefield);
        final Card bolt = card("Lightning Bolt", a, ZoneType.Hand);
        card("Island", b, ZoneType.Battlefield);
        card("Island", b, ZoneType.Battlefield);
        final Card counterspell = card("Counterspell", b, ZoneType.Hand);
        game.getAction().checkStateEffects(true);

        // 1. A casts Lightning Bolt targeting B; Young Pyromancer triggers.
        cast(a, bolt, b);
        settle(game);

        // 2. B responds: Counterspell targeting Lightning Bolt on the stack.
        final SpellAbility boltOnStack = game.getStack().getSpellMatchingHost(game.getCardState(bolt));
        assertNotNull(boltOnStack, "Lightning Bolt should be on the stack");
        cast(b, counterspell, boltOnStack);
        settle(game);

        final List<String> stack = stackTopFirst(game);

        // 3. Everyone passes: resolve one object at a time until the stack is empty.
        int guard = 0;
        while (!game.getStack().isEmpty() && guard++ < 20) {
            game.getStack().resolveStack();
            settle(game);
        }

        final List<String> log = new ArrayList<>();
        final List<GameLogEntry> entries = new ArrayList<>(game.getGameLog().getLogEntries(null));
        java.util.Collections.reverse(entries); // GameLog keeps the newest entry first
        for (final GameLogEntry e : entries) {
            log.add(e.type() + ": " + e.message());
        }

        return new Outcome(stack, a.getLife(), b.getLife(), names(a, ZoneType.Battlefield),
                names(a, ZoneType.Graveyard), names(b, ZoneType.Graveyard), log);
    }

    @Test
    public void boltIsCounteredAndPyromancerStillMakesAToken() {
        final Outcome o = runScenario();
        System.out.println("Stack before resolving (top first):");
        o.stackTopFirst().forEach(s -> System.out.println("  " + s));
        System.out.println("Game log:");
        o.log().forEach(s -> System.out.println("  " + s));
        System.out.println("A battlefield: " + o.battlefieldA());

        assertEquals(o.stackTopFirst().size(), 3, "stack: " + o.stackTopFirst());
        assertTrue(o.stackTopFirst().get(0).startsWith("Counterspell"), "top: " + o.stackTopFirst());
        assertTrue(o.stackTopFirst().get(1).startsWith("Young Pyromancer"), "middle: " + o.stackTopFirst());
        assertTrue(o.stackTopFirst().get(2).startsWith("Lightning Bolt"), "bottom: " + o.stackTopFirst());

        assertEquals(o.lifeB(), 20, "Bolt was countered");
        assertEquals(o.lifeA(), 20);
        assertTrue(o.battlefieldA().stream().anyMatch(s -> s.startsWith("Elemental") && s.endsWith("1/1")),
                "A should have a 1/1 Elemental token: " + o.battlefieldA());
        assertEquals(o.graveyardA(), List.of("Lightning Bolt"));
        assertEquals(o.graveyardB(), List.of("Counterspell"));
    }

    @Test
    public void twentyRunsGiveIdenticalResults() {
        final Outcome first = runScenario();
        for (int i = 1; i < 20; i++) {
            assertEquals(runScenario(), first, "run " + i + " differs");
        }
    }
}
