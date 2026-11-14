package stackresolver.app.ui

// The stack resolver's main screen (reached from the life counter): header with both players' life and
// the menu, the visual stack (cards that overlap, drag to reorder, swipe to remove), the card search,
// the step card that says what the last step did, and the bottom bar with Resolve. It also hosts the
// other views of the same screen (the board editor in BoardView.kt, the animated table in
// table/TableView.kt) and the sheets (Sheets.kt).
// The screen holds no state of its own beyond a few visual details: everything real is in AppViewModel
// (`vm`). It reads `vm.situation` when editing and `vm.resolution` when resolving, and changes things
// only by calling `vm.` functions. For how to read the Compose code see the primer in CardViews.kt.

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import stackresolver.app.AppViewModel
import stackresolver.app.MainView
import stackresolver.app.SearchTarget
import stackresolver.app.UndoOffer
import stackresolver.app.engine.EngineHost
import stackresolver.app.model.StackObject
import stackresolver.app.model.Step
import stackresolver.app.model.lifeDelta
import stackresolver.core.CardCatalog.CardInfo
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

// PEEK: how much of each card shows above the next one in the overlapping stack; TOP_PAD: space above the first card.
private val PEEK = 58.dp
private val TOP_PAD = 16.dp

/** Main menu entries (top right). */
data class MenuActions(
    val onNew: () -> Unit,
    val onExamples: () -> Unit,
    val onSaved: () -> Unit,
    val onShare: () -> Unit,
    val onImport: () -> Unit,
    val onReport: () -> Unit,
    val onAbout: () -> Unit,
    val onLife: () -> Unit,
)

/**
 * The whole main screen. A `Box` stacks layers: the column (header, banner, the view, bottom bar), then the
 * sheets, then the Undo bar or the message on top. `statusBarsPadding`/`navigationBarsPadding` keep clear of
 * the system bars and `imePadding` lifts the layout above the keyboard.
 */
@Composable
fun MainScreen(vm: AppViewModel, menu: MenuActions) {
    Box(Modifier.fillMaxSize().background(Palette.Background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Header(vm, menu)
            EngineBanner(vm)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // `vm.view` decides which view fills the middle; reading it here makes this part redraw when it changes.
                when (vm.view) {
                    MainView.STACK -> StackArea(vm)
                    MainView.BOARD -> BoardView(vm)
                    MainView.TABLE -> if (vm.resolution != null) stackresolver.app.ui.table.TableView(vm) else StackArea(vm)
                }
                val r = vm.resolution
                // `r?.` is a null-safe call: while editing `r` is null and `step` becomes null too.
                val step = r?.lastStep
                // the table shows the step itself, so no step card there
                if (r != null && step != null && !vm.stepCardClosed && vm.query.isEmpty() && vm.view != MainView.TABLE) {
                    StepCard(vm, step, previous = if (r.shown >= 2) r.result.steps[r.shown - 2].stackAfter else r.result.stackBefore,
                        last = r.done, modifier = Modifier.align(Alignment.TopCenter))
                }
                if (vm.query.isNotBlank()) {
                    SearchResults(vm, Modifier.align(Alignment.BottomCenter))
                }
            }
            BottomBar(vm)
        }
        Sheets(vm)
        val undo = vm.undo
        // The Undo offer and a plain message share the same spot; the offer wins. `vm::undoRemove` is a reference to a function, passed like a lambda.
        if (undo != null) UndoBar(undo, onUndo = vm::undoRemove, onTimeout = { vm.dropUndo(undo) })
        else vm.message?.let { Toast(it) { vm.message = null } }
    }
}

// ---- header -----------------------------------------------------------------------------------------

// The top row: the two players' life (with the running change while resolving), a button to switch view, and the menu.
@Composable
private fun Header(vm: AppViewModel, menu: MenuActions) {
    // whether the drop-down menu is open: local to this composable, so it is not in the view model
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (p in listOf("A", "B")) {
            val r = vm.resolution
            val life = r?.life(p) ?: vm.situation.life[p] ?: 20
            val delta = r?.lifeDelta(p) ?: 0
            Row(
                Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(Palette.Surface)
                    .border(1.dp, Palette.Border, RoundedCornerShape(17.dp)).padding(horizontal = 11.dp)
                    // `semantics` describes the element for screen readers (TalkBack) and for `scripts/device.sh ui`, which reads these descriptions.
                    .semantics { contentDescription = "Player $p, $life life" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Dot(Palette.player(p), 8.dp)
                Text(p, fontWeight = FontWeight.Bold, color = Palette.Text)
                Text("$life", color = Palette.TextSoft)
                if (delta != 0) {
                    Text(if (delta > 0) "+$delta" else "$delta", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (delta < 0) Palette.Loss else Palette.Gain)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        // Editing: Stack <-> Board. Resolving: Table -> Stack -> Board -> Table. The label names the next view.
        // the button shows the name of the view it would switch to
        val next = when {
            vm.resolution == null -> if (vm.view == MainView.BOARD) MainView.STACK else MainView.BOARD
            vm.view == MainView.TABLE -> MainView.STACK
            vm.view == MainView.STACK -> MainView.BOARD
            else -> MainView.TABLE
        }
        HeaderButton(next.name.lowercase().replaceFirstChar { it.uppercase() }) { vm.view = next }
        Box {
            IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Menu", tint = Palette.Text) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                // a local helper that builds one menu row; it closes the menu and then runs the action
                val item = @Composable { label: String, action: () -> Unit ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
                }
                item("Life counter", menu.onLife)
                item("Resolve all", vm::resolveAll)
                item("New stack", menu.onNew)
                item("Examples", menu.onExamples)
                item("Saved stacks", menu.onSaved)
                item("Share as JSON", menu.onShare)
                item("Import JSON", menu.onImport)
                item("Report a wrong result", menu.onReport)
                item("About", menu.onAbout)
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color22))
}

// the thin divider line colour used under the header and above the bottom bar
private val Color22 = androidx.compose.ui.graphics.Color(0xFF222833)

/** The small button of the header (the view switch). */
@Composable
fun HeaderButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(Palette.SurfaceHigh)
            .border(1.dp, Palette.BorderStrong, RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Palette.Text)
    }
}

// A strip under the header while the engine unpacks and loads (a spinner and the step name), or a red one if it failed.
@Composable
private fun EngineBanner(vm: AppViewModel) {
    when (val s = vm.engine) {
        is EngineHost.State.Loading -> Row(
            Modifier.fillMaxWidth().background(Palette.Surface).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.Accent)
            Text("${s.what}…", color = Palette.Muted, fontSize = 13.sp)
        }
        is EngineHost.State.Failed -> Text(
            "The rules engine could not start: ${s.error}",
            Modifier.fillMaxWidth().background(Palette.DangerBg).padding(14.dp), color = Palette.DangerText, fontSize = 13.sp,
        )
        is EngineHost.State.Ready -> {}
    }
}

// ---- the visual stack -------------------------------------------------------------------------------

/**
 * What the stack view shows. While resolving: the engine's stack, read only (tap for details). While
 * editing: the entered items (tap to edit, long-press and drag to reorder, swipe sideways to remove), or an
 * explanation if the stack is empty or the imported scenario cannot be edited.
 */
@Composable
private fun StackArea(vm: AppViewModel) {
    val r = vm.resolution
    if (r != null) {
        val objs = r.stack
        if (objs.isEmpty()) {
            EmptyState(if (r.done) "The stack is empty" else "Nothing on the stack", if (r.done) "Everything resolved. See the summary for the result." else "")
            return
        }
        VisualStack(
            items = objs.mapIndexed { i, o -> objectVisual(vm, o, i) },
            infoOf = vm::info,
            draggable = false,
            onTap = { vm.selectedObject = it },
            onMove = { _, _ -> },
        )
        return
    }
    val s = vm.situation
    if (!s.editable) {
        EmptyState(s.name.ifBlank { "Imported scenario" },
            (s.description.ifBlank { "" } + "\n\nThis scenario uses features the editor does not show yet (cards cast from a board, earlier history, hands). It runs exactly as written: press Resolve.").trim())
        return
    }
    if (s.stack.isEmpty()) {
        EmptyState("The stack is empty", "Search a card below. Each spell or ability you pick goes on top of the stack. Long-press a card to drag it up or down.")
        return
    }
    VisualStack(
        items = s.stack.map { item ->
            // "needs input" puts the orange label on the card: a target is missing, or the engine reported a problem about this item
            val missing = stackresolver.app.model.Editing.missingTargets(item, vm.targetSpecs(item)) > 0 || vm.problemsOf(item).isNotEmpty()
            VisualItem(
                key = "s${item.uid}", card = item.card, kind = item.kind,
                title = if (item.isSpell) item.face ?: item.card else item.card,
                text = item.text.ifBlank { vm.option(item)?.text() ?: "" },
                controller = item.controller,
                targetText = targetsText(vm, item.targets).takeIf { it.isNotEmpty() }?.let { "Target: $it" },
                needsInput = missing,
                note = listOfNotNull(if (item.cast) "Cast now" else null, if (item.source != null) "From the board" else null, item.x?.let { "X = $it" }, if (item.kicker > 0) "Kicked" else null,
                    if (item.modes.isNotEmpty()) "Modes ${item.modes.joinToString(", ")}" else null).joinToString(" · ").ifBlank { null },
            )
        },
        infoOf = vm::info,
        draggable = true,
        onTap = { i -> vm.selected = s.stack[i].uid },
        onMove = { from, to -> vm.move(s.stack[from].uid, to) },
        onSwipeAway = { i -> vm.remove(s.stack[i].uid) },
    )
}

/** "Player B", a permanent's name, a stack object's name, "unspecified". */
fun targetsText(vm: AppViewModel, targets: List<List<String>>): String =
    targets.flatten().joinToString(", ") { refLabel(vm, it) }

/**
 * A readable name for a target reference: "Player A", a stack object's card, a board card with its
 * controller, or (while resolving) a permanent or object of the engine's report. Unknown refs are shown as they are.
 */
fun refLabel(vm: AppViewModel, ref: String): String {
    val s = vm.situation
    return when {
        ref == "A" || ref == "B" -> "Player $ref"
        ref.startsWith("?") -> "unspecified" + if (ref.length > 1) " ${ref.substring(1)}" else ""
        ref.startsWith("@s") -> s.stack.firstOrNull { it.ref == ref }?.let { it.face ?: it.card } ?: ref
        else -> s.boardCard(ref)?.let { if (it.onBattlefield) "${it.card} (${it.controller})" else "${it.card} (${it.owner}'s ${it.zone})" } ?: vm.resolution?.board?.players?.values
            ?.flatMap { it.battlefield }?.firstOrNull { it.id == ref }?.name ?: vm.resolution?.stack?.firstOrNull { it.source == ref }?.name ?: ref
    }
}

// An object of the engine's stack as the visual stack draws it; the key includes the position so two equal objects stay distinct.
private fun objectVisual(vm: AppViewModel, o: StackObject, i: Int) = VisualItem(
    key = "o$i-${o.source}-${o.kind}",
    card = o.name,
    kind = o.kind,
    title = o.name,
    text = cleanEngineText(o.text),
    controller = o.controller,
    targetText = o.targets.takeIf { it.isNotEmpty() }?.joinToString(", ") { refLabel(vm, it) }?.let { "Target: $it" },
)

/** Engine texts carry scenario ids in brackets ("Lightning Bolt [s1] deals 3 damage to B."). */
fun cleanEngineText(t: String): String = t.replace(Regex("""\s?\[[\w#-]+]"""), "")

// A placeholder card outline with a title and a hint, shown when there is nothing to draw.
@Composable
private fun EmptyState(title: String, text: String) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 40.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.width(120.dp).height(168.dp).border(2.dp, Palette.BorderStrong, RoundedCornerShape(12.dp)))
        Gap(12.dp)
        Text(title, color = Palette.TextSoft, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, textAlign = TextAlign.Center)
        if (text.isNotBlank()) {
            Gap(6.dp)
            Text(text, color = Palette.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }
}

/**
 * The stack as overlapping cards: the bottom object at the top of the screen, the top object (it
 * resolves next) fully visible just above the search bar. Long-press and drag to reorder; swipe a
 * card sideways to remove it (only when [onSwipeAway] is given, i.e. while editing).
 *
 * @param items top first
 * @param onSwipeAway called with the index (top first) of a card swiped off the screen
 */
@Composable
fun VisualStack(
    items: List<VisualItem>,
    infoOf: (String) -> CardInfo?,
    draggable: Boolean,
    onTap: (Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    onSwipeAway: ((Int) -> Unit)? = null,
) {
    // The list arrives top first, but the picture has the bottom object at the top of the screen, so it is reversed:
    // index `i` below is the position on screen, `topIndex` is the position in the stack (0 = resolves next).
    val vis = items.asReversed()
    val scope = rememberCoroutineScope()
    val n = vis.size
    // `dp` to pixels, because touch positions are in pixels. LocalDensity is how many pixels one dp is on this screen.
    val peekPx = with(LocalDensity.current) { PEEK.toPx() }
    // Which card is being dragged (null = none) and how far it has moved vertically (pixels). `remember` keeps
    // them across redraws; the `by` delegate turns the state objects into plain variables.
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    val last = vis.lastOrNull()
    val lastHeight = if (last != null && (last.kind == "spell" || last.kind == "copy")) SPELL_HEIGHT else ABILITY_HEIGHT
    val total = TOP_PAD + PEEK * (n - 1).coerceAtLeast(0) + lastHeight + 24.dp
    // BoxWithConstraints tells us the available height (`maxHeight`): a short stack is pushed down (`shift`) so the
    // top card ends up just above the search bar, a long one scrolls (`verticalScroll`, starting at the bottom).
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = maxHeight
        val shift = if (total < viewport) viewport - total else 0.dp
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), reverseScrolling = true)) {
        Box(Modifier.fillMaxWidth().height(total + shift)) {
            vis.forEachIndexed { i, item ->
                // `key` gives each card an identity that follows the item, not the list position, so a card keeps its animation
                // state (and its swipe offset) when the others move around it.
                key(item.key) {
                    val dragging = dragKey == item.key
                    // animateDpAsState: when the target position changes (after a reorder or removal) `y` glides to it instead of jumping.
                    val y by animateDpAsState(shift + TOP_PAD + PEEK * i, label = "stack-y")
                    val topIndex = n - 1 - i
                    // Sideways offset while the card is swiped (pixels). Remembered per card (inside key()),
                    // so a card that comes back with Undo starts again at 0.
                    val swipeX = remember { Animatable(0f) }
                    var cardWidth by remember { mutableFloatStateOf(0f) }
                    // The card fades as it is swiped: 1 at rest, down to 0.2 at a full card width.
                    // a function, not a value: it is read inside `graphicsLayer { }`, which runs at draw time, so the fade follows the finger without a recomposition
                    val swipeAlpha = { if (cardWidth <= 0f) 1f else (1f - abs(swipeX.value) / cardWidth).coerceIn(0.2f, 1f) }
                    StackCard(
                        item, infoOf(item.card), isTop = i == n - 1,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            // Order of the modifiers below matters. `offset` places the card; `zIndex` sets which card is drawn on top;
                            // `graphicsLayer { }` moves, scales and fades the drawn card without re-laying it out (cheap, used for drag and swipe).
                            .offset(y = y)
                            .zIndex(if (dragging) 1000f else i.toFloat())
                            .graphicsLayer {
                                if (dragging) {
                                    translationY = dragDy
                                    scaleX = 1.04f
                                    scaleY = 1.04f
                                }
                                translationX = swipeX.value
                                alpha = swipeAlpha()
                            }
                            .shadow(if (dragging) 24.dp else 8.dp, RoundedCornerShape(14.dp))
                            // `pointerInput(keys) { ... }` runs a touch-handling coroutine; it restarts when a key changes. Here `detectHorizontalDragGestures`
                            // reports sideways drags; the lambdas update `swipeX` (an Animatable: a number that can be set at once with snapTo or animated).
                            // Swipe to remove. A horizontal drag starts only once the finger has moved
                            // sideways past the touch slop, so vertical scrolling and the long-press drag
                            // (which needs the finger to stay still first) keep working.
                            .pointerInput(item.key, onSwipeAway != null) {
                                if (onSwipeAway == null) return@pointerInput
                                val w = size.width.toFloat()
                                cardWidth = w
                                detectHorizontalDragGestures(
                                    onHorizontalDrag = { change, dx ->
                                        change.consume()
                                        scope.launch { swipeX.snapTo(swipeX.value + dx) }
                                    },
                                    onDragEnd = {
                                        scope.launch {
                                            if (abs(swipeX.value) > 0.35f * w) {
                                                // past ~35% of the width: fly off on that side, then remove
                                                swipeX.animateTo(if (swipeX.value > 0) 1.3f * w else -1.3f * w, tween(160))
                                                onSwipeAway(topIndex)
                                            } else {
                                                swipeX.animateTo(0f, spring(dampingRatio = 0.6f))
                                            }
                                        }
                                    },
                                    onDragCancel = { scope.launch { swipeX.animateTo(0f, spring()) } },
                                )
                            }
                            // Reorder: `detectDragGesturesAfterLongPress` starts only after a long press, then reports the finger's movement.
                            // On release the new position is the card's slot after moving by `dragDy`, rounded to the nearest slot.
                            .pointerInput(item.key, i, n, draggable) {
                                if (!draggable) return@pointerInput
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { dragKey = item.key; dragDy = 0f },
                                    onDrag = { change, amount -> change.consume(); dragDy += amount.y },
                                    onDragEnd = {
                                        val to = ((i * peekPx + dragDy) / peekPx).roundToInt().coerceIn(0, n - 1)
                                        dragKey = null
                                        dragDy = 0f
                                        if (to != i) onMove(topIndex, n - 1 - to)
                                    },
                                    onDragCancel = { dragKey = null; dragDy = 0f },
                                )
                            }
                            // a tap opens the item (or, while resolving, the object's details)
                            .clickable(onClickLabel = "Details") { onTap(topIndex) }
                            .semantics {
                                contentDescription = "${item.title}, ${kindLabel(item.kind).lowercase()} controlled by player ${item.controller}" +
                                    (if (i == n - 1) ", resolves next" else ", position ${topIndex + 1} from the top") +
                                    (item.targetText?.let { ". $it" } ?: "")
                            },
                    )
                    ControllerBadge(
                        item.controller,
                        modifier = Modifier.align(Alignment.TopCenter).offset(x = -(CARD_WIDTH / 2) + 4.dp, y = y - 8.dp)
                            .zIndex(if (dragging) 1001f else i + 0.5f)
                            .graphicsLayer {
                                if (dragging) translationY = dragDy
                                translationX = swipeX.value
                                alpha = swipeAlpha()
                            },
                    )
                }
            }
        }
        }
    }
}

// ---- the last step ----------------------------------------------------------------------------------

// Used by StepCard here and by the table view to describe a step in words. Returns the lines (text, tone) and an optional note.
/** Lines describing a step's changes, with a tone: gain, loss or neutral. */
fun stepLines(vm: AppViewModel, step: Step, previous: List<StackObject>): Pair<List<Pair<String, Int>>, String?> {
    val lines = mutableListOf<Pair<String, Int>>()
    val r = vm.resolution
    for ((p, d) in step.changes.life) {
        val now = r?.board?.life(p)
        lines += (if (d < 0) "Player $p loses ${-d} life" else "Player $p gains $d life") + (now?.let { " ($it)" } ?: "") to (if (d < 0) -1 else 1)
    }
    for (c in step.changes.created) lines += "${c.name} enters (${c.to})" to 1
    for (removed in step.removedFromStack) lines += "${cleanEngineText(removed)} is countered" to 0
    for (m in step.changes.moved) {
        if (m.from == "stack" && m.name == step.name && !step.fizzled) continue // the spell itself going to the graveyard
        lines += "${m.name}: ${m.from} → ${m.to}" to (if (m.to.contains("graveyard") || m.to.contains("exile")) -1 else 0)
    }
    val notes = mutableListOf<String>()
    if (step.fizzled) notes += "All its targets were illegal, so it did nothing (countered on resolution)."
    val added = step.stackAfter.size - (previous.size - 1 - step.removedFromStack.size)
    if (added > 0) notes += "$added new object${if (added > 1) "s" else ""} went on the stack."
    if (lines.isEmpty() && notes.isEmpty()) notes += "Nothing changed on the board."
    return lines to notes.joinToString(" ").ifBlank { null }
}

// The card at the top of the stack view that says what the last step did (life, tokens, cards moving, countered objects).
@Composable
private fun StepCard(vm: AppViewModel, step: Step, previous: List<StackObject>, last: Boolean, modifier: Modifier) {
    val (lines, note) = stepLines(vm, step, previous)
    Column(
        modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().zIndex(40f)
            .shadow(12.dp, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
            .background(androidx.compose.ui.graphics.Color(0xFF18212E))
            .border(1.dp, androidx.compose.ui.graphics.Color(0xFF2E3A50), RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (last) "Final step · the stack is empty" else "Step ${step.number} · " + if (step.fizzled) "countered on resolution" else "resolved").uppercase(),
                Modifier.weight(1f), color = Palette.Info, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp,
            )
            IconButton(onClick = { vm.stepCardClosed = true }) { Icon(Icons.Default.Close, "Close", tint = Palette.TextSoft) }
        }
        val kind = step.resolvedText.substringBefore(" of ", "").takeIf { it == "trigger" || it == "ability" }
        Text(step.name + (kind?.let { " ($it)" } ?: ""), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text,
            modifier = Modifier.offset(y = (-6).dp))
        for ((text, tone) in lines) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Dot(if (tone > 0) Palette.Gain else if (tone < 0) Palette.Loss else Palette.Info)
                Text(text, fontSize = 13.sp, color = Palette.Text)
            }
        }
        if (note != null) Text(note, fontSize = 12.sp, color = Palette.Muted, modifier = Modifier.padding(end = 8.dp))
        if (last) {
            Text("See the summary", color = Palette.Info, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { vm.showSummary = true }.padding(vertical = 4.dp))
        }
    }
}

// ---- search -----------------------------------------------------------------------------------------

// The list that slides up over the stack while the search bar has text: one block per matching card.
@Composable
private fun SearchResults(vm: AppViewModel, modifier: Modifier) {
    val target = vm.searchTarget
    LazyColumn(
        modifier.fillMaxWidth().heightIn(max = 560.dp).zIndex(30f)
            .shadow(16.dp, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(androidx.compose.ui.graphics.Color(0xFF171B22))
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        reverseLayout = false,
    ) {
        item {
            Gap(14.dp)
            if (target is SearchTarget.Board) {
                Text("Add to player ${target.player}'s ${target.zone}", color = Palette.Muted, fontSize = 12.sp)
            }
        }
        if (vm.results.isEmpty()) {
            item {
                Text(
                    when {
                        vm.query.trim().length < 2 -> "Type at least two letters."
                        vm.searching || !vm.ready -> "Searching…"
                        else -> "No card matches \"${vm.query}\"."
                    },
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
        }
        items(vm.results, key = { it }) { name -> SearchResult(vm, name, target) }
        item { Gap(12.dp) }
    }
}

// One matching card with a button for every option it offers (each spell face, ability, trigger); `vm.add` puts the pick on the stack.
@Composable
private fun SearchResult(vm: AppViewModel, name: String, target: SearchTarget) {
    val info = vm.info(name)
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CardThumb(name, info)
            Column {
                Text(name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = Palette.Text)
                Text(
                    info?.let { it.typeLine() + (it.power()?.let { p -> " $p/${it.toughness()}" } ?: "") } ?: "…",
                    fontSize = 12.sp, color = Palette.Muted,
                )
            }
        }
        if (info == null) return@Column
        if (target is SearchTarget.Board) {
            val ok = target.zone != "battlefield" || info.permanent()
            OptionButton(
                label = target.zone.replaceFirstChar { it.uppercase() }, kind = "spell",
                text = if (ok) "Put ${info.name()} into player ${target.player}'s ${target.zone}" else "Not a permanent card",
                note = null, enabled = ok,
            ) { focus.clearFocus(); vm.addToBoard(info.name(), target.player, target.zone) }
            return@Column
        }
        for (o in info.options()) {
            OptionButton(
                label = o.label(), kind = o.kind(), text = o.text(),
                note = when {
                    o.mana() -> "Mana ability: it resolves at once and never uses the stack"
                    o.unsupported() != null -> "Not possible yet: " + o.unsupported()
                    else -> null
                },
                enabled = o.addable(),
            ) { focus.clearFocus(); vm.add(info, o) }
        }
    }
}

// One option of a card: a kind pill, the label and its rules text; greyed out (not clickable) when it cannot be added.
@Composable
private fun OptionButton(label: String, kind: String, text: String, note: String?, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (enabled) Palette.SurfaceHigh else androidx.compose.ui.graphics.Color.Transparent)
            .border(1.dp, if (enabled) Palette.Border else Palette.BorderStrong, shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            KindPill(kind, label)
            if (note != null) Text(note, fontSize = 11.sp, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Gap(6.dp)
        Text(text, fontSize = 13.sp, color = if (enabled) Palette.TextSoft else Palette.Faint, maxLines = 6, overflow = TextOverflow.Ellipsis)
    }
}

// ---- bottom bar -------------------------------------------------------------------------------------

// The bottom row: the search field while editing; Edit stack / Resolve all while resolving; and the main button (Resolve, Answer, Again).
@Composable
private fun BottomBar(vm: AppViewModel) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color22))
    Row(
        Modifier.fillMaxWidth().background(Palette.Background).padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val r = vm.resolution
        if (r == null) {
            SearchField(vm, Modifier.weight(1f))
        } else {
            if (vm.situation.editable) SecondaryButton("Edit stack", Modifier.weight(1f)) { vm.backToEditing() }
            if (r.done) {
                SecondaryButton("Summary", Modifier.weight(1f)) { vm.showSummary = true }
            } else {
                SecondaryButton("Resolve all", Modifier.weight(1f)) { if (!vm.busy) vm.resolveAll() }
            }
        }
        val done = r?.done == true
        PrimaryButton(
            label = when {
                vm.busy -> "…"
                done -> "Again"
                r?.result?.asks == true && r.shown >= r.result.steps.size -> "Answer"
                else -> "Resolve"
            },
            enabled = vm.ready && !vm.busy && (done || r != null || vm.situation.stack.isNotEmpty() || vm.situation.raw != null),
        ) {
            if (done) vm.again() else vm.resolveNext()
        }
    }
}

// A text field built from BasicTextField (the unstyled one) so it matches the design; `vm::onQuery` is called on every keystroke.
@Composable
private fun SearchField(vm: AppViewModel, modifier: Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.height(50.dp).clip(shape).background(androidx.compose.ui.graphics.Color(0xFF1A1F27)).border(1.dp, Palette.BorderStrong, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = Palette.Muted, modifier = Modifier.padding(start = 12.dp, end = 8.dp).size(18.dp))
        Box(Modifier.weight(1f)) {
            val board = vm.searchTarget as? SearchTarget.Board
            if (vm.query.isEmpty()) {
                Text(
                    if (board != null) "Card for player ${board.player}'s ${board.zone}" else if (vm.ready) "Search a card to add" else "Loading cards…",
                    color = Palette.Faint, fontSize = 15.sp, maxLines = 1,
                )
            }
            BasicTextField(
                value = vm.query, onValueChange = vm::onQuery, singleLine = true,
                textStyle = TextStyle(color = Palette.Text, fontSize = 15.sp),
                cursorBrush = SolidColor(Palette.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search a card to add" },
            )
        }
        if (vm.query.isNotEmpty() || vm.searchTarget != SearchTarget.Stack) {
            IconButton(onClick = { vm.clearSearch() }) { Icon(Icons.Default.Close, contentDescription = "Clear search", tint = Palette.TextSoft) }
        }
    }
}

/** The big amber button at the bottom right (Resolve / Answer / Again). */
@Composable
fun PrimaryButton(label: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.width(104.dp).height(50.dp).clip(RoundedCornerShape(14.dp))
            .background(if (enabled) Palette.Accent else androidx.compose.ui.graphics.Color(0xFF2A2F38))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) Palette.OnAccent else Palette.Faint, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}

/** A neutral outlined button (Edit stack, Resolve all, Summary, No). */
@Composable
fun SecondaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(50.dp).clip(RoundedCornerShape(14.dp)).background(Palette.SurfaceHigh)
            .border(1.dp, Palette.BorderStrong, RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Palette.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** "Removed Lightning Bolt · Undo" for about 6 seconds above the bottom bar. */
@Composable
private fun UndoBar(offer: UndoOffer, onUndo: () -> Unit, onTimeout: () -> Unit) {
    // (LaunchedEffect: runs this block once when the bar appears and cancels it if the bar goes away; a new key starts it again)
    // keyed on the offer's id: a second removal restarts the 6 seconds
    androidx.compose.runtime.LaunchedEffect(offer.id) {
        kotlinx.coroutines.delay(6000)
        onTimeout()
    }
    Box(Modifier.fillMaxSize().padding(bottom = 96.dp, start = 16.dp, end = 16.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(androidx.compose.ui.graphics.Color(0xFF2B3240))
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(offer.text, Modifier.weight(1f).padding(vertical = 14.dp), color = Palette.Text, fontSize = 14.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "Undo",
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onUndo).padding(horizontal = 14.dp, vertical = 12.dp),
                color = Palette.Accent, fontWeight = FontWeight.Bold, fontSize = 14.sp,
            )
        }
    }
}

// A message that disappears by itself after 3.5 s (or when tapped): the LaunchedEffect waits, then clears `vm.message`.
@Composable
private fun Toast(text: String, onDone: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(text) {
        kotlinx.coroutines.delay(3500)
        onDone()
    }
    Box(Modifier.fillMaxSize().padding(bottom = 96.dp, start = 24.dp, end = 24.dp), contentAlignment = Alignment.BottomCenter) {
        Text(
            text,
            Modifier.clip(RoundedCornerShape(12.dp)).background(androidx.compose.ui.graphics.Color(0xFF2B3240)).clickable(onClick = onDone)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            color = Palette.Text, fontSize = 14.sp,
        )
    }
}
