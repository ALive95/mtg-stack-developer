package stackresolver.core;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.List;

import org.testng.annotations.Test;

import forge.game.card.Card;
import forge.game.event.GameEventSpellResolved;
import forge.game.zone.ZoneType;

/** The two remaining Phase 1 scenarios: a target becoming illegal, and a trigger caused by resolution. */
public class FizzleAndDeathTriggerTest extends EngineTestBase {

    /**
     * A casts Lightning Bolt targeting B's Grizzly Bears; B responds with Unsummon on the Bears.
     * Unsummon resolves first, Bolt's only target is gone, so Bolt is countered on resolution
     * ("fizzles", CR 608.2b) and nobody takes damage.
     */
    @Test
    public void boltFizzlesWhenItsTargetIsBounced() {
        newGame();
        put("Mountain", a, ZoneType.Battlefield);
        final Card bolt = put("Lightning Bolt", a, ZoneType.Hand);
        put("Island", b, ZoneType.Battlefield);
        final Card bears = put("Grizzly Bears", b, ZoneType.Battlefield);
        final Card unsummon = put("Unsummon", b, ZoneType.Hand);
        game.getAction().checkStateEffects(true);

        cast(a, bolt, bears);
        cast(b, unsummon, bears);
        assertEquals(stackTopFirst().size(), 2);
        resolveAll();
        print("Bolt fizzles after Unsummon");

        assertEquals(names(b, ZoneType.Hand), List.of("Grizzly Bears 2/2"));
        assertEquals(names(b, ZoneType.Battlefield), List.of("Island"));
        assertEquals(names(a, ZoneType.Graveyard), List.of("Lightning Bolt"));
        assertEquals(names(b, ZoneType.Graveyard), List.of("Unsummon"));
        assertEquals(a.getLife(), 20);
        assertEquals(b.getLife(), 20);

        // The engine tells us *how* Bolt left the stack: resolved with hasFizzled = true.
        final List<GameEventSpellResolved> resolved = events.events.stream()
                .filter(GameEventSpellResolved.class::isInstance).map(GameEventSpellResolved.class::cast).toList();
        assertEquals(resolved.size(), 2);
        assertFalse(resolved.get(0).hasFizzled(), "Unsummon resolves normally");
        assertTrue(resolved.get(1).hasFizzled(), "Bolt fizzles");
    }

    /**
     * A casts Lightning Bolt targeting B's Doomed Traveler. Bolt resolves, the Traveler dies as a
     * state-based action, its death trigger goes on the stack and resolves: B gets a 1/1 flying Spirit.
     */
    @Test
    public void deathTriggerGoesOnTheStackAfterResolution() {
        newGame();
        put("Mountain", a, ZoneType.Battlefield);
        final Card bolt = put("Lightning Bolt", a, ZoneType.Hand);
        final Card traveler = put("Doomed Traveler", b, ZoneType.Battlefield);
        game.getAction().checkStateEffects(true);

        cast(a, bolt, traveler);
        assertEquals(stackTopFirst().size(), 1);

        game.getStack().resolveStack();        // Bolt resolves: 3 damage to the Traveler
        settle();                              // SBA: it dies; its trigger goes on the stack
        final List<String> afterBolt = stackTopFirst();
        System.out.println("Stack after Bolt resolved: " + afterBolt);
        assertEquals(afterBolt.size(), 1);
        assertTrue(afterBolt.get(0).startsWith("Doomed Traveler"), afterBolt.toString());

        resolveAll();
        print("Doomed Traveler dies to Bolt");

        assertEquals(names(b, ZoneType.Graveyard), List.of("Doomed Traveler 1/1"));
        assertEquals(names(b, ZoneType.Battlefield), List.of("Spirit Token 1/1"));
        final Card spirit = b.getCardsIn(ZoneType.Battlefield).get(0);
        assertTrue(spirit.hasKeyword("Flying"), "the Spirit has flying");
        assertTrue(spirit.isToken());
    }
}
