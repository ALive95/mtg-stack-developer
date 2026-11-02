package stackresolver.core;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.List;

import org.testng.annotations.Test;

import forge.game.card.Card;
import forge.game.zone.ZoneType;

/**
 * Phase 1 proof of concept (plan, section 7).
 * <p>
 * A controls Young Pyromancer and casts Lightning Bolt targeting B. Pyromancer's trigger goes on the
 * stack on its own. B responds with Counterspell targeting Bolt. Expected stack, top first:
 * Counterspell, Pyromancer trigger, Lightning Bolt. Expected result: Bolt countered, A gets a 1/1
 * red Elemental token, B stays at 20, both instants in their owners' graveyards.
 */
public class PyromancerBoltCounterspellTest extends EngineTestBase {

    /** Everything one run produces that we compare between runs. */
    record Outcome(List<String> stackTopFirst, int lifeA, int lifeB, List<String> battlefieldA,
                   List<String> graveyardA, List<String> graveyardB, List<String> log, List<String> events) {
    }

    private Outcome runScenario() {
        newGame();
        put("Young Pyromancer", a, ZoneType.Battlefield);
        put("Mountain", a, ZoneType.Battlefield);
        final Card bolt = put("Lightning Bolt", a, ZoneType.Hand);
        put("Island", b, ZoneType.Battlefield);
        put("Island", b, ZoneType.Battlefield);
        final Card counterspell = put("Counterspell", b, ZoneType.Hand);
        game.getAction().checkStateEffects(true);

        cast(a, bolt, b);                       // Young Pyromancer triggers
        cast(b, counterspell, onStack(bolt));   // in response
        final List<String> stack = stackTopFirst();
        resolveAll();

        return new Outcome(stack, a.getLife(), b.getLife(), names(a, ZoneType.Battlefield),
                names(a, ZoneType.Graveyard), names(b, ZoneType.Graveyard), gameLog(), events.names());
    }

    @Test
    public void boltIsCounteredAndPyromancerStillMakesAToken() {
        final Outcome o = runScenario();
        System.out.println("Stack before resolving (top first):");
        o.stackTopFirst().forEach(s -> System.out.println("  " + s));
        print("Pyromancer + Bolt + Counterspell");

        assertEquals(o.stackTopFirst().size(), 3, "stack: " + o.stackTopFirst());
        assertTrue(o.stackTopFirst().get(0).startsWith("Counterspell"), "top: " + o.stackTopFirst());
        assertTrue(o.stackTopFirst().get(1).startsWith("Young Pyromancer"), "middle: " + o.stackTopFirst());
        assertTrue(o.stackTopFirst().get(2).startsWith("Lightning Bolt"), "bottom: " + o.stackTopFirst());

        assertEquals(o.lifeB(), 20, "Bolt was countered");
        assertEquals(o.lifeA(), 20);
        assertEquals(o.battlefieldA(), List.of("Elemental Token 1/1", "Mountain", "Young Pyromancer 2/1"));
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
