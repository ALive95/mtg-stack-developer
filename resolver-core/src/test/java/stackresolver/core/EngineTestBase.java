package stackresolver.core;

import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.testng.annotations.BeforeClass;

import com.google.common.eventbus.Subscribe;

import forge.StaticData;
import forge.ai.LobbyPlayerAi;
import forge.ai.PlayerControllerAi;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameLogEntry;
import forge.game.GameObject;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.event.GameEvent;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;

/**
 * Shared plumbing for the Phase 1 engine tests: a two-player game (A active, in main phase 1),
 * cards put straight into zones, casts through the AI controller's real cast path, and a
 * "resolve everything" loop. This is throw-away scaffolding: Phase 3/4 replace it with
 * ScenarioLoader, ActionPlayer and StepRunner.
 */
public abstract class EngineTestBase {

    @BeforeClass
    public void loadForge() {
        ForgeBootstrap.initializeFromSystemProperty(true);
    }

    /** Records every non-redraw game event, in order. */
    public static final class EventLog {
        public final List<GameEvent> events = new ArrayList<>();

        @Subscribe
        public void on(final GameEvent e) {
            if (!e.isRedrawHint()) {
                events.add(e);
            }
        }

        public List<String> names() {
            final List<String> out = new ArrayList<>();
            for (final GameEvent e : events) {
                out.add(e.getClass().getSimpleName().replace("GameEvent", "") + " " + e);
            }
            return out;
        }
    }

    protected Game game;
    protected Player a;
    protected Player b;
    protected EventLog events;

    protected void newGame() {
        final List<RegisteredPlayer> players = new ArrayList<>();
        players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("A", null)));
        players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("B", null)));
        final GameRules rules = new GameRules(GameType.Constructed);
        game = new Game(players, rules, new Match(rules, players, "stack-resolver"));
        game.setAge(GameStage.Play);
        a = game.getPlayers().get(0);
        b = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, a);
        game.getPhaseHandler().onStackResolved();
        events = new EventLog();
        game.subscribeToEvents(events);
    }

    protected Card put(final String name, final Player owner, final ZoneType zone) {
        PaperCard pc = StaticData.instance().getCommonCards().getCard(name);
        if (pc == null) {
            StaticData.instance().attemptToLoadCard(name);
            pc = StaticData.instance().getCommonCards().getCard(name);
        }
        assertNotNull(pc, "card not found: " + name);
        final Card c = Card.fromPaperCard(pc, owner);
        // a fresh timestamp, or static abilities of cards added together can collide
        c.setGameTimestamp(game.getNextTimestamp());
        owner.getZone(zone).add(c);
        if (zone == ZoneType.Battlefield) {
            c.setSickness(false);
        }
        return c;
    }

    /** Casts a spell through the AI controller's real cast path, with the given single target. */
    protected void cast(final Player caster, final Card spellCard, final GameObject target) {
        final SpellAbility sa = spellCard.getFirstSpellAbility();
        sa.setActivatingPlayer(caster);
        final boolean ok = ((PlayerControllerAi) caster.getController()).playWithRollback(sa, chosen -> {
            chosen.resetTargets();
            chosen.getTargets().add(target);
        });
        assertTrue(ok, "could not cast " + spellCard.getName());
        settle();
    }

    protected SpellAbility onStack(final Card card) {
        final SpellAbility sa = game.getStack().getSpellMatchingHost(game.getCardState(card));
        assertNotNull(sa, card.getName() + " should be on the stack");
        return sa;
    }

    /** State-based actions, then put waiting triggers on the stack (what happens before priority). */
    protected void settle() {
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
    }

    /** Both players pass until the stack is empty, one object at a time. */
    protected void resolveAll() {
        int guard = 0;
        while (!game.getStack().isEmpty() && guard++ < 50) {
            game.getStack().resolveStack();
            settle();
        }
        assertTrue(game.getStack().isEmpty(), "stack did not empty");
    }

    protected List<String> stackTopFirst() {
        final List<String> out = new ArrayList<>();
        for (final SpellAbilityStackInstance si : game.getStack()) {
            out.add(si.getSourceCard().getName() + ": " + si.getStackDescription());
        }
        return out;
    }

    protected static List<String> names(final Player p, final ZoneType zone) {
        final List<String> out = new ArrayList<>();
        for (final Card c : p.getCardsIn(zone)) {
            out.add(c.getName() + (c.isCreature() ? " " + c.getNetPower() + "/" + c.getNetToughness() : ""));
        }
        out.sort(null);
        return out;
    }

    protected List<String> gameLog() {
        final List<GameLogEntry> entries = new ArrayList<>(game.getGameLog().getLogEntries(null));
        Collections.reverse(entries); // GameLog keeps the newest entry first
        final List<String> out = new ArrayList<>();
        for (final GameLogEntry e : entries) {
            out.add(e.type() + ": " + e.message());
        }
        return out;
    }

    protected void print(final String title) {
        System.out.println("---- " + title);
        System.out.println("Game log:");
        gameLog().forEach(s -> System.out.println("  " + s));
        System.out.println("Events:");
        events.names().forEach(s -> System.out.println("  " + s));
    }
}
