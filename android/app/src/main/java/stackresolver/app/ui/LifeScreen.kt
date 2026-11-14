// The life counter, the app's home screen: one coloured panel per player (2–6), laid out around a
// phone lying flat on the table, each turned to face its player. Tap the upper half of a panel for +1,
// the lower half for −1; hold for steps of 10. The hub in the middle opens the stack resolver and the
// menu (new game, players and starting life, dice and coin, history).
// State and rules of bookkeeping live in model/LifeGame.kt; this file only draws and forwards taps.
package stackresolver.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import stackresolver.app.AppViewModel
import stackresolver.app.model.LifeGame
import stackresolver.app.model.LifePlayer
import stackresolver.app.model.Seat
import stackresolver.app.model.StackLink
import kotlin.random.Random

/** Panel colours, indexed by [LifePlayer.color]. Muted, so the white numbers stay readable. */
val LifeColors = listOf(
    Color(0xFF2F5D9B), // blue
    Color(0xFFB4592A), // orange
    Color(0xFF2F7D52), // green
    Color(0xFF6E4AA6), // purple
    Color(0xFFA63A3A), // red
    Color(0xFF2B7F82), // teal
)

/** How long a running total ("−3") stays next to the life before it goes into the history. */
private const val COMMIT_AFTER_MS = 2000L

/** Holding a half repeats in steps of 10, after this delay and then at this interval. */
private const val HOLD_START_MS = 500L
private const val HOLD_REPEAT_MS = 450L

/** The life counter screen (the app's home screen). */
@Composable
fun LifeScreen(vm: AppViewModel) {
    // `vm.life` is Compose state: reading it here subscribes this function, so every life change redraws the panels.
    val game = vm.life
    // Keep the screen on while the counter is shown (a phone on the table must not lock mid-game).
    // View.keepScreenOn sets FLAG_KEEP_SCREEN_ON on the window while this view is attached.
    val view = LocalView.current
    // DisposableEffect runs its block when the screen appears and `onDispose` when it leaves (the key `Unit` never changes,
    // so it runs once per appearance): a set-up with a matching clean-up, here the keep-screen-on flag.
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // which dialog is open (null = none); local screen state, not worth keeping in the view model
    var dialog by remember { mutableStateOf<LifeDialog?>(null) }

    // BoxWithConstraints gives the size of the area (`maxHeight`), which the hub's position is computed from.
    // `systemBarsPadding` keeps the panels clear of the status and navigation bars.
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        // the trailing lambda draws one panel; SeatGrid decides where each goes (from LifeGame.layout) and passes a size modifier
        SeatGrid(game) { seat, mod -> Panel(vm, seat, game.players[seat], game.pending[seat], game.layout.seats[seat], mod) }
        // The hub sits on the border between two rows nearest the middle, so it never covers a life
        // total (with 3 rows, the exact middle would be the centre of the middle row's panels).
        val rows = game.layout.rows
        val border = (rows + 1) / 2
        Hub(
            modifier = Modifier.align(Alignment.TopCenter).offset(y = maxHeight * border / rows - 24.dp),
            onStack = {
                // With two players there is nothing to ask; with more, pick who plays A and B.
                if (game.players.size == 2) vm.openStack(StackLink(0, 1)) else dialog = LifeDialog.WHO
            },
            onMenu = { dialog = it },
        )
    }

    // An exhaustive `when` on the enum (plus null): Kotlin refuses to compile if a dialog is added and not handled here.
    when (dialog) {
        LifeDialog.WHO -> WhoDialog(game, onDismiss = { dialog = null }) { link -> dialog = null; vm.openStack(link) }
        LifeDialog.PLAYERS -> PlayersDialog(game, onDismiss = { dialog = null }, onApply = { count, start, names ->
            if (count != game.players.size || start != game.startingLife) vm.lifeSetup(count, start)
            names.forEachIndexed { i, n -> if (i < count) vm.lifeRename(i, n) }
            dialog = null
        })
        LifeDialog.DICE -> DiceDialog(onDismiss = { dialog = null })
        LifeDialog.HISTORY -> HistoryDialog(game, onDismiss = { dialog = null })
        LifeDialog.NEW_GAME -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("New game?") },
            text = { Text("Everyone goes back to ${game.startingLife} life and the history is cleared.") },
            confirmButton = { TextButton(onClick = { vm.lifeNewGame(); dialog = null }) { Text("New game") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        null -> {}
    }
}

/** The dialogs the hub can open. */
private enum class LifeDialog { WHO, PLAYERS, DICE, HISTORY, NEW_GAME }

// Rows are `Column` children with `weight(1f)` (equal height); within a row each panel's `weight` is its column span, so a
// seat that spans two columns is twice as wide.
/** Lays the panels out on the grid of [LifeGame.layout]: rows of equal height, cells of equal width. */
@Composable
private fun SeatGrid(game: LifeGame, panel: @Composable (seat: Int, modifier: Modifier) -> Unit) {
    val layout = game.layout
    Column(Modifier.fillMaxSize()) {
        for (row in 0 until layout.rows) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                // the seats of this row, left to right; a seat spanning two columns takes twice the width
                layout.seats.withIndex().filter { it.value.row == row }.sortedBy { it.value.col }.forEach { (seat, s) ->
                    panel(seat, Modifier.weight(s.colSpan.toFloat()).fillMaxSize())
                }
            }
        }
    }
}

/** One player's panel, turned to face its player. */
@Composable
private fun Panel(vm: AppViewModel, seat: Int, player: LifePlayer, pending: Int?, place: Seat, modifier: Modifier) {
    // (LaunchedEffect(pending): the block restarts every time `pending` changes, so each tap postpones the commit; if the
    // composable leaves the screen first, the block is cancelled.)
    // Commit the running total 2 s after the last change: the effect restarts whenever it changes.
    LaunchedEffect(pending) {
        if (pending != null) {
            delay(COMMIT_AFTER_MS)
            vm.lifeCommit(seat)
        }
    }
    Box(
        modifier.padding(3.dp).clip(RoundedCornerShape(18.dp)).background(LifeColors[player.color % LifeColors.size])
            .semantics { contentDescription = "${player.name}, ${player.life} life" },
    ) {
        // turns the face (texts and touch areas) by the seat's quarter turns; see rotateQuarterTurns below
        Box(Modifier.fillMaxSize().rotateQuarterTurns(place.quarterTurns)) {
            PanelFace(player, pending, onDelta = { vm.lifeAdjust(seat, it) })
        }
    }
}

/** The panel as its player sees it: name on top, the life in the middle, + and − halves. */
@Composable
private fun PanelFace(player: LifePlayer, pending: Int?, onDelta: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The number fills about 45% of the panel's height, but never more than a third of its width.
        // `.sp` here turns a plain number into a text size; the life number scales with the panel so it stays readable at 2 or 6 players
        val lifeSize = minOf(maxHeight.value * 0.45f, maxWidth.value * 0.33f).sp
        Column(Modifier.fillMaxSize()) {
            HalfButton(+1, "${player.name}: gain 1 life", Modifier.weight(1f).fillMaxWidth(), onDelta)
            HalfButton(-1, "${player.name}: lose 1 life", Modifier.weight(1f).fillMaxWidth(), onDelta)
        }
        // Drawn over the two halves; texts have no touch handling, so taps go through to the halves.
        // top left: the hub in the middle of the screen covers the top centre of the panels next to it
        Text(player.name, Modifier.align(Alignment.TopStart).padding(top = 10.dp, start = 16.dp), color = Color.White.copy(alpha = 0.85f),
            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text("+", Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 16.dp), color = Color.White.copy(alpha = 0.35f), fontSize = 26.sp)
        Text("−", Modifier.align(Alignment.BottomEnd).padding(bottom = 8.dp, end = 16.dp), color = Color.White.copy(alpha = 0.35f), fontSize = 26.sp)
        Box(Modifier.align(Alignment.Center)) {
            Text("${player.life}", color = Color.White, fontSize = lifeSize, fontWeight = FontWeight.Bold)
            if (pending != null) {
                // the running total, just right of the number, red for a loss and green for a gain
                Text(
                    if (pending > 0) "+$pending" else "−${-pending}",
                    // A custom `layout` modifier: measure the label normally, but report a size of 0 x 0 and place it 8 dp to the right of
                    // its slot, so the running total hangs beside the life number without moving the number.
                    Modifier.align(Alignment.TopEnd).layout { m, c ->
                        // placed outside the number's box (to its right), without changing the box's size
                        val p = m.measure(c)
                        layout(0, 0) { p.place(8.dp.roundToPx(), 0) }
                    }.clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.35f)).padding(horizontal = 8.dp, vertical = 2.dp),
                    color = if (pending > 0) Color(0xFF9EF0C2) else Color(0xFFFFB4A8), fontSize = 20.sp, fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * Half of a panel: a tap adds [sign] (±1); holding adds 10 × [sign] every [HOLD_REPEAT_MS] after
 * [HOLD_START_MS]. A hold does not also count as a tap.
 */
@Composable
private fun HalfButton(sign: Int, label: String, modifier: Modifier, onDelta: (Int) -> Unit) {
    // The gesture coroutine below lives across redraws; `rememberUpdatedState` makes it always call the newest `onDelta`
    // instead of the one captured when the gesture handler was started.
    val delta by rememberUpdatedState(onDelta)
    Box(
        modifier
            .semantics { contentDescription = label }
            // Raw touch handling. `awaitEachGesture` loops once per finger-down..up; `awaitFirstDown` suspends until a finger lands;
            // `launch` starts the "hold" timer in parallel; `waitForUpOrCancellation` suspends until the finger lifts. A quick tap
            // lifts before the timer fires (`repeated` is still false) and counts as one step; a hold fires the timer, and lifting
            // afterwards does not add a tap.
            .pointerInput(sign) {
                coroutineScope {
                    awaitEachGesture {
                        awaitFirstDown()
                        var repeated = false
                        // the repeat runs alongside, until the finger is lifted
                        val job = launch {
                            delay(HOLD_START_MS)
                            while (true) {
                                repeated = true
                                delta(10 * sign)
                                delay(HOLD_REPEAT_MS)
                            }
                        }
                        val up = waitForUpOrCancellation()
                        job.cancel()
                        if (!repeated && up != null) delta(sign)
                    }
                }
            },
    )
}

/**
 * Turns the content by [quarterTurns] × 90° clockwise. For a quarter or three-quarter turn the
 * content is measured with width and height swapped, so a tall cell holds a wide, sideways panel.
 */
fun Modifier.rotateQuarterTurns(quarterTurns: Int): Modifier {
    // a modulo that is never negative (Kotlin's `%` can give a negative result)
    val q = ((quarterTurns % 4) + 4) % 4
    if (q == 0) return this
    return this.layout { measurable, c ->
        val swap = q % 2 == 1
        // for a sideways panel the available width and height trade places (a tall cell holds a wide panel turned on its side)
        val inner = if (swap) Constraints(c.minHeight, c.maxHeight, c.minWidth, c.maxWidth) else c
        val p = measurable.measure(inner)
        val w = if (swap) p.height else p.width
        val h = if (swap) p.width else p.height
        layout(w, h) {
            // (`placeWithLayer { rotationZ = ... }` draws the already measured content rotated; touches are rotated with it)
            // centre, then rotate around the centre (a graphics layer also turns touch input)
            p.placeWithLayer((w - p.width) / 2, (h - p.height) / 2) { rotationZ = 90f * q }
        }
    }
}

/** The middle of the table: the menu and the button that opens the stack resolver. */
@Composable
private fun Hub(modifier: Modifier, onStack: () -> Unit, onMenu: (LifeDialog) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            Box(
                Modifier.size(48.dp).clip(CircleShape).background(Palette.Surface).border(2.dp, Color.Black, CircleShape)
                    .clickable { open = true }.semantics { contentDescription = "Life counter menu" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Default.MoreVert, contentDescription = null, tint = Palette.Text) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                // a local helper that builds one menu row; it closes the menu, then opens the chosen dialog
                val item = @Composable { label: String, d: LifeDialog ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onMenu(d) })
                }
                item("New game", LifeDialog.NEW_GAME)
                item("Players and starting life", LifeDialog.PLAYERS)
                item("Dice and coin", LifeDialog.DICE)
                item("History", LifeDialog.HISTORY)
            }
        }
        Box(
            Modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(Palette.Accent).border(2.dp, Color.Black, RoundedCornerShape(24.dp))
                .clickable(onClick = onStack).padding(horizontal = 18.dp).semantics { contentDescription = "Open the stack resolver" },
            contentAlignment = Alignment.Center,
        ) { Text("Stack", color = Palette.OnAccent, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
    }
}

/** More than two players: which two are involved in the stack (the engine supports two). */
@Composable
private fun WhoDialog(game: LifeGame, onDismiss: () -> Unit, onOpen: (StackLink) -> Unit) {
    val start = game.linkOrDefault()
    // `mutableIntStateOf`: a state holder specialised for Int (avoids boxing); `by` makes it read and write like a variable
    var a by remember { mutableIntStateOf(start.a) }
    var b by remember { mutableIntStateOf(start.b) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Who is involved?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("The rules engine resolves a stack between two players.", color = Palette.Muted, fontSize = 13.sp)
                SectionLabel("Player A (usually whose turn it is)")
                SeatChoice(game, a) { a = it; if (b == it) b = game.players.indices.first { i -> i != it } }
                SectionLabel("Player B (the opponent)")
                SeatChoice(game, b, disabled = a) { b = it }
            }
        },
        confirmButton = { TextButton(onClick = { onOpen(StackLink(a, b)) }) { Text("Open the stack") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One chip per player; [disabled] is the seat already taken by the other role. */
@Composable
private fun SeatChoice(game: LifeGame, selected: Int, disabled: Int? = null, onPick: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        game.players.chunked(2).forEachIndexed { r, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEachIndexed { k, p ->
                    val i = r * 2 + k
                    Segment(p.name, on = i == selected, color = LifeColors[p.color % LifeColors.size], modifier = Modifier.weight(1f)) {
                        if (i != disabled) onPick(i)
                    }
                }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

/** Number of players, starting life and names. Changing the first two starts a new game. */
@Composable
private fun PlayersDialog(game: LifeGame, onDismiss: () -> Unit, onApply: (count: Int, start: Int, names: List<String>) -> Unit) {
    var count by remember { mutableIntStateOf(game.players.size) }
    var start by remember { mutableIntStateOf(game.startingLife) }
    // one editable name per possible seat (six), so changing the player count does not lose a typed name
    val names = remember { androidx.compose.runtime.mutableStateListOf(*Array(LifeGame.MAX_PLAYERS) { i -> game.players.getOrNull(i)?.name ?: "Player ${i + 1}" }) }
    // changing the number of players or the starting life starts a new game; renaming alone does not
    val resets = count != game.players.size || start != game.startingLife
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Players") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("Number of players")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in LifeGame.MIN_PLAYERS..LifeGame.MAX_PLAYERS) {
                        Segment("$n", on = n == count, color = Palette.Accent, modifier = Modifier.weight(1f)) { count = n }
                    }
                }
                SectionLabel("Starting life")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (v in listOf(20, 30, 40)) Segment("$v", on = v == start, color = Palette.Accent, modifier = Modifier.weight(1f)) { start = v }
                }
                Stepper(start, { start = it.coerceIn(1, 999) }, min = 1, label = "Custom")
                SectionLabel("Names")
                for (i in 0 until count) {
                    OutlinedTextField(names[i], { names[i] = it.take(24) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                if (resets) Text("This starts a new game.", color = Palette.Muted, fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton(onClick = { onApply(count, start, names.take(count)) }) { Text(if (resets) "Start new game" else "Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A coin flip and dice. Random numbers come from the platform's generator; nothing Magic-specific. */
@Composable
private fun DiceDialog(onDismiss: () -> Unit) {
    var result by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dice and coin") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(result ?: "Tap to roll", fontSize = if (result == null) 16.sp else 30.sp, fontWeight = FontWeight.Bold,
                    color = Palette.Text, modifier = Modifier.semantics { contentDescription = "Result: ${result ?: "none"}" })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Segment("Coin", on = false, color = Palette.Accent, modifier = Modifier.weight(1f)) {
                        result = if (Random.nextBoolean()) "Heads" else "Tails"
                    }
                    Segment("d6", on = false, color = Palette.Accent, modifier = Modifier.weight(1f)) { result = "d6: ${Random.nextInt(1, 7)}" }
                    Segment("d20", on = false, color = Palette.Accent, modifier = Modifier.weight(1f)) { result = "d20: ${Random.nextInt(1, 21)}" }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** The committed life changes, newest first. */
@Composable
private fun HistoryDialog(game: LifeGame, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("History") },
        text = {
            if (game.history.isEmpty()) {
                Text("No life changes yet.", color = Palette.Muted)
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(game.history.asReversed()) { e ->
                        val p = game.players.getOrNull(e.seat)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Dot(LifeColors[(p?.color ?: 0) % LifeColors.size], 10.dp)
                            Text("${p?.name ?: "?"}: ${if (e.delta > 0) "+${e.delta}" else "−${-e.delta}"} → ${e.lifeAfter}",
                                color = if (e.delta < 0) Palette.Loss else Palette.Gain, fontSize = 15.sp)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
