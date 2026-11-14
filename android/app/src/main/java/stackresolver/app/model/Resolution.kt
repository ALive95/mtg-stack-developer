package stackresolver.app.model

// The state of one resolution as the user steps through it. A Resolution is immutable: "next" gives a
// new Resolution with one more step shown. The engine runs once to the end; this class only decides how
// much of its answer is on screen. Used by AppViewModel (it keeps the current Resolution in a state
// variable) and by ui/MainScreen, ui/Sheets and ui/table (they read it). Tested in ModelEngineTest.

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/** Runs a scenario: scenario JSON in, result JSON out (the engine's `Resolver.run`, on its thread). */
// A typealias is just a name for a function type: any `(JsonObject) -> JsonObject` is an Engine. The app passes
// EngineHost's runner; tests pass `Resolver.run` directly, so no Android is needed.
typealias Engine = (JsonObject) -> JsonObject

/**
 * One resolution of a situation, revealed one step at a time.
 *
 * The engine always resolves as far as it can (to the end, or to the next question) in one run of a
 * few milliseconds; the app then shows the steps one by one. A question is answered by adding the
 * answer to `choices` and running the scenario again from the start (runs are deterministic), so
 * nothing is ever paused inside the engine.
 *
 * @param shown  how many steps are on screen
 * @param asking the question the engine stopped at is on screen
 * @param all    "Resolve all": keep going after each answer
 */
data class Resolution(
    val situation: Situation,
    val choices: List<JsonElement>,
    val result: RunResult,
    val shown: Int = 0,
    val asking: Boolean = false,
    val all: Boolean = false,
) {
    /** Every step is on screen and nothing is left to answer. */
    val done: Boolean get() = !result.failed && shown >= result.steps.size && !result.asks

    /** The step that was just shown, or `null` before the first. */
    val lastStep: Step? get() = if (shown == 0) null else result.steps[shown - 1]

    /** The stack as it is now on screen, top first. */
    val stack: List<StackObject>
        get() = when {
            asking -> result.stackNow
            shown == 0 -> result.stackBefore
            else -> result.steps[shown - 1].stackAfter
        }

    /** The board as it is now on screen (`null` if the engine did not report it). */
    val board: Board?
        get() = if (shown == 0) result.boardBefore else result.steps[shown - 1].board ?: result.final.takeIf { shown == result.steps.size }

    /** Life totals now on screen. */
    fun life(player: String): Int = board?.life(player) ?: situation.life[player] ?: 20

    /** Shows the next step, or the question if the engine stopped at one. */
    fun next(): Resolution = when {
        shown < result.steps.size -> copy(shown = shown + 1, asking = false)
        result.asks -> copy(asking = true)
        else -> this
    }

    /** Shows every remaining step (up to the next question). */
    fun toEnd(): Resolution = copy(shown = result.steps.size, asking = result.asks, all = true)

    /**
     * Answers the open question and runs again with every answer so far.
     *
     * @param values option values, or `["default"]` to let the engine's AI answer
     */
    fun answer(values: List<String>, engine: Engine): Resolution {
        // "default" is a magic answer that tells the engine to let Forge's AI choose; anything else is a list of option values.
        val answer: JsonElement = if (values == listOf("default")) JsonPrimitive("default") else ScenarioJson.answer(values)
        val choices = choices + answer
        val result = RunResult.parse(engine(ScenarioJson.build(situation, choices)))
        // Same position as before, capped in case the new run has fewer steps. The steps themselves are re-derived, not kept.
        val again = Resolution(situation, choices, result, shown = shown.coerceAtMost(result.steps.size), all = all)
        return if (all) again.toEnd() else again.next()
    }

    /** Takes back the last answer: runs again without it and shows the question again. */
    fun undoAnswer(engine: Engine): Resolution? {
        if (choices.isEmpty()) return null
        val choices = choices.dropLast(1)
        val result = RunResult.parse(engine(ScenarioJson.build(situation, choices)))
        return Resolution(situation, choices, result, shown = result.steps.size, asking = result.asks)
    }

    companion object {
        /** Runs the situation. The caller checks [RunResult.failed] before showing anything. */
        fun start(situation: Situation, engine: Engine): Resolution =
            Resolution(situation, emptyList(), RunResult.parse(engine(ScenarioJson.build(situation))))
    }
}

/** Life lost or gained over the steps on screen, per player (for the header). */
fun Resolution.lifeDelta(player: String): Int = life(player) - (situation.life[player] ?: 20)
