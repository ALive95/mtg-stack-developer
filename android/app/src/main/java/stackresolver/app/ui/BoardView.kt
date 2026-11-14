package stackresolver.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import stackresolver.app.AppViewModel
import stackresolver.app.SearchTarget
import stackresolver.app.model.Permanent
import stackresolver.app.model.PlayerBoard

/**
 * The optional board: permanents that react while the stack resolves. Editable while building the
 * stack; while resolving it shows the board after the step on screen.
 */
@Composable
fun BoardView(vm: AppViewModel) {
    // Which player's "From a photo" button opened the photo import (null: closed). rememberSaveable: it survives
    // the app being recreated while the camera app is in front.
    var photoFor by rememberSaveable { mutableStateOf<String?>(null) }
    photoFor?.let { p -> PhotoImportDialog(vm, p) { photoFor = null } }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val r = vm.resolution
        if (r != null) {
            val board = r.board
            for (p in listOf("A", "B")) {
                val pb = board?.players?.get(p)
                if (pb != null) ResolvedPlayer(vm, p, pb) else PlayerSection(p, "${r.life(p)} life") {
                    Text("The engine did not report the board for this step.", color = Palette.Muted, fontSize = 13.sp)
                }
            }
            Text(if (r.shown == 0) "The board before anything resolves." else "The board after step ${r.shown}.",
                fontSize = 12.sp, color = Palette.Muted)
            return@Column
        }
        if (!vm.situation.editable) {
            Text("This imported scenario's board is shown once you press Resolve.", color = Palette.Muted, fontSize = 13.sp)
            return@Column
        }
        for (p in listOf("A", "B")) EditablePlayer(vm, p) { photoFor = p }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Whose turn", color = Palette.Muted, fontSize = 13.sp)
            for (p in listOf("A", "B")) {
                Segment("Player $p", vm.situation.activePlayer == p, Palette.player(p), Modifier.weight(1f)) { vm.setActivePlayer(p) }
            }
        }
        Text(
            "The board is optional. Its permanents react while the stack resolves (Academy Manufactor, Reckless Fireweaver, " +
                "death triggers) and can be targets. Tap a permanent to tap it, add counters or damage. Cards in a hand, " +
                "graveyard or exile are only needed when something looks at them (a graveyard target, a discard).",
            fontSize = 12.sp, color = Palette.Muted,
        )
    }
}

@Composable
private fun PlayerSection(p: String, right: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Surface)
            .border(1.dp, Palette.Border, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(Palette.player(p), 10.dp)
            Text("Player $p", fontWeight = FontWeight.SemiBold, color = Palette.Text, modifier = Modifier.weight(1f))
            Text(right, color = Palette.Muted)
        }
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditablePlayer(vm: AppViewModel, p: String, onPhoto: () -> Unit) {
    val s = vm.situation
    val life = s.life[p] ?: 20
    PlayerSection(p, "") {
        Stepper(life, onChange = { vm.setLife(p, it) }, min = -99, label = "Life")
        val cards = s.board.filter { it.controller == p && it.onBattlefield }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in cards) {
                val info = vm.info(c.card)
                val pt = info?.power()?.let { pw ->
                    val plus = c.plusCounters
                    "${(pw.toIntOrNull() ?: 0) + plus}/${(info.toughness()?.toIntOrNull() ?: 0) + plus}"
                }
                val extras = listOfNotNull(
                    pt, if (c.tapped) "tapped" else null, if (c.damage > 0) "${c.damage} dmg" else null,
                    c.counters.filterKeys { it != "+1/+1" }.entries.joinToString(" ") { "${it.value} ${it.key}" }.ifBlank { null },
                    if (c.owner != c.controller) "owner ${c.owner}" else null,
                )
                PermanentChip(c.card + if (extras.isNotEmpty()) " · " + extras.joinToString(" · ") else "", token = false) {
                    vm.selectedBoard = c.id
                }
            }
            PermanentChip("+ Add a permanent", token = false, dashed = true) { vm.searchFor(SearchTarget.Board(p)) }
            PermanentChip("From a photo", token = false, dashed = true, onClick = onPhoto)
        }
        // known cards in the other zones: targets in a graveyard (Deathrite Shaman), cards to discard, ...
        for (zone in listOf("hand", "graveyard", "exile")) {
            val inZone = s.board.filter { it.owner == p && it.zone == zone }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(zone.replaceFirstChar { it.uppercase() }, fontSize = 12.sp, color = Palette.Muted)
                if (zone == "hand" && inZone.isEmpty()) Text("(not tracked)", fontSize = 12.sp, color = Palette.Faint)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in inZone) PermanentChip(c.card, token = false) { vm.selectedBoard = c.id }
                PermanentChip("+ Add", token = false, dashed = true) { vm.searchFor(SearchTarget.Board(p, zone)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResolvedPlayer(vm: AppViewModel, p: String, pb: PlayerBoard) {
    PlayerSection(p, "${pb.life} life" + if (pb.poison > 0) " · ${pb.poison} poison" else "") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in pb.battlefield) PermanentChip(permanentLabel(c), token = c.token) {}
        }
        if (pb.battlefield.isEmpty()) Text("No permanents", color = Palette.Muted, fontSize = 13.sp)
        val hand = (pb.hand + if (pb.handUnknown > 0) listOf("${pb.handUnknown} unknown card${if (pb.handUnknown > 1) "s" else ""}") else emptyList())
        Text("Hand: " + hand.joinToString(", ").ifBlank { "empty" }, fontSize = 12.sp, color = Palette.Muted)
        Text("Graveyard: " + pb.graveyard.joinToString(", ").ifBlank { "empty" }, fontSize = 12.sp, color = Palette.Muted)
        if (pb.exile.isNotEmpty()) Text("Exile: " + pb.exile.joinToString(", "), fontSize = 12.sp, color = Palette.Muted)
        Text("Library: ${pb.librarySize} cards", fontSize = 12.sp, color = Palette.Muted)
    }
}

private fun permanentLabel(c: Permanent): String {
    val parts = mutableListOf<String>()
    if (c.power != null) parts += "${c.power}/${c.toughness}"
    if (c.tapped) parts += "tapped"
    if (c.damage > 0) parts += "${c.damage} dmg"
    c.counters.forEach { (k, v) -> parts += "$v $k" }
    c.owner?.let { parts += "owner $it" }
    return c.name + if (parts.isNotEmpty()) " · " + parts.joinToString(" · ") else ""
}

@Composable
private fun PermanentChip(label: String, token: Boolean, dashed: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Text(
        label,
        modifier = Modifier.clip(shape)
            .background(if (token) Color(0xFF1F2A22) else if (dashed) Color.Transparent else Color(0xFF232A35))
            .border(1.dp, if (token) Color(0xFF3F6B52) else Palette.BorderStrong, shape)
            .clickable(onClick = onClick).padding(horizontal = 11.dp, vertical = 9.dp),
        color = if (token) Color(0xFFBFE6CF) else if (dashed) Palette.Accent else Palette.Text, fontSize = 13.sp,
    )
}

/** Editing one permanent of the board. */
@Composable
fun BoardCardSheet(vm: AppViewModel, id: String) {
    val c = vm.situation.boardCard(id)
    if (c == null) {
        LaunchedEffect(Unit) { vm.selectedBoard = null }
        return
    }
    val info = vm.info(c.card)
    Sheet(c.card, onClose = { vm.selectedBoard = null }) {
        if (info != null) {
            Text(listOf(info.manaCost(), info.typeLine()).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 13.sp, color = Palette.Muted)
            Text(info.text(), fontSize = 13.sp, color = Palette.TextSoft)
        }
        if (!c.onBattlefield) {
            Text("In player ${c.owner}'s ${c.zone}.", fontSize = 13.sp, color = Palette.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DangerButton("Remove", Modifier.weight(1f)) { vm.removeBoardCard(id) }
                AccentButton("Done", Modifier.weight(1f)) { vm.selectedBoard = null }
            }
            return@Sheet
        }
        SectionLabel("Controlled by")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in listOf("A", "B")) Segment("Player $p", c.controller == p, Palette.player(p), Modifier.weight(1f)) { vm.setBoardController(id, p) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Segment("Untapped", !c.tapped, Palette.Accent, Modifier.weight(1f)) { if (c.tapped) vm.toggleTapped(id) }
            Segment("Tapped", c.tapped, Palette.Accent, Modifier.weight(1f)) { if (!c.tapped) vm.toggleTapped(id) }
        }
        Stepper(c.plusCounters, onChange = { vm.setCounter(id, "+1/+1", it) }, label = "+1/+1 counters")
        Stepper(c.counters["-1/-1"] ?: 0, onChange = { vm.setCounter(id, "-1/-1", it) }, label = "−1/−1 counters")
        if (info?.creature() == true) Stepper(c.damage, onChange = { vm.setDamage(id, it) }, label = "Damage")
        if (info?.loyalty() != null) Stepper(c.counters["LOYALTY"] ?: (info.loyalty().toIntOrNull() ?: 0), onChange = { vm.setCounter(id, "LOYALTY", it) }, label = "Loyalty")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DangerButton("Remove", Modifier.weight(1f)) { vm.removeBoardCard(id) }
            AccentButton("Done", Modifier.weight(1f)) { vm.selectedBoard = null }
        }
    }
}
