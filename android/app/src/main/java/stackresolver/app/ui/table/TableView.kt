// The resolution as an animation on a table: player B's seat at the top, player A's at the bottom (as
// on the life counter), the stack in the middle. Each step the engine reports is played as short
// animations: the resolving card glows (or is slashed and shaken when countered on resolution) and
// flies to its graveyard or battlefield, countered spells fly to their graveyard, dying creatures
// explode, exiled cards dissolve, bounced cards slide off, tokens pop in, life totals count.
// What happens comes from model/StepAnimation.kt (the engine's report turned into effects); this file
// only draws it. Used by MainScreen when the view is MainView.TABLE.
package stackresolver.app.ui.table

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import stackresolver.app.AnimationSpeed
import stackresolver.app.AppViewModel
import stackresolver.app.images.CardImages
import stackresolver.app.model.Board
import stackresolver.app.model.Effect
import stackresolver.app.model.Permanent
import stackresolver.app.model.Resolution
import stackresolver.app.model.StackObject
import stackresolver.app.model.StepAnimation
import stackresolver.app.model.ZoneRef
import stackresolver.app.ui.CardImage
import stackresolver.app.ui.Dot
import stackresolver.app.ui.Palette
import stackresolver.app.ui.cleanEngineText
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Size of a permanent on the table. */
// Sizes in dp (density-independent pixels); the tuning numbers of the animation (BEAT_MS, the fractions like 0.45 and 0.35
// inside the composables) are cosmetic and can be changed freely: no rule depends on them.
private val PERM_W = 50.dp
private val PERM_H = 70.dp

/** Size of the object on top of the stack (the one that resolves next). */
private val TOP_W = 110.dp
private val TOP_H = 154.dp

/** Length of each beat at normal speed (resolving object, what it did, what appeared). */
// How long each beat takes at normal speed, in ms; the speed setting multiplies these (see AnimationSpeed).
private val BEAT_MS = listOf(1100, 1000, 700)

/**
 * A step being played: its effects, which beat is playing ([beat]) and how far ([progress], 0..1).
 * Beats before [beat] are finished, beats after it have not started.
 */
private class Playing(val index: Int, val anim: StepAnimation, val beat: Int, val progress: Float) {
    /** Progress of the beat an effect belongs to: 1 if finished, 0 if not started. */
    fun progressOf(e: Effect): Float {
        // `===` compares object identity: the same Effect instance, not an equal one.
        val b = anim.beats.indexOfFirst { beat -> beat.any { it === e } }
        return when {
            b < beat -> 1f
            b > beat -> 0f
            else -> progress
        }
    }

    // `reified` lets the function ask "is it a T?" at run time (`filterIsInstance<T>`): call it as `find<Effect.Dies> { ... }`
        // to get the first effect of that kind that matches, or null.
    inline fun <reified T : Effect> find(predicate: (T) -> Boolean): T? = anim.effects.filterIsInstance<T>().firstOrNull(predicate)
}

/** The table view of a resolution (only shown while resolving). */
@Composable
fun TableView(vm: AppViewModel) {
    // `?: return` leaves the function if there is no resolution (the table only makes sense while resolving).
    val r = vm.resolution ?: return
    val density = LocalDensity.current
    // Where everything is, in this view's coordinates: "perm:<id>", "gy:A", "exile:B", "life:A", "stack:0", ...
    // The "places" map is how the overlay knows where to fly things: every card, pile and life number reports its
    // rectangle here (through `register` below) after it has been laid out. It is a state map, so the overlay redraws when one moves.
    val places = remember { mutableStateMapOf<String, Rect>() }
    // top-left corner of this view in the window, subtracted from every reported rectangle so positions are relative to the table
    var origin by remember { mutableStateOf(Offset.Zero) }
    // The step being played right now (null between steps). Replacing it with a new Playing every frame is what redraws the table.
    var playing by remember { mutableStateOf<Playing?>(null) }

    // Plays the steps the table has not shown yet, one after the other ("Resolve all" plays them all).
    // Restarts when a new step is shown or Skip is pressed; tableShown remembers what was played.
    // The animation clock. LaunchedEffect starts this coroutine when the view appears and restarts it when any key changes:
        // a new result, one more step shown (Resolve was pressed) or the speed changed. For each unplayed step and each of its beats it
        // runs an Animatable from 0 to 1 over the beat's time (`animateTo`'s trailing lambda is called on every frame; it publishes
        // the progress in `playing`). `vm.tableShown` counts the steps already played, so a press of "Resolve all" plays the
        // steps one after the other and "Skip" just sets it to `r.shown`. With animations off nothing is played.
    LaunchedEffect(r.result, r.shown, vm.animationSpeed) {
        while (vm.tableShown < r.shown) {
            val i = vm.tableShown
            val speed = vm.animationSpeed
            if (speed == AnimationSpeed.OFF) {
                vm.tableShown = r.shown
                break
            }
            val anim = StepAnimation.of(r.result, i)
            val clock = Animatable(0f)
            anim.beats.indices.forEach { b ->
                playing = Playing(i, anim, b, 0f)
                clock.snapTo(0f)
                clock.animateTo(1f, tween((BEAT_MS.getOrElse(b) { 800 } * speed.factor).roundToInt(), easing = LinearEasing)) {
                    playing = Playing(i, anim, b, value)
                }
            }
            playing = null
            vm.tableShown = i + 1
        }
        playing = null
    }

    val play = playing
    // While a step plays, the table shows the board and stack from before it; otherwise the current ones.
    val board: Board? = if (play != null) boardBefore(r, play.index) else r.board
    val stack: List<StackObject> = if (play != null) stackBefore(r, play.index) else r.stack
    val names = vm.tableNames()

    // A modifier a card adds to itself to say "I am `key`": `onGloballyPositioned` is called after layout with the element's
        // coordinates; `boundsInRoot` is its rectangle in the window.
    fun register(key: String): Modifier = Modifier.onGloballyPositioned { c: LayoutCoordinates ->
        val b = c.boundsInRoot()
        places[key] = b.translate(-origin)
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xFF0E1A14))
            .onGloballyPositioned { origin = it.boundsInRoot().topLeft }
            .semantics { contentDescription = "Table view" },
    ) {
        Column(Modifier.fillMaxSize()) {
            Seat(vm, "B", names.getValue("B"), board, play, top = true, register = ::register, modifier = Modifier.weight(1f))
            Middle(vm, r, stack, play, register = ::register, modifier = Modifier.weight(1.05f))
            Seat(vm, "A", names.getValue("A"), board, play, top = false, register = ::register, modifier = Modifier.weight(1f))
        }
        // The overlay is drawn over the whole table (flying cards, particles, floating numbers).
        if (play != null) Overlay(vm, play, places, stack, density.density)
    }
}

/** The board before step [i] (0-based). */
private fun boardBefore(r: Resolution, i: Int): Board? = if (i == 0) r.result.boardBefore else r.result.steps[i - 1].board

/** The stack (top first) before step [i]. */
private fun stackBefore(r: Resolution, i: Int): List<StackObject> = if (i == 0) r.result.stackBefore else r.result.steps[i - 1].stackAfter

// ---- a player's seat --------------------------------------------------------------------------------

/** Name, life, graveyard and exile piles, and the permanents of one player. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Seat(
    vm: AppViewModel, p: String, name: String, board: Board?, play: Playing?, top: Boolean,
    register: (String) -> Modifier, modifier: Modifier,
) {
    val pb = board?.players?.get(p)
    // the permanents, plus places for those about to enter (invisible until they pop in)
    // permanents that will appear during this step get an invisible slot already (see StepAnimation.entering)
    val entering = play?.anim?.entering?.get(p) ?: emptyList()
    val perms = (pb?.battlefield ?: emptyList()) + entering
    // the name / life / piles row: above the permanents for the top player (B), below them for the bottom player (A)
    val header = @Composable {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Dot(Palette.player(p), 10.dp)
            Text(name, color = Palette.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            LifeNumber(vm, p, pb?.life ?: vm.situation.life[p] ?: 20, play, register("life:$p"))
            Spacer(Modifier.weight(1f))
            Pile("Graveyard", pileCount(pb?.graveyard?.size ?: 0, p, "graveyard", play), register("gy:$p"))
            Pile("Exile", pileCount(pb?.exile?.size ?: 0, p, "exile", play), register("exile:$p"))
        }
    }
    Column(modifier.fillMaxWidth().background(Color(0xFF13241B)).then(register("edge:$p"))) {
        if (top) header()
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp)) {
            if (perms.isEmpty()) {
                Text(if (board == null) "" else "No permanents", color = Palette.Faint, fontSize = 12.sp, modifier = Modifier.padding(6.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (perm in perms) PermanentView(vm, p, perm, perm in entering, play, register("perm:${perm.id}"))
            }
        }
        if (!top) header()
    }
}

/** Graveyard/exile size during a step: before the step, plus what already arrived in finished beats. */
private fun pileCount(base: Int, p: String, zone: String, play: Playing?): Int {
    if (play == null) return base
    val arriving = play.anim.effects.count { e ->
        val to = when (e) {
            is Effect.Resolve -> e.to
            is Effect.Countered -> e.to
            is Effect.Dies -> e.to
            is Effect.Destroyed -> e.to
            is Effect.Exiled -> e.to
            else -> null
        }
        to == ZoneRef(p, zone) && play.progressOf(e) >= 1f
    }
    return base + arriving
}

/** A life total that counts toward its new value while the life change plays. */
@Composable
private fun LifeNumber(vm: AppViewModel, p: String, base: Int, play: Playing?, modifier: Modifier) {
    val e = play?.find<Effect.Life> { it.player == p }
    val shown = if (e == null) base else base + (e.delta * play!!.progressOf(e)).roundToInt()
    val color = when {
        e == null -> Palette.Text
        e.delta < 0 -> Palette.Loss
        else -> Palette.Gain
    }
    Text("$shown", modifier.semantics { contentDescription = "Player $p, $shown life" }, color = color,
        fontWeight = FontWeight.Bold, fontSize = 22.sp)
}

@Composable
private fun Pile(label: String, count: Int, modifier: Modifier) {
    Column(
        modifier.width(56.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF0B140F)).border(1.dp, Color(0xFF2A3D31), RoundedCornerShape(6.dp))
            .padding(vertical = 3.dp).semantics { contentDescription = "$label: $count" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("$count", color = Palette.Text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text(label, color = Palette.Muted, fontSize = 9.sp)
    }
}

/** One permanent: its card, tapped sideways, with P/T, damage and counters; animated by the step's effects. */
@Composable
private fun PermanentView(vm: AppViewModel, p: String, perm: Permanent, entering: Boolean, play: Playing?, modifier: Modifier) {
    // The look of this permanent at this instant: each effect that concerns it changes some of these (fade, grow, shake sideways
        // `dx`, move `dy`, red `flash`); `t` is that effect's progress from 0 to 1. They are applied in `graphicsLayer` below.
    var alpha = 1f
    var scale = 1f
    var dx = 0f
    var dy = 0f
    var flash = 0f
    if (play != null) {
        play.find<Effect.Dies> { it.id == perm.id && it.player == p }?.let { e ->
            val t = play.progressOf(e)
            // shake and flash first (0..0.35), then the card breaks up (the particles are in the overlay)
            if (t > 0f && t < 0.35f) { dx = sin(t * 60f) * 6f; flash = sin(t / 0.35f * PI.toFloat()) }
            if (t >= 0.35f) { val q = (t - 0.35f) / 0.65f; alpha = 1f - q; scale = 1f + 0.3f * q }
        }
        play.find<Effect.Destroyed> { it.id == perm.id && it.player == p }?.let { e ->
            val t = play.progressOf(e)
            if (t > 0f && t < 0.3f) dx = sin(t * 60f) * 4f
            if (t >= 0.3f) alpha = 1f - (t - 0.3f) / 0.7f
        }
        play.find<Effect.Exiled> { it.id == perm.id && it.player == p }?.let { e ->
            val t = play.progressOf(e)
            alpha = 1f - t; scale = 1f + 0.12f * t; dy = -10f * t
        }
        play.find<Effect.Bounced> { it.id == perm.id && it.player == p }?.let { e ->
            val t = play.progressOf(e)
            // toward that player's edge of the screen: down for A, up for B
            dy = (if (p == "A") 1 else -1) * 260f * t * t; alpha = 1f - t
        }
        play.find<Effect.Damaged> { it.id == perm.id && it.player == p }?.let { e ->
            val t = play.progressOf(e)
            if (t > 0f && t < 1f) { flash = sin(t * PI.toFloat()) * 0.8f; dx = sin(t * 50f) * 3f }
        }
        if (entering) {
            // the resolving permanent spell lands after beat 1; tokens and other arrivals pop in their beat
            val pop = play.find<Effect.Enters> { it.id == perm.id }
            val own = play.find<Effect.Resolve> { it.source == perm.id }
            val t = when {
                pop != null -> play.progressOf(pop)
                own != null -> if (play.progressOf(own) >= 1f) 1f else 0f
                else -> 0f
            }
            scale = overshoot(t); alpha = if (t <= 0f) 0f else 1f
        }
    }
    // a short pulse of the counter badge when counters change
    val counters = play?.find<Effect.Counters> { it.id == perm.id }
    val bump = if (counters != null) 1f + 0.35f * sin(play!!.progressOf(counters) * PI.toFloat()) else 1f
    val label = "${perm.name}" + (if (perm.power != null) " ${perm.power}/${perm.toughness}" else "") +
        (if (perm.tapped) ", tapped" else "") + (if (perm.damage > 0) ", ${perm.damage} damage" else "")
    Box(
        modifier.size(if (perm.tapped) PERM_H else PERM_W, if (perm.tapped) PERM_W else PERM_H)
            // graphicsLayer draws the element with these changes without re-laying it out; `this.alpha` is the layer's property, `alpha` the variable above
            .graphicsLayer { this.alpha = alpha; scaleX = scale; scaleY = scale; translationX = dx; translationY = dy }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(PERM_W, PERM_H).graphicsLayer { rotationZ = if (perm.tapped) 90f else 0f }.clip(RoundedCornerShape(4.dp))) {
            CardImage(perm.name, CardImages.Size.SMALL, Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().background(Palette.frame(vm.info(perm.name)?.colors())).padding(3.dp)) {
                    Text(perm.name, color = Color.White, fontSize = 8.sp, lineHeight = 9.sp, maxLines = 4)
                }
            }
            if (flash > 0f) Box(Modifier.fillMaxSize().background(Color(0xFFFF5A3C).copy(alpha = 0.65f * flash)))
        }
        if (perm.power != null) {
            Text("${perm.power}/${perm.toughness}", Modifier.align(Alignment.BottomEnd).clip(RoundedCornerShape(4.dp))
                .background(Color(0xE6101318)).padding(horizontal = 3.dp), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        if (perm.damage > 0 || perm.counters.isNotEmpty()) {
            val badge = listOfNotNull(
                perm.damage.takeIf { it > 0 }?.let { "−$it" },
                perm.counters.entries.joinToString(" ") { (k, v) -> "$v×$k" }.ifBlank { null },
            ).joinToString(" ")
            Text(badge, Modifier.align(Alignment.TopStart).graphicsLayer { scaleX = bump; scaleY = bump }.clip(RoundedCornerShape(4.dp))
                .background(if (perm.damage > 0) Color(0xFFB3261E) else Color(0xFF2E6B47)).padding(horizontal = 3.dp),
                color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** 0 → 1 with a small overshoot past 1 (a pop). */
private fun overshoot(t: Float): Float {
    if (t <= 0f) return 0f
    if (t >= 1f) return 1f
    // The easing "easeOutBack": rises to 1 with a small overshoot past it, which makes the pop-in feel springy.
    val s = 1.70158f
    val u = t - 1f
    return 1f + (s + 1f) * u * u * u + s * u * u
}

// ---- the stack in the middle ------------------------------------------------------------------------

/** The object that resolves next as a card, the rest of the stack as a short list, and the controls. */
@Composable
private fun Middle(vm: AppViewModel, r: Resolution, stack: List<StackObject>, play: Playing?, register: (String) -> Modifier, modifier: Modifier) {
    Row(modifier.fillMaxWidth().background(Color(0xFF0A1410)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val top = stack.firstOrNull()
        Box(Modifier.size(TOP_W, TOP_H), contentAlignment = Alignment.Center) {
            if (top != null) {
                // beat 1 always starts with the Resolve effect of the top object (`as?` gives null if it is not one)
                val resolve = play?.anim?.beats?.firstOrNull()?.firstOrNull() as? Effect.Resolve
                val t = if (resolve != null) play!!.progressOf(resolve) else 0f
                // first 45%: lifted and glowing (or slashed and shaken); then the card leaves (overlay)
                val lifted = resolve != null && t < 0.45f
                val gone = resolve != null && t >= 0.45f
                val shake = if (resolve?.countered == true && lifted) sin(t * 70f) * 7f else 0f
                Box(
                    register("stack:0").size(TOP_W, TOP_H)
                        .graphicsLayer {
                            alpha = if (gone) 0f else 1f
                            val s = if (lifted) 1f + 0.08f * sin(t / 0.45f * PI.toFloat()) else 1f
                            scaleX = s; scaleY = s; translationX = shake
                            translationY = if (lifted) -10f * sin(t / 0.45f * PI.toFloat()) else 0f
                        }
                        .clip(RoundedCornerShape(8.dp))
                        .border(if (lifted && resolve?.countered != true) 3.dp else 0.dp, Palette.Accent.copy(alpha = 0.9f), RoundedCornerShape(8.dp))
                        .semantics { contentDescription = "Resolves next: ${top.name}" },
                ) {
                    MiniCard(vm, top)
                    if (resolve?.countered == true && t > 0f) Slash(if (gone) 1f else (t / 0.3f).coerceAtMost(1f))
                }
            } else {
                Text("The stack is empty", color = Palette.Faint, fontSize = 12.sp)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            val caption = when {
                play != null -> "Step ${play.index + 1}: ${r.result.steps[play.index].name}" +
                    if (r.result.steps[play.index].fizzled) " (countered on resolution)" else ""
                r.done -> "Everything resolved"
                r.shown == 0 -> "Press Resolve to play the first step"
                else -> "Step ${r.shown}: ${r.result.steps[r.shown - 1].name} resolved"
            }
            Text(caption, color = Palette.Info, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
            stack.drop(1).take(5).forEachIndexed { i, o ->
                val countered = play?.find<Effect.Countered> { it.stackIndex == i + 1 }
                val t = if (countered != null) play!!.progressOf(countered) else 0f
                Row(
                    register("stack:${i + 1}").fillMaxWidth().height(26.dp)
                        .graphicsLayer { alpha = if (t >= 0.5f) 0f else 1f; translationX = if (t > 0f && t < 0.5f) sin(t * 70f) * 5f else 0f }
                        .clip(RoundedCornerShape(6.dp)).background(Palette.SurfaceHigh).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Dot(Palette.player(o.controller), 8.dp)
                    Text(o.name + if (o.kind != "spell") " (${o.kind})" else "", color = Palette.TextSoft, fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            if (stack.size > 6) Text("+ ${stack.size - 6} more", color = Palette.Muted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (vm.tableShown < r.shown) SmallButton("Skip") { vm.tableShown = r.shown }
                SmallButton("Speed: ${vm.animationSpeed.label}") { vm.nextAnimationSpeed() }
            }
        }
    }
}

// a small text button (Skip, Speed)
@Composable
private fun SmallButton(label: String, onClick: () -> Unit) {
    Text(label, Modifier.clip(RoundedCornerShape(8.dp)).background(Palette.SurfaceHigh).border(1.dp, Palette.BorderStrong, RoundedCornerShape(8.dp))
        .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp), color = Palette.Text, fontSize = 12.sp)
}

/** A stack object as a small card: the card picture for a spell, a coloured frame with its name otherwise. */
@Composable
private fun MiniCard(vm: AppViewModel, o: StackObject) {
    val spell = o.kind == "spell" || o.kind == "copy"
    Box(Modifier.fillMaxSize().background(Palette.CardBlack).padding(4.dp)) {
        if (spell) {
            CardImage(o.name, CardImages.Size.SMALL, Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp))) { FrameWithName(vm, o) }
        } else {
            FrameWithName(vm, o)
        }
    }
}

// the stand-in picture of a card (or of an ability or trigger): a frame in the card's colour with its name and text
@Composable
private fun FrameWithName(vm: AppViewModel, o: StackObject) {
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)).background(Palette.frame(vm.info(o.name)?.colors())).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(o.name, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 2)
        if (o.kind != "spell") Text(o.kind, color = Color.White.copy(alpha = 0.8f), fontSize = 10.sp)
        Text(cleanEngineText(o.text), color = Color.White.copy(alpha = 0.85f), fontSize = 9.sp, lineHeight = 11.sp, maxLines = 6)
    }
}

/** The red slash across a countered card, drawn up to [t] (0..1) of its length. */
@Composable
private fun Slash(t: Float) {
    // Canvas gives a drawing scope (`drawLine`, `drawRect`, ...) in pixels, which is why `toPx()` converts dp.
    Canvas(Modifier.fillMaxSize()) {
        val a = Offset(size.width * 0.1f, size.height * 0.15f)
        val b = Offset(size.width * 0.9f, size.height * 0.85f)
        drawLine(Color(0xFFE53935), a, a + (b - a) * t, strokeWidth = 9.dp.toPx(), cap = StrokeCap.Round)
    }
}

// ---- what flies over the table ----------------------------------------------------------------------

/**
 * Everything that moves between places: the resolving card flying to its graveyard or battlefield,
 * countered spells flying to their graveyards, ghosts of dead permanents, explosion and exile
 * particles, floating life changes. Drawn above the table, in the table's coordinates.
 */
@Composable
private fun Overlay(vm: AppViewModel, play: Playing, places: Map<String, Rect>, stack: List<StackObject>, density: Float) {
    // For each effect of the step: skip it if it has not started (t <= 0) or has finished (t >= 1), otherwise draw its moving part.
            // `continue` inside `when` is allowed in Kotlin; a missing place (an element not laid out yet) also skips the effect.
    Box(Modifier.fillMaxSize().zIndex(10f)) {
        for (e in play.anim.effects) {
            val t = play.progressOf(e)
            if (t <= 0f || t >= 1f) continue
            when (e) {
                is Effect.Resolve -> {
                    if (t < 0.45f) continue
                    val q = (t - 0.45f) / 0.55f
                    val from = places["stack:0"] ?: continue
                    val to = e.to?.let { target(places, it, e.source) }
                    if (to == null) {
                        // an ability or trigger: it just fades where it was
                        Flyer(vm, stack.firstOrNull(), from, from, q, fade = true)
                    } else {
                        Flyer(vm, stack.firstOrNull(), from, to, q, fade = false)
                    }
                }
                is Effect.Countered -> {
                    if (t < 0.5f) continue
                    val from = places["stack:${e.stackIndex}"] ?: continue
                    val to = e.to?.let { target(places, it, null) } ?: from
                    Flyer(vm, stack.getOrNull(e.stackIndex), from, to, (t - 0.5f) / 0.5f, fade = e.to == null)
                }
                is Effect.Dies -> {
                    val r = places["perm:${e.id}"] ?: continue
                    if (t >= 0.35f) Particles(r, (t - 0.35f) / 0.65f, seed = e.id.hashCode(), color = Palette.frame(vm.info(e.name)?.colors()), up = false)
                    if (t >= 0.5f) places["gy:${e.to.player}"]?.let { gy -> Ghost(r, gy, (t - 0.5f) / 0.5f, density) }
                }
                is Effect.Destroyed -> {
                    val r = places["perm:${e.id}"] ?: continue
                    if (t >= 0.4f) places["gy:${e.to.player}"]?.let { gy -> Ghost(r, gy, (t - 0.4f) / 0.6f, density) }
                }
                is Effect.Exiled -> {
                    val r = places["perm:${e.id}"] ?: continue
                    Particles(r, t, seed = e.id.hashCode(), color = Color(0xFFE6F4FF), up = true)
                }
                is Effect.Life -> {
                    val r = places["life:${e.player}"] ?: continue
                    FloatingText(if (e.delta > 0) "+${e.delta}" else "−${-e.delta}", if (e.delta > 0) Palette.Gain else Palette.Loss, r, t, density)
                }
                is Effect.Damaged -> {
                    val r = places["perm:${e.id}"] ?: continue
                    FloatingText("−${e.amount}", Palette.Loss, r, t, density)
                }
                else -> {}
            }
        }
    }
}

/** Where a card going to [zone] lands: a graveyard or exile pile, or its place on a battlefield. */
private fun target(places: Map<String, Rect>, zone: ZoneRef, id: String?): Rect? = when (zone.zone) {
    "graveyard" -> places["gy:${zone.player}"]
    "exile" -> places["exile:${zone.player}"]
    "battlefield" -> id?.let { places["perm:$it"] } ?: places["edge:${zone.player}"]
    "hand", "library" -> places["edge:${zone.player}"]
    else -> null
}

/** A small copy of a stack card moving from [from] to [to] (q = 0..1), shrinking to the target's size. */
@Composable
private fun Flyer(vm: AppViewModel, o: StackObject?, from: Rect, to: Rect, q: Float, fade: Boolean) {
    val e = q * q * (3 - 2 * q) // ease in-out
    // `e` above is the smoothstep curve 3q^2 - 2q^3: a slow start and a slow stop
    // Always card-shaped (height = 1.4 × width), even when it starts from a flat strip of the stack list.
    val startW = if (from.height >= from.width) from.width else from.height * 1.6f
    val w = startW + (to.width.coerceAtLeast(to.height * 0.7f) - startW) * e
    val h = w * 1.4f
    val cx = from.center.x + (to.center.x - from.center.x) * e
    val cy = from.center.y + (to.center.y - from.center.y) * e
    // positions are in pixels (from the places map); `with(density) { w.toDp() }` converts to dp for `size`
    val density = LocalDensity.current
    Box(
        Modifier.offset { IntOffset((cx - w / 2).roundToInt(), (cy - h / 2).roundToInt()) }
            .size(with(density) { w.toDp() }, with(density) { h.toDp() })
            .graphicsLayer { alpha = if (fade) 1f - q else 1f - 0.4f * q; rotationZ = if (fade) 0f else 8f * sin(q * PI.toFloat()) }
            .clip(RoundedCornerShape(6.dp)),
    ) {
        if (o != null) MiniCard(vm, o) else Box(Modifier.fillMaxSize().background(Palette.SurfaceHigh))
    }
}

/** A dark card-shaped ghost sliding from a permanent's place into a graveyard pile. */
@Composable
private fun Ghost(from: Rect, to: Rect, q: Float, density: Float) {
    val e = q * q
    val w = from.width * (1f - 0.5f * e)
    val h = from.height * (1f - 0.5f * e)
    val cx = from.center.x + (to.center.x - from.center.x) * e
    val cy = from.center.y + (to.center.y - from.center.y) * e
    Box(
        Modifier.offset { IntOffset((cx - w / 2).roundToInt(), (cy - h / 2).roundToInt()) }
            .size((w / density).dp, (h / density).dp)
            .graphicsLayer { alpha = 0.7f * (1f - q) }
            .clip(RoundedCornerShape(4.dp)).background(Color(0xFF2B2B2B)).border(1.dp, Color(0xFF888888), RoundedCornerShape(4.dp)),
    )
}

/**
 * Particles from a card: an explosion (fragments flying outward, falling, in the card's colour) or,
 * with [up], an exile (small light motes drifting upward). [seed] makes each card's pattern its own
 * but the same every frame.
 */
@Composable
private fun Particles(r: Rect, q: Float, seed: Int, color: Color, up: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        // A random generator with a fixed seed gives the same "random" numbers every frame, so the particles of one card follow
                // one consistent path as `q` grows, instead of jumping.
        val rnd = Random(seed)
        val n = if (up) 22 else 30
        repeat(n) {
            val angle = rnd.nextFloat() * 2f * PI.toFloat()
            val speed = (0.5f + rnd.nextFloat()) * r.width * (if (up) 0.5f else 1.3f)
            val start = Offset(r.left + rnd.nextFloat() * r.width, r.top + rnd.nextFloat() * r.height)
            val pos = if (up) {
                start + Offset(cos(angle) * speed * 0.3f * q, -speed * 1.6f * q)
            } else {
                // outward, then pulled down a little ("gravity")
                start + Offset(cos(angle) * speed * q, sin(angle) * speed * q + 0.6f * r.height * q * q)
            }
            val size = (if (up) 2.5f else 5f) * this.density * (1f - q * 0.7f)
            val c = if (!up && it % 3 == 0) Color(0xFFFFC14D) else color
            drawRect(c.copy(alpha = (1f - q).coerceIn(0f, 1f)), topLeft = pos, size = androidx.compose.ui.geometry.Size(size, size))
        }
        if (!up && q < 0.25f) {
            // the flash at the moment it breaks
            drawRect(Color.White.copy(alpha = 0.6f * (1f - q / 0.25f)), topLeft = r.topLeft, size = r.size)
        }
    }
}

/** "−3" rising from a place and fading out. */
@Composable
private fun FloatingText(text: String, color: Color, r: Rect, q: Float, density: Float) {
    Text(
        text,
        Modifier.offset { IntOffset((r.right + 4 * density).roundToInt(), (r.top - 30 * density * q).roundToInt()) }
            .graphicsLayer { alpha = 1f - q * q },
        color = color, fontWeight = FontWeight.Bold, fontSize = 20.sp,
    )
}
