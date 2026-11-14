package stackresolver.app.model

// Converts the editor's Situation to scenario JSON (stack-scenario/1) and back. The same JSON is what
// the engine runs, what is saved on the phone, shared and attached to a bug report.
// Used by: AppViewModel (run, save, share, load) and Resolution (rebuild the scenario with answers).
// It uses Gson (a Java JSON library): JsonObject/JsonArray are mutable trees, `addProperty` sets a
// value, `add` sets a child. The format is described in docs/scenario-format.md.

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * Converts between the editor's [Situation] and the scenario format (`stack-scenario/1`, see
 * docs/scenario-format.md), which is also the save, share and bug-report format.
 */
object ScenarioJson {
    /** The value of the scenario's "format" field. */
    const val FORMAT = "stack-scenario/1"

    // One shared Gson that prints indented text and does not turn < > & into unicode escapes (card text has them).
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    /** A JSON tree as indented text. */
    fun pretty(e: JsonElement): String = gson.toJson(e)

    /**
     * The scenario to run.
     *
     * @param choices answers to the questions asked so far during resolution
     * @param boards  ask the engine for the board after each step (the app's board view)
     */
    fun build(s: Situation, choices: List<JsonElement> = emptyList(), boards: Boolean = true): JsonObject {
        val root: JsonObject = if (s.raw != null) {
            JsonParser.parseString(s.raw).asJsonObject.deepCopy().also { it.remove("expect") }
        } else {
            editorScenario(s)
        }
        // the answers are always rebuilt from `choices`, never carried over from an imported file
        root.remove("choices")
        if (choices.isNotEmpty()) {
            root.add("choices", JsonArray().also { a -> choices.forEach { a.add(it) } })
        }
        // "boards" asks the engine to report the board after every step; it is an app option, so `export` removes it again
        val options = root.getAsJsonObject("options") ?: JsonObject().also { root.add("options", it) }
        if (boards) options.addProperty("boards", true) else options.remove("boards")
        return root
    }

    /** The scenario without app-only options, for saving and sharing. */
    fun export(s: Situation): JsonObject = build(s, boards = false).also { root ->
        root.getAsJsonObject("options")?.let { if (it.size() == 0) root.remove("options") }
    }

    /**
     * The scenario for an editable situation: both players (life and zones only when they differ from
     * the defaults), the active player, and one action per stack item.
     */
    private fun editorScenario(s: Situation): JsonObject {
        val root = JsonObject()
        root.addProperty("format", FORMAT)
        if (s.name.isNotBlank()) root.addProperty("name", s.name)
        if (s.description.isNotBlank()) root.addProperty("description", s.description)
        val players = JsonArray()
        for (p in PLAYERS) {
            val po = JsonObject()
            po.addProperty("id", p)
            val life = s.life[p] ?: 20
            if (life != 20) po.addProperty("life", life)
            for (zone in ZONES) {
                val cards = JsonArray()
                for (c in s.board.filter { it.owner == p && it.zone == zone }) cards.add(boardCard(c))
                if (cards.size() > 0) po.add(zone, cards)
            }
            players.add(po)
        }
        root.add("players", players)
        if (s.activePlayer != "A") {
            root.add("turn", JsonObject().also { it.addProperty("active", s.activePlayer) })
        }
        val actions = JsonArray()
        // the stack is kept top first; the scenario lists what was put on it first
        for (item in s.stack.asReversed()) actions.add(put(item))
        root.add("actions", actions)
        if (s.stack.any { it.cast && it.isSpell }) {
            // the user describes the stack: a spell cast for real may be a sorcery above other objects
            root.add("options", JsonObject().also { it.addProperty("checkTiming", false) })
        }
        return root
    }

    // `return@apply` leaves only the `apply { }` block (it is a lambda); cards outside the battlefield get id and name only.
    private fun boardCard(c: BoardCard): JsonObject = JsonObject().apply {
        addProperty("id", c.id)
        addProperty("card", c.card)
        if (!c.onBattlefield) return@apply
        if (c.controller != c.owner) addProperty("controller", c.controller)
        if (c.tapped) addProperty("tapped", true)
        if (c.damage > 0) addProperty("damage", c.damage)
        val counters = c.counters.filterValues { it > 0 }
        if (counters.isNotEmpty()) add("counters", JsonObject().also { o -> counters.forEach { (k, v) -> o.addProperty(k, v) } })
    }

    /**
     * One stack item as an action: `activate` (ability from a permanent), `cast` (a spell cast for
     * real) or `put` (already on the stack), plus the fields the engine needs. Fields at their default are
     * left out so the saved JSON stays short.
     */
    private fun put(item: StackItem): JsonObject = JsonObject().apply {
        addProperty("id", item.id)
        when {
            item.kind == "ability" && item.source != null -> addProperty("activate", item.source)
            item.cast && item.isSpell -> addProperty("cast", item.card)
            else -> addProperty("put", item.card)
        }
        addProperty("player", item.controller)
        item.face?.let { addProperty("face", it) }
        item.alt?.let { addProperty("alt", it) }
        when (item.kind) {
            "ability" -> addProperty("ability", item.index)
            "trigger" -> addProperty("trigger", item.index)
        }
        item.x?.let { addProperty("x", it) }
        if (item.modes.isNotEmpty()) add("modes", JsonArray().also { a -> item.modes.forEach { a.add(it) } })
        if (item.kicker > 0) addProperty("kicker", item.kicker)
        if (item.targets.isNotEmpty()) {
            val t = JsonArray()
            for (part in item.targets) {
                // an empty part means "not chosen": the engine then asks for it (needs_input)
                t.add(JsonArray().also { a -> part.forEach { a.add(it) } })
            }
            add("targets", t)
        }
        if (item.costs.isNotEmpty()) {
            add("costs", JsonObject().also { o ->
                item.costs.forEach { (k, v) -> o.add(k, JsonArray().also { a -> v.forEach { a.add(it) } }) }
            })
        }
    }

    // ---- reading a scenario (examples, saved files, imports) -------------------------------------------

    /**
     * Reads a scenario. What the editor can show (players' life, permanents, `put` actions) becomes an
     * editable situation; anything else (board-mode casts, a prelude, hands, graveyards, ...) keeps the
     * whole scenario as `raw`, so it still runs exactly as written.
     */
    fun parse(json: String): Situation {
        val root = JsonParser.parseString(json).asJsonObject
        require(root.get("format")?.asString == FORMAT) { "not a $FORMAT scenario" }
        val name = root.get("name")?.asString ?: ""
        val description = root.get("description")?.asString ?: ""
        val life = mutableMapOf("A" to 20, "B" to 20)
        val board = mutableListOf<BoardCard>()
        // Any top-level field or action feature the editor cannot write back sets `editable = false`; the scenario
        // is then kept as text (`raw`) and runs exactly as written, but cannot be edited.
        var editable = root.keySet().all { it in setOf("format", "name", "description", "players", "actions", "options", "expect", "turn", "choices", "forgeCommit") }
        // only what the editor writes back: the active player, and no options other than ours
        if (root.getAsJsonObject("turn")?.keySet()?.any { it != "active" } == true) editable = false
        val options = root.getAsJsonObject("options")
        if (options?.entrySet()?.any { (k, v) -> k != "boards" && !(k == "checkTiming" && !v.asBoolean) } == true) editable = false
        val players = root.getAsJsonArray("players") ?: JsonArray()
        val ids = players.mapNotNull { it.asJsonObject.get("id")?.asString }
        if (ids != PLAYERS) editable = false
        var auto = 0
        for (pe in players) {
            val p = pe.asJsonObject
            val pid = p.get("id")?.asString ?: continue
            p.get("life")?.let { life[pid] = it.asInt }
            for (key in p.keySet()) {
                if (key !in setOf("id", "life") && key !in ZONES) editable = false
            }
            for (zone in ZONES) for (ce in p.getAsJsonArray(zone) ?: JsonArray()) {
                if (ce.isJsonPrimitive) {
                    board += BoardCard(id = "b${++auto}", card = ce.asString, owner = pid, zone = zone)
                    continue
                }
                val c = ce.asJsonObject
                val card = c.get("card")?.asString
                val allowed = if (zone == "battlefield") setOf("id", "card", "tapped", "counters", "damage", "controller", "count", "summoningSick")
                else setOf("id", "card", "count")
                if (card == null || c.keySet().any { it !in allowed }) {
                    editable = false
                    continue
                }
                val count = c.get("count")?.asInt ?: 1
                repeat(count) { i ->
                    val id = c.get("id")?.asString?.let { if (count > 1) "$it${i + 1}" else it } ?: "b${++auto}"
                    board += BoardCard(
                        id = id, card = card, owner = pid, zone = zone,
                        controller = c.get("controller")?.asString ?: pid,
                        tapped = c.get("tapped")?.asBoolean ?: false,
                        damage = c.get("damage")?.asInt ?: 0,
                        counters = c.getAsJsonObject("counters")?.entrySet()?.associate { it.key to it.value.asInt } ?: emptyMap(),
                    )
                }
            }
        }
        val active = root.getAsJsonObject("turn")?.get("active")?.asString ?: "A"
        val stack = mutableListOf<StackItem>()
        var uid = 1L
        val idMap = mutableMapOf<String, String>() // scenario action id -> our "s<uid>"
        for (ae in root.getAsJsonArray("actions") ?: JsonArray()) {
            val a = ae.asJsonObject
            val cast = a.has("cast")
            // an ability activated from a permanent on the board, by its id
            val activated = a.get("activate")?.takeIf { it.isJsonPrimitive }?.asString?.let { id -> board.firstOrNull { it.id == id && it.onBattlefield } }
            val card = activated?.card ?: (a.get("put") ?: a.get("cast"))?.takeIf { it.isJsonPrimitive }?.asString
            if (card == null || (activated == null && board.any { it.id == card }) || (a.has("activate") && activated == null) ||
                (cast && (a.has("ability") || a.has("trigger") || !a.has("player")))) {
                editable = false
                continue
            }
            val kind = when {
                activated != null || a.has("ability") -> "ability"
                a.has("trigger") -> "trigger"
                else -> "spell"
            }
            val index = (a.get("ability") ?: a.get("trigger"))?.let { if (it.isJsonPrimitive && it.asJsonPrimitive.isNumber) it.asInt else if (it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) 1 else -1 }
                ?: if (activated != null) 1 else 0
            if (index < 0 || a.has("from") || a.has("count")) editable = false
            val item = StackItem(
                uid = uid,
                card = card,
                kind = kind,
                label = kind.replaceFirstChar { it.uppercase() },
                text = "",
                face = a.get("face")?.asString,
                alt = a.get("alt")?.asString,
                index = index.coerceAtLeast(0),
                controller = a.get("player")?.asString ?: activated?.controller ?: "A",
                targets = targetsOf(a.get("targets")),
                x = a.get("x")?.asInt,
                modes = a.getAsJsonArray("modes")?.mapNotNull { m -> m.asJsonPrimitive.takeIf { it.isNumber }?.asInt.also { if (it == null) editable = false } } ?: emptyList(),
                kicker = a.get("kicker")?.let { if (it.asJsonPrimitive.isBoolean) (if (it.asBoolean) 1 else 0) else it.asInt } ?: 0,
                costs = a.getAsJsonObject("costs")?.entrySet()?.associate { (k, v) -> k to (if (v.isJsonArray) v.asJsonArray.map { it.asString } else listOf(v.asString)) } ?: emptyMap(),
                cast = cast,
                source = activated?.id,
            )
            a.get("id")?.asString?.let { idMap[it] = item.id }
            stack.add(0, item)
            uid++
        }
        if (!editable) {
            return Situation(name = name, description = description, life = life, raw = json, nextUid = uid)
        }
        // The stack was built by inserting each action at index 0, so it is already top first.
        // references to other actions use our ids; a card name referring to a stack spell, too
        val fixed = stack.map { item ->
            item.copy(targets = item.targets.map { part ->
                part.map { r ->
                    when {
                        r.startsWith("@") && idMap.containsKey(r.substring(1)) -> "@" + idMap.getValue(r.substring(1))
                        idMap.containsKey(r) -> "@" + idMap.getValue(r)
                        else -> r
                    }
                }
            })
        }
        return Situation(name = name, description = description, life = life, board = board, stack = fixed, activePlayer = active, nextUid = uid)
    }

    /**
     * Reads the `targets` of an action. The format allows a flat list (one target per part) or a list of
     * lists (several targets in a part); both become a list of parts.
     */
    private fun targetsOf(e: JsonElement?): List<List<String>> {
        if (e == null || !e.isJsonArray) return emptyList()
        val a = e.asJsonArray
        // a flat list is one target per part
        return if (a.all { it.isJsonPrimitive }) a.map { listOf(it.asString) } else a.map { part ->
            if (part.isJsonArray) part.asJsonArray.map { it.asString } else listOf(part.asString)
        }
    }

    /** `true`/`false` and numbers as JSON answers, everything else as strings. */
    fun answer(values: List<String>): JsonElement =
        if (values.size == 1) JsonPrimitive(values[0]) else JsonArray().also { a -> values.forEach { a.add(it) } }
}
