// The life counter's state (the app's home screen): players, life totals, history, where each
// player's panel sits on the phone, and the link between two seats and the stack resolver's players
// A and B. Plain Kotlin, no Android classes, so it is unit-tested on the JVM (LifeGameTest).
// Used by AppViewModel (which saves it to life.json) and drawn by ui/LifeScreen.kt.
package stackresolver.app.model

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** One player at the table. [color] is an index into the life counter's palette (0 until [LifeGame.COLORS]). */
data class LifePlayer(val name: String, val life: Int, val color: Int)

/** One committed life change in the history: [seat] changed by [delta] and ended at [lifeAfter]. */
data class LifeEvent(val seat: Int, val delta: Int, val lifeAfter: Int)

/**
 * Where one player's panel goes, for a phone lying flat in the middle of the table: a cell of a grid
 * ([row], [col], spanning [colSpan] columns) and how far the panel is turned so its player reads it
 * upright: [quarterTurns] × 90° clockwise (0 = for the player at the bottom edge, 2 = upside down for
 * the top edge, 1 = for a player sitting on the left, 3 = on the right).
 */
data class Seat(val row: Int, val col: Int, val colSpan: Int, val quarterTurns: Int)

/** The grid of panels: [rows] × [cols] cells, one [Seat] per player, in player order. */
data class SeatLayout(val rows: Int, val cols: Int, val seats: List<Seat>)

/**
 * Which two seats play the stack resolver's players: [a] is "A" (usually the player whose turn it is)
 * and [b] is "B". The engine supports two players, so with more at the table the user picks two.
 */
data class StackLink(val a: Int, val b: Int) {
    /** The seat that plays the resolver's player `"A"` or `"B"`. */
    fun seatOf(player: String): Int = if (player == "A") a else b
}

/**
 * The life counter. Immutable: every change returns a new game, which the view model stores in a
 * Compose state (so the screen redraws) and saves.
 *
 * A change is shown as a running total ("−3") next to the life for a moment before it goes into the
 * history: [pending] holds those running totals per seat; [commit] moves one into [history]. That way
 * five quick taps become one history line "−5" instead of five lines "−1".
 */
data class LifeGame(
    val players: List<LifePlayer> = defaultPlayers(2, 20),
    val startingLife: Int = 20,
    val history: List<LifeEvent> = emptyList(),
    val pending: Map<Int, Int> = emptyMap(),
    val link: StackLink? = null,
) {
    /** The panels' arrangement for this number of players. */
    val layout: SeatLayout get() = seatLayout(players.size)

    /** Adds [delta] to a seat's life now; the running total is kept in [pending] until [commit]. */
    fun adjust(seat: Int, delta: Int): LifeGame {
        if (seat !in players.indices || delta == 0) return this
        val p = players[seat]
        // `coerceIn` clamps the total into [MIN_LIFE, MAX_LIFE]; `applied` is what really changed after clamping.
        val life = (p.life + delta).coerceIn(MIN_LIFE, MAX_LIFE)
        val applied = life - p.life
        if (applied == 0) return this
        // `run` is the running total of this burst of taps; it cancels out (+3 then -3) when it returns to zero.
        val run = (pending[seat] ?: 0) + applied
        return copy(
            players = players.mapIndexed { i, q -> if (i == seat) q.copy(life = life) else q },
            pending = if (run == 0) pending - seat else pending + (seat to run),
        )
    }

    /** Puts a seat's running total into the history (called ~2 s after its last change). */
    fun commit(seat: Int): LifeGame {
        val d = pending[seat] ?: return this
        return copy(
            // `takeLast` drops the oldest entries beyond MAX_HISTORY.
            history = (history + LifeEvent(seat, d, players[seat].life)).takeLast(MAX_HISTORY),
            pending = pending - seat,
        )
    }

    // `fold` starts from this game and applies `commit` once per seat that has a running total.
    /** Commits every running total (before a new game, or before saving to the stack). */
    fun commitAll(): LifeGame = pending.keys.fold(this) { g, seat -> g.commit(seat) }

    /** A new game with the same players: everyone back to the starting life, empty history. */
    fun newGame(): LifeGame = copy(
        players = players.map { it.copy(life = startingLife) },
        history = emptyList(),
        pending = emptyMap(),
    )

    /**
     * Changes the number of players and the starting life, then starts a new game. Existing players
     * keep their names and colours; new ones get the defaults. The stack link is dropped if one of its
     * seats no longer exists.
     */
    fun setup(count: Int, startingLife: Int): LifeGame {
        val n = count.coerceIn(MIN_PLAYERS, MAX_PLAYERS)
        val life = startingLife.coerceIn(1, MAX_LIFE)
        val defaults = defaultPlayers(n, life)
        return LifeGame(
            players = List(n) { i -> (players.getOrNull(i) ?: defaults[i]).copy(life = life) },
            startingLife = life,
            link = link?.takeIf { it.a < n && it.b < n },
        )
    }

    /** Renames a player (a blank name goes back to "Player N"). */
    fun rename(seat: Int, name: String): LifeGame = copy(
        players = players.mapIndexed { i, p -> if (i == seat) p.copy(name = name.trim().ifBlank { "Player ${i + 1}" }) else p },
    )

    /**
     * The seats to use for the stack resolver: the saved link, else seats 0 and 1 (with two players
     * that is simply the bottom player as A and the top player as B).
     */
    fun linkOrDefault(): StackLink = link?.takeIf { it.a in players.indices && it.b in players.indices && it.a != it.b }
        ?: StackLink(0, 1)

    /** The life totals of the linked seats as the resolver's players: `{"A": 20, "B": 17}`. */
    fun lifeFor(link: StackLink): Map<String, Int> = mapOf("A" to players[link.a].life, "B" to players[link.b].life)

    /**
     * Applies what a resolved stack did to life totals: [deltas] per resolver player ("A" → −3) are
     * added to the linked seats, each as one history line. Deltas rather than final totals, so a life
     * change made on the counter while the stack was open is not lost.
     */
    fun applyStack(link: StackLink, deltas: Map<String, Int>): LifeGame {
        var g = commitAll()
        for ((player, d) in deltas) {
            if (player != "A" && player != "B") continue
            g = g.adjust(link.seatOf(player), d).commit(link.seatOf(player))
        }
        return g
    }

    /** The game as JSON text (saved as life.json). */
    fun toJson(): String {
        val o = JsonObject()
        o.addProperty("format", "stack-life/1")
        o.addProperty("startingLife", startingLife)
        // `apply { }` runs a block on the new object (inside it, `add` means this JsonArray's `add`); the file is
        // hand-built JSON (format "stack-life/1") rather than reflection, so it stays readable and stable.
        o.add("players", JsonArray().apply {
            for (p in players) add(JsonObject().apply {
                addProperty("name", p.name); addProperty("life", p.life); addProperty("color", p.color)
            })
        })
        o.add("history", JsonArray().apply {
            for (e in history) add(JsonArray().apply { add(e.seat); add(e.delta); add(e.lifeAfter) })
        })
        link?.let { o.add("link", JsonArray().apply { add(it.a); add(it.b) }) }
        return o.toString()
    }

    companion object {
        // Limits of the setup screen: players at the table, and how far a life total may go (it can go negative).
        const val MIN_PLAYERS = 2
        const val MAX_PLAYERS = 6
        /** Number of player colours in the UI's palette. */
        const val COLORS = 6
        const val MIN_LIFE = -999
        const val MAX_LIFE = 9999
        // The history keeps the last 500 changes so the saved file stays small.
        private const val MAX_HISTORY = 500

        /** "Player 1" … "Player n", all at [life], colours in order. */
        fun defaultPlayers(n: Int, life: Int): List<LifePlayer> = List(n) { i -> LifePlayer("Player ${i + 1}", life, i % COLORS) }

        /**
         * Reads a game written by [toJson]. Pending running totals are not saved (they are committed
         * before saving). Throws on text that is not a life game.
         */
        fun fromJson(text: String): LifeGame {
            val o = JsonParser.parseString(text).asJsonObject
            require(o.get("format")?.asString == "stack-life/1") { "not a life counter file" }
            // `.mod(COLORS)` (always non-negative) keeps a damaged colour index inside the palette.
            val players = o.getAsJsonArray("players").map { e ->
                val p = e.asJsonObject
                LifePlayer(p.get("name").asString, p.get("life").asInt, p.get("color").asInt.mod(COLORS))
            }
            require(players.size in MIN_PLAYERS..MAX_PLAYERS) { "bad number of players" }
            val history = o.getAsJsonArray("history")?.map { e ->
                val a = e.asJsonArray
                LifeEvent(a[0].asInt, a[1].asInt, a[2].asInt)
            } ?: emptyList()
            val link = o.getAsJsonArray("link")?.let { StackLink(it[0].asInt, it[1].asInt) }
            return LifeGame(players, o.get("startingLife").asInt, history.filter { it.seat in players.indices }, emptyMap(),
                link?.takeIf { it.a in players.indices && it.b in players.indices })
        }

        /**
         * The panels for [n] players around a phone lying flat (as common life-counter apps do):
         * - 2: one above the other, the top one upside down, facing each other;
         * - 4 and 6: two columns, the left column turned towards a player on the left, the right
         *   column towards a player on the right;
         * - 3 and 5: the same two columns plus one panel across the bottom.
         *
         * Player order goes clockwise round the table, seen from above: for 2 players bottom then top;
         * otherwise (the bottom panel first, if any), the left column from bottom to top, then the
         * right column from top to bottom.
         */
        fun seatLayout(n: Int): SeatLayout {
            require(n in MIN_PLAYERS..MAX_PLAYERS) { "2 to 6 players" }
            if (n == 2) return SeatLayout(2, 1, listOf(Seat(1, 0, 1, 0), Seat(0, 0, 1, 2)))
            // Seats are numbered clockwise as seen from above; rows count from the top, `col` from the left.
            val bottom = n % 2 == 1          // odd: one panel across the bottom
            val perColumn = n / 2
            val rows = perColumn + if (bottom) 1 else 0
            val seats = mutableListOf<Seat>()
            if (bottom) seats += Seat(rows - 1, 0, 2, 0)
            for (k in 0 until perColumn) seats += Seat(perColumn - 1 - k, 0, 1, 1) // left column, bottom → top
            for (k in 0 until perColumn) seats += Seat(k, 1, 1, 3)                 // right column, top → bottom
            return SeatLayout(rows, 2, seats)
        }
    }
}
