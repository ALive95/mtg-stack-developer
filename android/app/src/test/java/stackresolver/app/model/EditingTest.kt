package stackresolver.app.model

// Tests of model/Editing.kt: the stack items the search sheet creates (controller, targets, modes) and the
// editing helpers, each checked by running the result through the real Forge engine. These are plain JVM tests
// (TestNG), run with `./gradlew :app:testDebugUnitTest`; no phone or emulator is involved. The build passes the
// location of Forge's card files as the system property `forge.res`.

import org.testng.Assert.assertEquals
import org.testng.Assert.assertTrue
import org.testng.annotations.BeforeClass
import org.testng.annotations.Test
import stackresolver.core.CardCatalog
import stackresolver.core.ForgeBootstrap
import stackresolver.core.Resolver

/** What happens when cards are picked from the search: defaults that resolve without further input. */
class EditingTest {
    // Runs scenarios in this same JVM (an `Engine` is just a function from scenario JSON to result JSON).
    private val engine: Engine = { Resolver.run(it) }

    // TestNG runs a @BeforeClass method once before the first test of the class: it loads the card database (a few seconds).
    @BeforeClass
    fun loadForge() {
        ForgeBootstrap.initializeFromSystemProperty(true)
    }

    // (an extension function on Situation, so tests read `Situation().add("Lightning Bolt")`)
    /** Adds a card's option the way the search sheet does. */
    private fun Situation.add(card: String, pick: (CardCatalog.StackOption) -> Boolean = { it.kind() == "spell" }): Situation {
        val info = CardCatalog.info(card)!!
        val option = info.options().first(pick)
        return push { uid -> Editing.newItem(uid, info, option, stack, board) }
    }

    // Each `@Test` function is one test; `assertEquals(actual, expected)` fails it when they differ (TestNG's order: actual first).
    @Test
    fun boltThenCounterspellGoesBackAndForth() {
        val s = Situation().add("Lightning Bolt").add("Counterspell")
        // destructuring: the stack is top first, so the first element is the Counterspell
        val (cs, bolt) = s.stack
        assertEquals(bolt.controller, "A")
        assertEquals(bolt.targets, listOf(listOf("B")))
        assertEquals(cs.controller, "B")
        assertEquals(cs.targets, listOf(listOf(bolt.ref)))
        val r = Resolution.start(s, engine).toEnd()
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        assertEquals(r.life("B"), 20)
    }

    @Test
    fun stifleTargetsTheTriggerBelow() {
        val s = Situation()
            .add("Young Pyromancer") { it.kind() == "trigger" }
            .add("Stifle")
        assertEquals(s.stack[0].targets, listOf(listOf(s.stack[1].ref)))
        val r = Resolution.start(s, engine).toEnd()
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        assertTrue(r.board!!.players.getValue("A").battlefield.isEmpty(), "the trigger was countered: no Elemental")
    }

    @Test
    fun counterspellWithNothingBelowNeedsATarget() {
        val s = Situation().add("Counterspell")
        val item = s.stack[0]
        val option = Editing.optionFor(CardCatalog.info("Counterspell")!!.options(), item)!!
        assertEquals(Editing.missingTargets(item, Editing.targetSpecs(option, item.modes)), 1)
    }

    @Test
    fun modalSpellStartsWithModesThatNeedNothingMore() {
        val s = Situation().add("Kolaghan's Command")
        val item = s.stack[0]
        // mode 1 targets a card in a graveyard (no default): modes 2 (discard) and 4 (2 damage) are picked
        assertEquals(item.modes, listOf(2, 4))
        assertEquals(item.targets, listOf(listOf("B"), listOf("B")))
        val r = Resolution.start(s, engine).toEnd()
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        assertEquals(r.life("B"), 18)

        // switching mode 4 for mode 3 keeps mode 2's target and adds a default for mode 3
        val option = Editing.optionFor(CardCatalog.info("Kolaghan's Command")!!.options(), item)!!
        val off = Editing.toggleMode(item, option, 4, emptyList())
        assertEquals(off.modes, listOf(2))
        val on = Editing.toggleMode(off, option, 3, emptyList())
        assertEquals(on.modes, listOf(2, 3))
        assertEquals(on.targets, listOf(listOf("B"), listOf("?")))
    }

    @Test
    fun xKickerFacesAndAbilities() {
        val s = Situation()
            .add("Banefire")
            .add("Burst Lightning")
            .add("Bonecrusher Giant") { it.face() == "Stomp" }
            .add("Mogg Fanatic") { it.kind() == "ability" }
        assertEquals(s.stack.map { it.controller }, listOf("B", "A", "B", "A"))
        assertEquals(s.stack[3].x, 1)
        val withX = s.update(s.stack[3].uid) { it.copy(x = 4) }.update(s.stack[2].uid) { it.copy(kicker = 1) }
        val r = Resolution.start(withX, engine).toEnd()
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        // each targets the opponent of its controller: A takes Fanatic 1 + kicked Burst 4, B takes Stomp 2 + Banefire 4
        assertEquals(r.life("A"), 15)
        assertEquals(r.life("B"), 14)
    }

    @Test
    fun targetInAGraveyard() {
        // Deathrite Shaman's second ability exiles an instant or sorcery card from a graveyard
        var s = Situation().addBoardCard("Lightning Bolt", "B", zone = "graveyard")
        val spec = CardCatalog.info("Deathrite Shaman")!!.options().first { it.kind() == "ability" && it.index() == 2 }.targets()[0]
        assertTrue(Editing.matchesCard(spec, CardCatalog.info("Lightning Bolt")!!.typeLine(), "graveyard"))
        assertTrue(!Editing.matchesCard(spec, CardCatalog.info("Lightning Bolt")!!.typeLine(), "battlefield"))
        s = s.add("Deathrite Shaman") { it.kind() == "ability" && it.index() == 2 }
        assertEquals(s.stack[0].targets, listOf(emptyList<String>()), "no default for a graveyard target")
        s = s.update(s.stack[0].uid) { Editing.setTarget(it, 0, "b1", 1) }
        val r = Resolution.start(s, engine).toEnd()
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        assertEquals(r.life("B"), 18)
        assertEquals(r.board!!.players.getValue("B").exile, listOf("Lightning Bolt"))
        // and it survives saving
        assertEquals(ScenarioJson.parse(ScenarioJson.pretty(ScenarioJson.export(s))).board, s.board)
    }

    @Test
    fun abilityActivatedFromTheBoard() {
        // Mogg Fanatic on the board: its ability is activated from it, so the sacrifice makes Blood Artist trigger
        val board = Situation().addBoardCard("Mogg Fanatic", "B").addBoardCard("Blood Artist", "B")
        val s = board.add("Mogg Fanatic") { it.kind() == "ability" }
        val fanatic = s.stack[0]
        assertEquals(fanatic.source, "b1")
        assertEquals(fanatic.controller, "B")
        val start = Resolution.start(s, engine).toEnd()
        // the sacrifice happened while activating: Blood Artist's trigger asks for its target
        assertTrue(start.asking, start.result.status + " " + start.result.problems)
        assertEquals(start.result.question!!.player, "B")
        val r = start.answer(listOf("A"), engine).toEnd()
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        // Fanatic 1 + Blood Artist 1 at A; B gains 1
        assertEquals(r.life("A"), 18)
        assertEquals(r.life("B"), 21)
        assertTrue(r.board!!.players.getValue("B").graveyard.contains("Mogg Fanatic"))

        // from outside the game: the Fanatic on the board stays, nothing triggers
        val outside = s.update(fanatic.uid) { Editing.setSource(it, null) }
        val r2 = Resolution.start(outside, engine).toEnd()
        assertEquals(r2.life("A"), 19)
        assertEquals(r2.life("B"), 20)
        // saved and read back, it is still activated from the board
        assertEquals(ScenarioJson.parse(ScenarioJson.pretty(ScenarioJson.export(s))).stack[0].source, "b1")
    }

    @Test
    fun targetsWithSeveralChoices() {
        val item = StackItem(1, "Fire // Ice", "spell", "Fire", "", face = "Fire", targets = listOf(listOf("B")))
        val two = Editing.setTarget(item, 0, "A", 2)
        assertEquals(two.targets, listOf(listOf("B", "A")))
        assertEquals(Editing.setTarget(two, 0, "B", 2).targets, listOf(listOf("A")))
        assertEquals(Editing.setTarget(item, 0, "A", 1).targets, listOf(listOf("A")))
    }

    @Test
    fun permanentsOfferedAsTargets() {
        val bolt = CardCatalog.info("Lightning Bolt")!!.options()[0].targets()[0]
        assertTrue(Editing.matchesPermanent(bolt, "Creature — Bear"))
        assertTrue(!Editing.matchesPermanent(bolt, "Artifact"))
        val shatter = CardCatalog.info("Shatter")!!.options()[0].targets()[0]
        assertTrue(Editing.matchesPermanent(shatter, "Artifact — Equipment"))
        assertTrue(!Editing.matchesPermanent(shatter, "Creature — Bear"))
    }
}
