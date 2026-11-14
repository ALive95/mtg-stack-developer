package stackresolver.app.model

// The situation the user is building: the stack (top first) and the optional board around it.
// Plain Kotlin, no Android classes, so it is tested on the JVM against the real engine
// (see android/app/src/test).
//
// Used by: AppViewModel (holds the current Situation), ScenarioJson (turns it into scenario JSON),
// Editing (rules for new items and targets) and every screen in ui/ (they only read it).
// Everything here is immutable: an "edit" builds a new Situation with `copy(...)` and the view model
// swaps it in, which is what makes the screen update (see docs/guide/04-android-and-compose.md).

/** Player ids, in order. The format allows exactly two for now. */
val PLAYERS = listOf("A", "B")

/** The other player of the two: "A" gives "B" and anything else gives "A". */
fun other(player: String) = if (player == "A") "B" else "A"

/**
 * Something on the stack, entered by the user: a spell, an activated ability or a triggered
 * ability of a card, already cast or activated (scenario `put`).
 *
 * @param index   1-based ability or trigger number (scenario `ability`/`trigger`); 0 for spells
 * @param targets one list of references per targeting part ("A", a board id, "@s3", "?")
 * @param modes   chosen modes, 1-based, in ascending order
 * @param costs   paid objects the effect looks at ("sacrifice" → board ids), as the engine asks for them
 * @param source  for an activated ability: the permanent on the board it is activated from (scenario
 *                `activate`), so its costs are paid now (sacrificing it can trigger a Blood Artist);
 *                `null`: put on the stack from a copy outside the game, costs already paid
 * @param cast    a spell cast for real (scenario `cast`) rather than put on the stack as already cast:
 *                the permanents on the board see it being cast, so their triggers (Young Pyromancer,
 *                "whenever an opponent casts") go on the stack above it
 */
data class StackItem(
    val uid: Long,
    val card: String,
    val kind: String,
    val label: String,
    val text: String,
    val face: String? = null,
    val alt: String? = null,
    val index: Int = 0,
    val controller: String = "A",
    val targets: List<List<String>> = emptyList(),
    val x: Int? = null,
    val modes: List<Int> = emptyList(),
    val kicker: Int = 0,
    val costs: Map<String, List<String>> = emptyMap(),
    val cast: Boolean = false,
    val source: String? = null,
) {
    /** The scenario id of this object: its action id and the instance id of its card. */
    val id: String get() = "s$uid"

    /** How other stack objects refer to it. */
    val ref: String get() = "@$id"

    /** True for a spell (as opposed to an ability, a trigger or a copy). */
    val isSpell: Boolean get() = kind == "spell"
}

/** Zones the board editor shows, besides the stack. */
val ZONES = listOf("battlefield", "hand", "graveyard", "exile")

/**
 * A card in a player's zone before anything resolves: usually a permanent on the battlefield, or a
 * known card in a hand, graveyard or exile (a target for Deathrite Shaman, a card to discard).
 * Tapped, counters, damage and controller only apply on the battlefield.
 */
data class BoardCard(
    val id: String,
    val card: String,
    val owner: String,
    val controller: String = owner,
    val tapped: Boolean = false,
    val counters: Map<String, Int> = emptyMap(),
    val damage: Int = 0,
    val zone: String = "battlefield",
) {
    /** Number of +1/+1 counters (0 if none); shown on the card as a power/toughness bonus. */
    val plusCounters: Int get() = counters["+1/+1"] ?: 0

    /** True if the card is a permanent (zone "battlefield"), false in a hand, graveyard or exile. */
    val onBattlefield: Boolean get() = zone == "battlefield"
}

/**
 * Everything the user entered. `raw` is set for an imported scenario that uses features the
 * editor does not show (board mode casts, a prelude, cards in hand, ...): it then runs as is and
 * the stack can only be looked at, not edited.
 */
data class Situation(
    val name: String = "",
    val description: String = "",
    val life: Map<String, Int> = mapOf("A" to 20, "B" to 20),
    val board: List<BoardCard> = emptyList(),
    val stack: List<StackItem> = emptyList(),
    val activePlayer: String = "A",
    val raw: String? = null,
    val nextUid: Long = 1,
) {
    /** True if the editor can show and change this situation (see `raw`). */
    val editable: Boolean get() = raw == null

    /** Nothing entered at all: no stack, no board, no imported scenario. */
    val isEmpty: Boolean get() = stack.isEmpty() && board.isEmpty() && raw == null

    /** The stack item with this uid, or `null`. */
    fun item(uid: Long): StackItem? = stack.firstOrNull { it.uid == uid }

    /** The board card with this id ("b1", ...), or `null`. */
    fun boardCard(id: String): BoardCard? = board.firstOrNull { it.id == id }

    /** Items below `uid` on the stack (they were there first, so they can be its targets). */
    fun below(uid: Long): List<StackItem> {
        val i = stack.indexOfFirst { it.uid == uid }
        return if (i < 0) emptyList() else stack.drop(i + 1)
    }

    /** Puts a new item on top of the stack. */
    fun push(make: (uid: Long) -> StackItem): Situation {
        // `make` receives the next free uid, so the caller never has to count uids itself.
        // The stack list is top first, so the new item goes at the front.
        val item = make(nextUid)
        return copy(stack = listOf(item) + stack, nextUid = nextUid + 1)
    }

    /** Replaces one item by `change(item)`; everything else stays as it is. */
    fun update(uid: Long, change: (StackItem) -> StackItem): Situation =
        copy(stack = stack.map { if (it.uid == uid) change(it) else it })

    /** Removes an item, and every target that pointed at it. */
    fun remove(uid: Long): Situation {
        val ref = "@s$uid"
        return copy(stack = stack.filter { it.uid != uid }.map { it.withoutTarget(ref) })
    }

    /**
     * Moves an item to another position (0 = top). Targets that would now point at an object
     * above (put later) are cleared, since a spell can only target what was already there.
     */
    fun move(uid: Long, toIndex: Int): Situation {
        val from = stack.indexOfFirst { it.uid == uid }
        if (from < 0) return this
        val list = stack.toMutableList()
        val item = list.removeAt(from)
        list.add(toIndex.coerceIn(0, list.size), item)
        val fixed = list.mapIndexed { i, it ->
            val above = list.take(i).map { a -> a.ref }.toSet()
            it.copy(targets = it.targets.map { part -> part.filter { r -> r !in above } })
        }
        return copy(stack = fixed)
    }

    /**
     * Adds a card to a player's zone and gives it the first free id "b1", "b2", ... (ids are what
     * targets and abilities refer to, so they must be unique and are never renumbered).
     */
    fun addBoardCard(card: String, owner: String, zone: String = "battlefield"): Situation {
        var n = 1
        val ids = board.map { it.id }.toSet()
        while ("b$n" in ids) n++
        return copy(board = board + BoardCard(id = "b$n", card = card, owner = owner, zone = zone))
    }

    /** Permanents (cards on the battlefield) only. */
    val permanents: List<BoardCard> get() = board.filter { it.onBattlefield }

    /** Replaces one board card by `change(card)`. */
    fun updateBoard(id: String, change: (BoardCard) -> BoardCard): Situation =
        copy(board = board.map { if (it.id == id) change(it) else it })

    /**
     * Removes a card from the board and cleans up what pointed at it: targets, paid costs and the
     * "activated from" source of stack items.
     */
    fun removeBoardCard(id: String): Situation =
        copy(
            board = board.filter { it.id != id },
            stack = stack.map { item ->
                item.withoutTarget(id).copy(
                    costs = item.costs.mapValues { (_, v) -> v - id }.filterValues { it.isNotEmpty() },
                    source = item.source.takeIf { it != id },
                )
            },
        )

    /** The same situation with this player's life total set. */
    fun withLife(player: String, value: Int): Situation = copy(life = life + (player to value))
}

// An extension function on StackItem (see guide chapter 01): drops `ref` from every target list,
// returning the same object when it was not a target.
private fun StackItem.withoutTarget(ref: String): StackItem =
    if (targets.none { ref in it }) this else copy(targets = targets.map { part -> part.filter { it != ref } })
