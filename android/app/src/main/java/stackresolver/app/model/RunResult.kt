package stackresolver.app.model

// The engine's result JSON (stack-result/1) as Kotlin data classes, so the screens never touch JSON.
// Each `parse` function reads one JSON object defensively: a missing field gets a default instead of
// crashing, because a result can legitimately lack fields (a failed run has no steps, for example).
// Used by: Resolution (steps and questions), AppViewModel (status, problems) and the ui/ screens.
// Field meanings are in docs/scenario-format.md, section "result".

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** The parts of a result (`stack-result/1`) the app shows. The full JSON is kept for "report". */
data class RunResult(
    val status: String,
    val engine: String,
    val problems: List<Problem>,
    val assumptions: List<String>,
    val warnings: List<String>,
    val aiDecisions: List<String>,
    val question: Question?,
    val stackNow: List<StackObject>,
    val stackBefore: List<StackObject>,
    val boardBefore: Board?,
    val steps: List<Step>,
    val final: Board?,
    val totalChanges: Changes?,
    val log: List<String>,
    val json: JsonObject,
) {
    /** The run finished: every stack object resolved. */
    val resolved: Boolean get() = status == "resolved"

    /** Stopped at a decision during resolution: answer it and run again. */
    val asks: Boolean get() = status == "needs_input" && question != null

    /** The scenario itself is wrong or incomplete: nothing was resolved. */
    val failed: Boolean get() = !resolved && !asks

    companion object {
        /** Reads result text; throws if it is not JSON at all. */
        fun parse(text: String): RunResult = parse(JsonParser.parseString(text).asJsonObject)

        fun parse(o: JsonObject): RunResult = RunResult(
            status = o.str("status") ?: "engine_error",
            engine = o.str("engine") ?: "",
            problems = o.arr("problems").map { Problem(it.asJsonObject.str("path") ?: "", it.asJsonObject.str("message") ?: "") },
            assumptions = o.arr("assumptions").map { it.asString },
            warnings = o.arr("warnings").map { it.asString },
            aiDecisions = o.arr("aiDecisions").map { d ->
                val x = d.asJsonObject
                listOfNotNull(x.str("player"), x.str("kind"), x.str("choice")).joinToString(" · ")
            },
            question = o.getAsJsonObject("question")?.let { Question.parse(it) },
            stackNow = stack(o.arr("stackNow")),
            stackBefore = stack(o.arr("stackBeforeResolving")),
            boardBefore = o.getAsJsonObject("boardBeforeResolving")?.let { Board.parse(it) },
            steps = o.arr("steps").map { Step.parse(it.asJsonObject) },
            final = o.getAsJsonObject("final")?.let { Board.parse(it) },
            totalChanges = o.getAsJsonObject("changes")?.let { Changes.parse(it) },
            log = o.arr("log").map { if (it.isJsonPrimitive) it.asString else it.toString() },
            json = o,
        )

        private fun stack(a: JsonArray) = a.map { StackObject.parse(it.asJsonObject) }
    }
}

/** One validation message of the engine: `path` points into the scenario JSON (`actions[2].targets`). */
data class Problem(val path: String, val message: String) {
    /** The stack action this problem is about (index in the scenario's actions), or -1. */
    val actionIndex: Int
        // a regular expression with a capture group: group 1 is the number between the brackets
        get() = Regex("""^actions\[(\d+)]""").find(path)?.groupValues?.get(1)?.toInt() ?: -1

    /** The paid-cost kind the engine wants named ("sacrifice" for `actions[0].costs.sacrifice`), or null. */
    val costKind: String?
        get() = Regex("""\.costs\.(\w+)""").find(path)?.groupValues?.get(1)
}

/** One object on the stack, as the engine reports it. `source` is the scenario id of its card. */
data class StackObject(
    val source: String,
    val name: String,
    val kind: String,
    val controller: String,
    val text: String,
    val targets: List<String>,
) {
    companion object {
        fun parse(o: JsonObject) = StackObject(
            source = o.str("source") ?: "",
            name = o.str("name") ?: "",
            kind = o.str("kind") ?: "spell",
            controller = o.str("controller") ?: "A",
            text = o.str("text") ?: "",
            targets = o.arr("targets").map { it.asString },
        )
    }
}

/**
 * A decision the engine could not make by itself (status `needs_input`): order triggers, a "you may",
 * choose a card. `options` are the possible answers; `order` means "put these in order"; `min`/`max`
 * bound how many may be picked; `default` is what Forge's AI would choose.
 */
data class Question(
    val index: Int,
    val player: String,
    val kind: String,
    val source: String?,
    val prompt: String,
    val options: List<Option>,
    val order: Boolean,
    val min: Int,
    val max: Int,
    val default: List<String>,
) {
    data class Option(val value: String, val label: String)

    /** A yes/no question ("you may", "pay {3}?"). */
    val yesNo: Boolean get() = !order && options.map { it.value.lowercase() }.toSet() == setOf("yes", "no")

    companion object {
        fun parse(o: JsonObject) = Question(
            index = o.get("index")?.asInt ?: 0,
            player = o.str("player") ?: "A",
            kind = o.str("kind") ?: "",
            source = o.str("source"),
            prompt = o.str("prompt") ?: "",
            options = o.arr("options").map { Option(it.asJsonObject.str("value") ?: "", it.asJsonObject.str("label") ?: "") },
            order = o.get("order")?.asBoolean ?: false,
            min = o.get("min")?.asInt ?: 1,
            max = o.get("max")?.asInt ?: 1,
            default = o.arr("default").map { it.asString },
        )
    }
}

/**
 * One resolution: the stack object `name` (from `source`) resolved, or fizzled (outcome other than
 * "resolved"), what it `changes`, the stack and (if asked for) the board after it.
 */
data class Step(
    val number: Int,
    val resolvedText: String,
    val name: String,
    val source: String,
    val outcome: String,
    val removedFromStack: List<String>,
    val stackAfter: List<StackObject>,
    val changes: Changes,
    val board: Board?,
) {
    /** The object did not do its effect (its targets were illegal, or it was countered). */
    val fizzled: Boolean get() = outcome != "resolved"

    companion object {
        fun parse(o: JsonObject) = Step(
            number = o.get("step")?.asInt ?: 0,
            resolvedText = o.str("resolved") ?: "",
            name = o.str("name") ?: "",
            source = o.str("source") ?: "",
            outcome = o.str("outcome") ?: "resolved",
            removedFromStack = o.arr("removedFromStack").map { it.asString },
            stackAfter = o.arr("stackAfter").map { StackObject.parse(it.asJsonObject) },
            changes = o.getAsJsonObject("changes")?.let { Changes.parse(it) } ?: Changes(emptyMap(), emptyList(), emptyList()),
            board = o.getAsJsonObject("board")?.let { Board.parse(it) },
        )
    }
}

/** What one step (or the whole resolution) did. */
data class Changes(val life: Map<String, Int>, val moved: List<Moved>, val created: List<Created>) {
    data class Moved(val id: String?, val name: String, val count: Int, val from: String, val to: String)
    data class Created(val id: String?, val name: String, val to: String)

    /** Nothing happened (no life change, no card moved, nothing created). */
    val isEmpty: Boolean get() = life.isEmpty() && moved.isEmpty() && created.isEmpty()

    companion object {
        fun parse(o: JsonObject) = Changes(
            life = o.getAsJsonObject("life")?.entrySet()?.associate { it.key to it.value.asInt } ?: emptyMap(),
            moved = o.arr("moved").map {
                val m = it.asJsonObject
                Moved(m.str("id"), m.str("name") ?: "", m.get("count")?.asInt ?: 1, m.str("from") ?: "", m.str("to") ?: "")
            },
            created = o.arr("created").map {
                val c = it.asJsonObject
                Created(c.str("id"), c.str("name") ?: "", c.str("to") ?: "")
            },
        )
    }
}

/** The board at one moment: per player life, permanents and the other zones. */
data class Board(val players: Map<String, PlayerBoard>) {
    /** The life total of a player, or `null` if the board has no such player. */
    fun life(p: String): Int? = players[p]?.life

    companion object {
        fun parse(o: JsonObject): Board {
            val ps = o.getAsJsonObject("players") ?: JsonObject()
            return Board(ps.entrySet().associate { (id, v) -> id to PlayerBoard.parse(v.asJsonObject) })
        }
    }
}

/** One player's side of a [Board]: life, poison, permanents and the contents of the other zones. */
data class PlayerBoard(
    val life: Int,
    val poison: Int,
    val battlefield: List<Permanent>,
    val hand: List<String>,
    val handUnknown: Int,
    val graveyard: List<String>,
    val exile: List<String>,
    val librarySize: Int,
) {
    companion object {
        fun parse(o: JsonObject) = PlayerBoard(
            life = o.get("life")?.asInt ?: 20,
            poison = o.get("poison")?.asInt ?: 0,
            battlefield = o.arr("battlefield").map { Permanent.parse(it.asJsonObject) },
            hand = o.arr("hand").map { it.asJsonObject.str("name") ?: "" },
            handUnknown = o.get("handUnknown")?.asInt ?: 0,
            graveyard = o.arr("graveyard").map { it.asJsonObject.str("name") ?: "" },
            exile = o.arr("exile").map { it.asJsonObject.str("name") ?: "" },
            librarySize = o.get("librarySize")?.asInt ?: 0,
        )
    }
}

/** A permanent on the battlefield as the engine reports it (tokens included; `attachedTo` for auras and equipment). */
data class Permanent(
    val id: String,
    val name: String,
    val token: Boolean,
    val power: Int?,
    val toughness: Int?,
    val tapped: Boolean,
    val damage: Int,
    val counters: Map<String, Int>,
    val owner: String?,
    val attachedTo: String?,
) {
    companion object {
        fun parse(o: JsonObject) = Permanent(
            id = o.str("id") ?: "",
            name = o.str("name") ?: "",
            token = o.get("token")?.asBoolean ?: false,
            power = o.get("power")?.asInt,
            toughness = o.get("toughness")?.asInt,
            tapped = o.get("tapped")?.asBoolean ?: false,
            damage = o.get("damage")?.asInt ?: 0,
            counters = o.getAsJsonObject("counters")?.entrySet()?.associate { it.key to it.value.asInt } ?: emptyMap(),
            owner = o.str("owner"),
            attachedTo = o.str("attachedTo"),
        )
    }
}

// Three small extension functions on Gson types (guide chapter 01): `str` reads a field as text without failing on null,
// `arr` returns an empty array for a missing field, `objOrNull` is a safe cast. `internal` = visible inside this module only.
internal fun JsonObject.str(key: String): String? = get(key)?.takeIf { !it.isJsonNull }?.let { if (it.isJsonPrimitive) it.asString else it.toString() }

internal fun JsonObject.arr(key: String): JsonArray = get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()

internal fun JsonElement.objOrNull(): JsonObject? = if (isJsonObject) asJsonObject else null
