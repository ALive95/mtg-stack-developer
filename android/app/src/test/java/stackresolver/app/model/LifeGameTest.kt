// Tests of the life counter's model (model/LifeGame.kt): changes and their history, new games and
// setup, the seat layout for 2–6 players, saving and loading, and the link with the stack resolver.
// No engine needed: these are plain Kotlin tests.
package stackresolver.app.model

import org.testng.Assert.assertEquals
import org.testng.Assert.assertNull
import org.testng.Assert.assertTrue
import org.testng.annotations.Test

/** The life counter's rules of bookkeeping (none of them are Magic rules). */
class LifeGameTest {

    @Test
    fun quickChangesBecomeOneHistoryLine() {
        var g = LifeGame()
        repeat(3) { g = g.adjust(1, -1) }
        assertEquals(g.players[1].life, 17)
        assertEquals(g.pending, mapOf(1 to -3))
        assertTrue(g.history.isEmpty(), "nothing committed yet")
        g = g.commit(1)
        assertEquals(g.history, listOf(LifeEvent(1, -3, 17)))
        assertTrue(g.pending.isEmpty())
    }

    @Test
    fun changesThatCancelOutLeaveNoHistory() {
        val g = LifeGame().adjust(0, -2).adjust(0, 2)
        assertTrue(g.pending.isEmpty())
        assertTrue(g.commit(0).history.isEmpty())
    }

    @Test
    fun newGameKeepsPlayersAndResetsLife() {
        val g = LifeGame().rename(0, "Lorenzo").adjust(0, -5).commitAll().newGame()
        assertEquals(g.players[0].name, "Lorenzo")
        assertEquals(g.players.map { it.life }, listOf(20, 20))
        assertTrue(g.history.isEmpty())
    }

    @Test
    fun setupKeepsNamesAndAddsDefaults() {
        val g = LifeGame().rename(1, "Anna").setup(4, 40)
        assertEquals(g.players.map { it.name }, listOf("Player 1", "Anna", "Player 3", "Player 4"))
        assertTrue(g.players.all { it.life == 40 })
        assertEquals(g.startingLife, 40)
        assertEquals(g.players.map { it.color }.toSet().size, 4, "each player has their own colour")
    }

    @Test
    fun blankNameGoesBackToTheDefault() {
        assertEquals(LifeGame().rename(1, "  ").players[1].name, "Player 2")
    }

    // every grid cell is covered by exactly one seat: no overlaps, no gaps, for 2 to 6 players
    @Test
    fun layoutCoversTheGridOncePerCell() {
        for (n in 2..6) {
            val l = LifeGame.seatLayout(n)
            assertEquals(l.seats.size, n)
            val cells = l.seats.flatMap { s -> (s.col until s.col + s.colSpan).map { c -> s.row to c } }
            assertEquals(cells.size, cells.toSet().size, "no overlap for $n players")
            assertEquals(cells.size, l.rows * l.cols, "no gap for $n players")
        }
    }

    @Test
    fun twoPlayersFaceEachOther() {
        val l = LifeGame.seatLayout(2)
        assertEquals(l.seats[0], Seat(1, 0, 1, 0), "player 1 at the bottom, upright")
        assertEquals(l.seats[1], Seat(0, 0, 1, 2), "player 2 at the top, upside down")
    }

    @Test
    fun fivePlayersHaveTwoColumnsAndOneAtTheBottom() {
        val l = LifeGame.seatLayout(5)
        assertEquals(l.rows, 3)
        assertEquals(l.seats[0], Seat(2, 0, 2, 0))
        // the side columns face the players on the left (1 quarter turn) and on the right (3)
        assertTrue(l.seats.filter { it.col == 0 && it.colSpan == 1 }.all { it.quarterTurns == 1 })
        assertTrue(l.seats.filter { it.col == 1 }.all { it.quarterTurns == 3 })
    }

    // saving and loading gives back an equal game (data classes compare by value); "Él" checks non-ASCII names
    @Test
    fun jsonRoundTrip() {
        val g = LifeGame().setup(3, 30).rename(2, "Él").adjust(2, -7).commitAll().copy(link = StackLink(2, 0))
        val back = LifeGame.fromJson(g.toJson())
        assertEquals(back, g)
    }

    @Test
    fun aLinkToAMissingSeatIsDropped() {
        val g = LifeGame().setup(4, 20).copy(link = StackLink(3, 1)).setup(2, 20)
        assertNull(g.link)
        assertEquals(g.linkOrDefault(), StackLink(0, 1))
    }

    @Test
    fun stackResultIsAppliedToTheLinkedSeats() {
        val link = StackLink(a = 2, b = 0)
        val g = LifeGame().setup(3, 20).adjust(0, -1) // a change still pending
        assertEquals(g.lifeFor(link), mapOf("A" to 20, "B" to 19))
        val after = g.applyStack(link, mapOf("A" to 2, "B" to -3))
        assertEquals(after.players.map { it.life }, listOf(16, 20, 22))
        assertEquals(after.history, listOf(LifeEvent(0, -1, 19), LifeEvent(2, 2, 22), LifeEvent(0, -3, 16)))
        assertTrue(after.pending.isEmpty())
    }
}
