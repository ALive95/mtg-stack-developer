package stackresolver.app.model

// Tests of the app's model against the real engine: Situation to scenario JSON to Forge to result to the steps
// the user steps through (Resolution), answering questions, problems that point at an item, editing rules, and
// a round trip of every golden scenario through the editor. Plain JVM tests (TestNG), run with
// `./gradlew :app:testDebugUnitTest`.

import com.google.gson.JsonParser
import org.testng.Assert.assertEquals
import org.testng.Assert.assertFalse
import org.testng.Assert.assertNotNull
import org.testng.Assert.assertNull
import org.testng.Assert.assertTrue
import org.testng.annotations.BeforeClass
import org.testng.annotations.Test
import stackresolver.core.ForgeBootstrap
import stackresolver.core.Resolver
import java.io.File

/**
 * The app's model (situation → scenario JSON → engine → result → steps on screen), run on the JVM
 * against the real engine. Needs `-Dforge.res=<forge/forge-gui/res>` (set by the Gradle build).
 */
class ModelEngineTest {
    // the engine, called in this JVM instead of on the app's engine thread
    private val engine: Engine = { Resolver.run(it) }

    // runs once before the tests: loads Forge's card database
    @BeforeClass
    fun loadForge() {
        ForgeBootstrap.initializeFromSystemProperty(true)
    }

    // builds a stack item directly (without the search sheet) with the given fields; `push` puts it on top
    private fun Situation.put(card: String, kind: String = "spell", index: Int = 0, controller: String = "A",
                              targets: List<List<String>> = emptyList(), modes: List<Int> = emptyList(),
                              x: Int? = null, kicker: Int = 0): Situation =
        push { uid -> StackItem(uid, card, kind, kind, "", index = index, controller = controller, targets = targets, modes = modes, x = x, kicker = kicker) }

    @Test
    fun stackWithBoardResolvesStepByStep() {
        // the design canvas example: Deadly Dispute, then the Doomed Traveler trigger on top,
        // with Academy Manufactor and Reckless Fireweaver on A's board
        val s = Situation()
            .addBoardCard("Academy Manufactor", "A")
            .addBoardCard("Reckless Fireweaver", "A")
            .put("Deadly Dispute")
            .put("Doomed Traveler", kind = "trigger", index = 1)
        assertEquals(s.stack.map { it.card }, listOf("Doomed Traveler", "Deadly Dispute"))
        var r = Resolution.start(s, engine)
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        assertEquals(r.stack.map { it.name }, listOf("Doomed Traveler", "Deadly Dispute"))
        assertNotNull(r.result.boardBefore)
        assertEquals(r.life("B"), 20)

        r = r.next()
        assertEquals(r.lastStep!!.name, "Doomed Traveler")
        assertEquals(r.lastStep!!.changes.created.map { it.name }, listOf("Spirit Token"))
        assertEquals(r.stack.map { it.name }, listOf("Deadly Dispute"))

        r = r.next() // Deadly Dispute: Treasure, Clue, Food (Manufactor), three Fireweaver triggers
        assertEquals(r.stack.size, 3)
        assertTrue(r.stack.all { it.name == "Reckless Fireweaver" && it.kind == "trigger" })
        assertEquals(r.board!!.players.getValue("A").handUnknown, 2)

        r = r.toEnd()
        assertTrue(r.done)
        assertEquals(r.life("B"), 17)
        assertEquals(r.lifeDelta("B"), -3)
        assertEquals(r.board!!.players.getValue("A").battlefield.count { it.token }, 4)
    }

    @Test
    fun questionIsAnsweredByReplaying() {
        val s = Situation()
            .put("Lightning Bolt", targets = listOf(listOf("B")))
        val bolt = s.stack[0]
        val s2 = s.put("Mana Leak", controller = "B", targets = listOf(listOf(bolt.ref)))
        var r = Resolution.start(s2, engine)
        assertTrue(r.result.asks, r.result.status + " " + r.result.problems)
        assertEquals(r.result.steps.size, 0)
        r = r.next()
        assertTrue(r.asking)
        val q = r.result.question!!
        assertEquals(q.player, "A")
        assertTrue(q.yesNo, q.options.toString())
        assertEquals(r.stack.map { it.name }, listOf("Mana Leak", "Lightning Bolt"))

        val paid = r.answer(listOf("yes"), engine)
        assertFalse(paid.asking)
        assertEquals(paid.shown, 1)
        assertEquals(paid.lastStep!!.name, "Mana Leak")
        assertEquals(paid.toEnd().life("B"), 17)

        val notPaid = r.answer(listOf("no"), engine)
        assertEquals(notPaid.lastStep!!.removedFromStack.size, 1)
        assertTrue(notPaid.toEnd().done)
        assertEquals(notPaid.toEnd().life("B"), 20)

        // the engine's own answer
        val auto = r.answer(listOf("default"), engine).toEnd()
        assertTrue(auto.done)

        // taking an answer back shows the question again
        val back = paid.undoAnswer(engine)!!
        assertTrue(back.asking)
        assertTrue(back.choices.isEmpty())
    }

    @Test
    fun modesXKickerAndGenericTargets() {
        val s = Situation()
            .addBoardCard("Grizzly Bears", "B")
            .put("Kolaghan's Command", modes = listOf(2, 4), targets = listOf(listOf("B"), listOf("b1")))
            .put("Banefire", x = 5, targets = listOf(listOf("B")))
            .put("Burst Lightning", kicker = 1, targets = listOf(listOf("?")))
        val r = Resolution.start(s, engine).toEnd()
        assertEquals(r.result.status, "resolved", r.result.problems.toString())
        // Burst Lightning (kicked, 4) hits the unspecified player (B), Banefire 5, Command 2 to the Bears
        assertEquals(r.life("B"), 11)
        assertTrue(r.board!!.players.getValue("B").graveyard.contains("Grizzly Bears"))
        assertTrue(r.result.assumptions.isNotEmpty())
    }

    @Test
    fun problemsPointAtTheItem() {
        // Fling uses the sacrificed creature's power: the engine asks for it
        val s = Situation().addBoardCard("Grizzly Bears", "A").put("Fling", targets = listOf(listOf("B")))
        val r = Resolution.start(s, engine)
        assertTrue(r.result.failed)
        val p = r.result.problems.single()
        assertEquals(p.actionIndex, 0)
        assertEquals(p.costKind, "sacrifice")
        val fixed = s.update(s.stack[0].uid) { it.copy(costs = mapOf("sacrifice" to listOf("b1"))) }
        val ok = Resolution.start(fixed, engine).toEnd()
        assertEquals(ok.result.status, "resolved", ok.result.problems.toString())
        assertEquals(ok.life("B"), 18)

        // a counterspell with nothing chosen: the engine says what is missing
        val cs = Situation().put("Counterspell", controller = "B", targets = listOf(emptyList()))
        val r2 = Resolution.start(cs, engine)
        assertTrue(r2.result.failed, r2.result.status)
        assertEquals(r2.result.problems[0].actionIndex, 0)
    }

    @Test
    fun editingKeepsTargetsLegal() {
        var s = Situation().put("Lightning Bolt", targets = listOf(listOf("B")))
        val bolt = s.stack[0]
        s = s.put("Counterspell", controller = "B", targets = listOf(listOf(bolt.ref)))
        val cs = s.stack[0]
        assertEquals(s.below(cs.uid), listOf(bolt))
        // moving the Bolt above the Counterspell clears the target (it was not on the stack yet)
        val moved = s.move(bolt.uid, 0)
        assertEquals(moved.stack.map { it.card }, listOf("Lightning Bolt", "Counterspell"))
        assertEquals(moved.item(cs.uid)!!.targets, listOf(emptyList<String>()))
        // removing the Bolt clears it too
        assertEquals(s.remove(bolt.uid).item(cs.uid)!!.targets, listOf(emptyList<String>()))
        // removing a board card clears targets and named costs that use it
        val b = Situation().addBoardCard("Grizzly Bears", "B").put("Lightning Bolt", targets = listOf(listOf("b1")))
        assertEquals(b.removeBoardCard("b1").stack[0].targets, listOf(emptyList<String>()))
    }

    @Test
    fun goldenScenariosSurviveTheEditor() {
        // every golden scenario read into the editor and written back runs to the same status
        // the working folder of the tests depends on how they are started (Gradle, an IDE): try the likely places for scenarios/
        val dir = listOf("scenarios", "../scenarios", "../../scenarios").map { File(it) }.first { it.isDirectory }
        var editable = 0
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".json") && !it.name.endsWith(".result.json") }.sorted()) {
            val json = f.readText()
            val expected = JsonParser.parseString(json).asJsonObject.getAsJsonObject("expect")?.get("status")?.asString ?: continue
            val s = ScenarioJson.parse(json)
            if (s.editable) editable++
            val choices = JsonParser.parseString(json).asJsonObject.getAsJsonArray("choices")?.toList() ?: emptyList()
            if (s.editable && choices.isNotEmpty()) {
                // the editor renames ids, and the answers name them: without the answers it must ask
                val r = RunResult.parse(engine(ScenarioJson.build(s)))
                assertTrue(r.status == expected || r.asks, f.name + ": " + r.status + " " + r.problems)
            } else if (s.editable && s.stack.any { it.cast } && expected == "invalid_scenario") {
                // the editor does not check timing (it describes a stack): a sorcery "cast" above a spell is fine there
                val r = RunResult.parse(engine(ScenarioJson.build(s, choices)))
                assertTrue(r.status == expected || r.resolved, f.name + ": " + r.status + " " + r.problems)
            } else {
                val r = RunResult.parse(engine(ScenarioJson.build(s, choices)))
                assertEquals(r.status, expected, f.name + " (editable=" + s.editable + "): " + r.problems)
            }
            // and the export reads back to the same situation
            assertEquals(ScenarioJson.parse(ScenarioJson.pretty(ScenarioJson.export(s))).copy(raw = null), s.copy(raw = null), f.name)
        }
        // a guard: if the editor stopped understanding most golden scenarios, this would not go unnoticed
        assertTrue(editable >= 15, "editable golden scenarios: $editable")
    }

    @Test
    fun nothingToResolve() {
        val r = Resolution.start(Situation(), engine)
        assertTrue(r.done, r.result.status + " " + r.result.problems)
        assertNull(r.lastStep)
    }
}
