// Tests of model/StepAnimation.kt: the effects the table view animates for each step, checked on golden
// scenarios (countered spell, fizzle, death trigger and token, a stolen creature dying) and on small
// stacks built here (exile, damage that does not kill, life loss), all run through the real engine.
package stackresolver.app.model

import org.testng.Assert.assertEquals
import org.testng.Assert.assertTrue
import org.testng.annotations.BeforeClass
import org.testng.annotations.Test
import stackresolver.core.ForgeBootstrap
import stackresolver.core.Resolver
import java.io.File

/** Which effects each step produces, in which beat. */
class StepAnimationTest {
    private val engine: Engine = { Resolver.run(it) }

    @BeforeClass
    fun loadForge() {
        ForgeBootstrap.initializeFromSystemProperty(true)
    }

    // scenarios/ is looked for in a few places, as the working folder depends on how the tests are started; `prefix` is e.g. "01-"
    /** Runs a golden scenario the way the app does (with boards) and returns its result. */
    private fun golden(prefix: String): RunResult {
        val dir = listOf("scenarios", "../scenarios", "../../scenarios").map { File(it) }.first { it.isDirectory }
        val file = dir.listFiles()!!.first { it.name.startsWith(prefix) && !it.name.endsWith(".result.json") }
        val r = Resolution.start(ScenarioJson.parse(file.readText()), engine).result
        assertEquals(r.status, "resolved", r.problems.toString())
        return r
    }

    private fun run(s: Situation): RunResult {
        val r = Resolution.start(s, engine).result
        assertEquals(r.status, "resolved", r.problems.toString())
        return r
    }

    private fun Situation.put(card: String, targets: List<List<String>>, controller: String = "A"): Situation =
        push { uid -> StackItem(uid, card, "spell", "spell", "", controller = controller, targets = targets) }

    @Test
    fun counteredSpellFliesToItsOwnersGraveyard() {
        val r = golden("01-")
        val a = StepAnimation.of(r, 0)
        val resolve = a.beats[0].single() as Effect.Resolve
        assertEquals(resolve.name, "Counterspell")
        assertEquals(resolve.countered, false)
        assertEquals(resolve.to, ZoneRef("B", "graveyard"))
        val countered = a.beats[1].filterIsInstance<Effect.Countered>().single()
        assertEquals(countered.name, "Lightning Bolt")
        assertEquals(countered.stackIndex, 2, "below Counterspell and the Pyromancer trigger")
        assertEquals(countered.to, ZoneRef("A", "graveyard"))
        // step 2: the Pyromancer trigger fades and a token pops in on A's side
        val b = StepAnimation.of(r, 1)
        assertEquals((b.beats[0].single() as Effect.Resolve).let { it.kind to it.to }, "trigger" to null)
        val token = b.effects.filterIsInstance<Effect.Enters>().single()
        assertEquals(token.player to token.token, "A" to true)
        assertEquals(b.entering.getValue("A").single().id, token.id)
    }

    @Test
    fun fizzleAndBounce() {
        val r = golden("02-")
        val bounce = StepAnimation.of(r, 0).effects.filterIsInstance<Effect.Bounced>().single()
        assertEquals(bounce.id to bounce.to, "bears" to ZoneRef("B", "hand"))
        val fizzle = StepAnimation.of(r, 1).beats[0].single() as Effect.Resolve
        assertTrue(fizzle.countered)
        assertEquals(fizzle.to, ZoneRef("A", "graveyard"))
    }

    @Test
    fun creatureDiesThenTheTokenAppearsInALaterBeat() {
        val r = golden("03-")
        val a = StepAnimation.of(r, 0)
        val dies = a.effects.filterIsInstance<Effect.Dies>().single()
        assertEquals(dies.id to dies.player, "traveler" to "B")
        val b = StepAnimation.of(r, 1)
        assertEquals(b.beats.last().single().let { (it as Effect.Enters).player }, "B")
    }

    @Test
    fun stolenCreatureGoesToItsOwnersGraveyard() {
        val dies = StepAnimation.of(golden("13-"), 0).effects.filterIsInstance<Effect.Dies>().single()
        assertEquals(dies.player, "A", "it explodes on the side of the player who controlled it")
        assertEquals(dies.to, ZoneRef("B", "graveyard"), "and goes to its owner's graveyard")
    }

    @Test
    fun exiledPermanentDissolves() {
        // Swords to Plowshares: exiled, and its controller gains life equal to its power
        val s = Situation().addBoardCard("Grizzly Bears", "B").put("Swords to Plowshares", listOf(listOf("b1")))
        val effects = StepAnimation.of(run(s), 0).effects
        val ex = effects.filterIsInstance<Effect.Exiled>().single()
        assertEquals(ex.id to ex.to, "b1" to ZoneRef("B", "exile"))
        assertEquals(effects.filterIsInstance<Effect.Life>().single(), Effect.Life("B", 2))
    }

    @Test
    fun damageThatDoesNotKill() {
        val s = Situation().addBoardCard("Hill Giant", "B").put("Shock", listOf(listOf("b1")))
        val effects = StepAnimation.of(run(s), 0).effects
        assertEquals(effects.filterIsInstance<Effect.Damaged>().single().amount, 2)
        assertTrue(effects.none { it is Effect.Dies })
    }

    @Test
    fun lifeLoss() {
        val effects = StepAnimation.of(run(Situation().put("Lightning Bolt", listOf(listOf("B")))), 0).effects
        assertEquals(effects.filterIsInstance<Effect.Life>().single(), Effect.Life("B", -3))
    }

    @Test
    fun zoneNames() {
        assertEquals(ZoneRef.parse("B's battlefield"), ZoneRef("B", "battlefield"))
        assertEquals(ZoneRef.parse("stack"), ZoneRef(null, "stack"))
    }
}
