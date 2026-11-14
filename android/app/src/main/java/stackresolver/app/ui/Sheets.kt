package stackresolver.app.ui

// The bottom sheets of the main screen and the buttons they share. A sheet slides up over the stack:
//   ItemSheet      edit one stack item (controller, modes, X, targets, ...)
//   ObjectSheet    look at an engine stack object while resolving (read only)
//   QuestionSheet  answer a decision the engine asked for
//   FailureSheet   the engine's problems, each linking to the item to fix
//   SummarySheet   the totals, assumptions, warnings and log after the last step
// `Sheets(vm)` picks the one to show from fields of the view model; MainScreen calls it. Nothing here
// decides a rule: the options come from the engine's card info (`vm.option`, `vm.targetSpecs`) and the
// engine has the last word on whether a choice is legal. For how to read the Compose code see CardViews.kt.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import stackresolver.app.AppViewModel
import stackresolver.app.model.Question
import stackresolver.app.model.StackItem

// `when` without a subject picks the first branch whose condition is true, so the order here is the priority:
// a question beats a failure, which beats the summary, then the item, board card and object sheets.
/** Every bottom sheet of the main screen; at most one is open. */
@Composable
fun Sheets(vm: AppViewModel) {
    val r = vm.resolution
    when {
        r != null && r.asking && r.result.question != null -> QuestionSheet(vm, r.result.question)
        vm.showFailure && vm.failure != null -> FailureSheet(vm)
        vm.showSummary && r != null -> SummarySheet(vm)
        // `vm.selected!!` is safe here (just checked); if the item vanished (removed elsewhere) the sheet closes itself
        // with a LaunchedEffect, which runs once after this composition and clears the selection.
        vm.selected != null -> {
            val item = vm.situation.item(vm.selected!!)
            if (item != null) ItemSheet(vm, item) else LaunchedEffect(Unit) { vm.selected = null }
        }
        vm.selectedBoard != null -> BoardCardSheet(vm, vm.selectedBoard!!)
        vm.selectedObject != null && r != null -> ObjectSheet(vm, vm.selectedObject!!)
    }
}

/**
 * A modal bottom sheet with a title. [onClose] is called when the user swipes it away or taps outside; pass
 * `null` for a sheet that cannot be dismissed (the sheet then refuses the "hidden" state). [content] is a
 * `ColumnScope` lambda: it is written as if inside a Column, which this function provides (scrollable).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onClose: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    // `skipPartiallyExpanded`: open straight to full height. `confirmValueChange` can veto a state change (here: hiding).
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { onClose != null || it != androidx.compose.material3.SheetValue.Hidden })
    ModalBottomSheet(
        onDismissRequest = { onClose?.invoke() },
        sheetState = state,
        containerColor = Palette.Sheet,
        contentColor = Palette.Text,
        scrimColor = Color(0xA305070A),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 30.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Text)
            content()
        }
    }
}

// ---- a stack item being edited ----------------------------------------------------------------------

/**
 * The sheet of one stack item. It shows only the sections the card's option offers: who controls it,
 * where it is activated from, cast now or already cast, modes, X, kicker, targets per targeting part
 * and the paid objects the engine asks for. Every tap calls a `vm.set...` function, which edits the
 * situation; the sheet redraws from the new situation. `@OptIn(ExperimentalLayoutApi::class)` is
 * needed because FlowRow (chips that wrap onto several lines) is still marked experimental.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemSheet(vm: AppViewModel, item: StackItem) {
    val s = vm.situation
    val option = vm.option(item)
    val pos = s.stack.indexOfFirst { it.uid == item.uid }
    Sheet(if (item.isSpell) item.face ?: item.card else item.card, onClose = { vm.selected = null }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            KindPill(item.kind, item.label)
            Text(if (pos == 0) "Top of the stack: resolves next" else "Position ${pos + 1} from the top", fontSize = 13.sp, color = Palette.Muted)
        }
        Text(item.text.ifBlank { option?.text() ?: "" }, fontSize = 13.sp, color = Palette.TextSoft)

        SectionLabel("Controlled by")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in listOf("A", "B")) {
                Segment("Player $p", item.controller == p, Palette.player(p), Modifier.weight(1f)) { vm.setController(item.uid, p) }
            }
        }

        // Permanents on the board with this card's name: an ability may be activated from one of them (costs paid now).
        val sources = s.permanents.filter { it.card == item.card }
        if (item.kind == "ability" && sources.isNotEmpty()) {
            SectionLabel("Activated from")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Outside the game", item.source == null, onClick = { vm.setSource(item.uid, null) })
                for (p in sources) Chip("${p.card} (${p.controller}'s battlefield)", item.source == p.id, onClick = { vm.setSource(item.uid, p.id) })
            }
            Text(
                if (item.source != null) "Activated now from the permanent on the board: its costs are paid now (tapping, sacrificing it), " +
                    "so what that triggers happens too."
                else "Put on the stack with its costs already paid; the permanent on the board is not involved.",
                fontSize = 12.sp, color = Palette.Muted,
            )
        }

        if (item.isSpell) {
            SectionLabel("How it got on the stack")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Segment("Already cast", !item.cast, Palette.Accent, Modifier.weight(1f)) { vm.setCast(item.uid, false) }
                Segment("Cast now", item.cast, Palette.Accent, Modifier.weight(1f)) { vm.setCast(item.uid, true) }
            }
            Text(
                if (item.cast) "Cast for real: the permanents on the board see it being cast, and their triggers (Young Pyromancer, " +
                    "\"whenever an opponent casts\", ...) go on the stack above it."
                else "Put on the stack as already cast: nothing triggers now. If casting it triggered something, add that trigger too, or choose \"Cast now\".",
                fontSize = 12.sp, color = Palette.Muted,
            )
        }

        if (option != null && option.modes().isNotEmpty()) {
            val min = option.minModes()
            val max = option.maxModes()
            SectionLabel(if (min == max) "Choose $max mode${if (max > 1) "s" else ""}" else "Choose $min to $max modes")
            option.modes().forEachIndexed { i, m ->
                Chip(m, (i + 1) in item.modes, onClick = { vm.toggleMode(item.uid, i + 1) }, modifier = Modifier.fillMaxWidth())
            }
        }

        if (option?.xRequired() == true) {
            SectionLabel("X")
            Stepper(item.x ?: 0, onChange = { vm.setX(item.uid, it) })
        }

        if (option != null && option.kicker().isNotEmpty()) {
            SectionLabel("Optional costs paid")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Not kicked", item.kicker == 0, onClick = { vm.setKicker(item.uid, 0) })
                option.kicker().forEachIndexed { i, k -> Chip(k, item.kicker == i + 1, onClick = { vm.setKicker(item.uid, i + 1) }) }
            }
        }

        // One block per targeting part: the engine's TargetSpec says what may be chosen (players, permanents, cards in
        // other zones, objects on the stack, "does not matter"). We only list candidates; the engine checks them when it runs.
        val specs = vm.targetSpecs(item)
        specs.forEachIndexed { part, spec ->
            val chosen = item.targets.getOrNull(part) ?: emptyList()
            SectionLabel(spec.prompt().replaceFirstChar { it.uppercase() } + if (spec.max() > 1) " (up to ${spec.max()})" else "")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (spec.canTargetPlayers()) {
                    for (p in listOf("A", "B")) Chip("Player $p", p in chosen, onClick = { vm.setTarget(item.uid, part, p, spec.max()) })
                }
                for (c in s.board.filter { vm.matchesBoardCard(spec, it) }) {
                    val where = if (c.onBattlefield) c.controller else "${c.owner}'s ${c.zone}"
                    Chip("${c.card} ($where)", c.id in chosen, onClick = { vm.setTarget(item.uid, part, c.id, spec.max()) })
                }
                if (spec.onStack()) {
                    for (below in s.below(item.uid).filter { vm.matchesStackKind(spec, it.kind) }) {
                        val label = (below.face ?: below.card) + if (below.isSpell) " (${below.controller})" else " (${below.kind}, ${below.controller})"
                        Chip(label, below.ref in chosen, onClick = { vm.setTarget(item.uid, part, below.ref, spec.max()) })
                    }
                }
                spec.generic()?.let { g -> Chip("Does not matter", g in chosen, onClick = { vm.setTarget(item.uid, part, g, spec.max()) }) }
            }
            if (spec.onStack() && s.below(item.uid).none { vm.matchesStackKind(spec, it.kind) }) {
                Text("Nothing below it on the stack can be its target. Put the object it targets on the stack first, below this one.",
                    fontSize = 12.sp, color = Palette.Muted)
            }
            val zones = spec.zones().filter { it != "battlefield" && it != "stack" }
            if (zones.isNotEmpty() && s.board.none { vm.matchesBoardCard(spec, it) }) {
                Text("Its target is a card in a ${zones.joinToString(" or ")}: add one in the Board view first.", fontSize = 12.sp, color = Palette.Muted)
            }
        }

        val problems = vm.problemsOf(item)
        for (p in problems) {
            Text(cleanEngineText(p.message), fontSize = 13.sp, color = Palette.DangerText,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Palette.DangerBg).padding(10.dp))
        }
        // paid objects the effect looks at (Fling: the sacrificed creature): asked by the engine, kept once named
        // the engine reports a missing cost object as a problem at `...costs.<kind>`; once named it stays in item.costs
        val costKinds = (problems.mapNotNull { it.costKind } + item.costs.keys).distinct()
        for (kind in costKinds) {
            SectionLabel("Paid with ($kind): pick it on player ${item.controller}'s board")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in s.board.filter { it.controller == item.controller && (it.onBattlefield || kind == "discard") }) {
                    Chip(c.card, c.id in (item.costs[kind] ?: emptyList()), onClick = { vm.setCost(item.uid, kind, c.id) })
                }
            }
            if (s.board.none { it.controller == item.controller }) {
                Text("Add the permanent to player ${item.controller}'s board first (Board view).", fontSize = 12.sp, color = Palette.Muted)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
            DangerButton("Remove from stack", Modifier.weight(1f)) { vm.remove(item.uid) }
            AccentButton("Done", Modifier.weight(1f)) { vm.selected = null }
        }
        if (pos > 0) {
            Text("Move to the top", color = Palette.Info, fontSize = 14.sp, modifier = Modifier.clickable { vm.move(item.uid, 0) }.padding(vertical = 6.dp))
        }
    }
}

/** One of two or three mutually exclusive buttons in a row (controller A/B, already cast / cast now); [on] marks the chosen one. */
@Composable
fun Segment(label: String, on: Boolean, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier.height(44.dp).clip(shape).background(if (on) Color(0xFF232A35) else Palette.SurfaceHigh)
            .border(if (on) 2.dp else 1.dp, if (on) color else Palette.BorderStrong, shape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontWeight = FontWeight.SemiBold, color = if (on) Color(0xFFF3F4F6) else Palette.Muted)
    }
}

/** A number with minus and plus buttons (X, counters, damage). `onChange` is called with the new value; it never goes below [min]. */
@Composable
fun Stepper(value: Int, onChange: (Int) -> Unit, min: Int = 0, label: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (label != null) Text(label, color = Palette.TextSoft, fontSize = 14.sp, modifier = Modifier.padding(end = 4.dp))
        StepButton("−") { if (value > min) onChange(value - 1) }
        Text("$value", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Text, modifier = Modifier.padding(horizontal = 6.dp))
        StepButton("+") { onChange(value + 1) }
    }
}

// a square button of the stepper
@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Palette.SurfaceHigh)
            .border(1.dp, Palette.BorderStrong, RoundedCornerShape(12.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 20.sp, color = Palette.Text) }
}

/** The main (amber) button; a grey, inert one when [enabled] is false. */
@Composable
fun AccentButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.height(50.dp).clip(RoundedCornerShape(14.dp)).background(if (enabled) Palette.Accent else Color(0xFF2A2F38))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (enabled) Palette.OnAccent else Palette.Faint, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
}

/** The red-tinted button for a destructive action (remove). */
@Composable
fun DangerButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(50.dp).clip(RoundedCornerShape(14.dp)).background(Palette.DangerBg)
            .border(1.dp, Palette.DangerBorder, RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Palette.DangerText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
}

// ---- an engine object while resolving ---------------------------------------------------------------

/** Read-only sheet for an object of the engine's stack while resolving: its text, targets and card data. */
@Composable
private fun ObjectSheet(vm: AppViewModel, index: Int) {
    val o = vm.resolution?.stack?.getOrNull(index)
    if (o == null) {
        LaunchedEffect(Unit) { vm.selectedObject = null }
        return
    }
    Sheet(o.name, onClose = { vm.selectedObject = null }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            KindPill(o.kind)
            ControllerBadge(o.controller)
            Text(if (index == 0) "Top of the stack: resolves next" else "Position ${index + 1} from the top", fontSize = 13.sp, color = Palette.Muted)
        }
        Text(cleanEngineText(o.text), fontSize = 14.sp, color = Palette.TextSoft)
        if (o.targets.isNotEmpty()) {
            SectionLabel("Targets")
            Text(o.targets.joinToString(", ") { refLabel(vm, it) }, fontSize = 14.sp, color = Palette.Text)
        }
        vm.info(o.name)?.let { info ->
            SectionLabel("Card")
            Text(listOf(info.manaCost(), info.typeLine()).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 13.sp, color = Palette.Muted)
            Text(info.text(), fontSize = 13.sp, color = Palette.TextSoft)
        }
        Text("To change the stack, go back with \"Edit stack\".", fontSize = 12.sp, color = Palette.Muted)
    }
}

// ---- a question during resolution -------------------------------------------------------------------

/**
 * Shows the engine's question and collects the answer in the form the question needs: yes/no buttons, an
 * ordering with up/down arrows, one choice, or several (min..max). Answering calls `vm.answer`, which adds
 * the answer to the scenario's `choices` and runs the engine again. "Let the engine decide" sends the magic
 * answer `default`; "Change the previous answer" calls `vm.undoAnswer`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionSheet(vm: AppViewModel, q: Question) {
    Sheet("Question", onClose = { vm.dismissQuestion() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ControllerBadge(q.player)
            Text(listOfNotNull("Player ${q.player}", q.source?.let { cleanEngineText(it) }).joinToString(" · "), fontSize = 13.sp, color = Palette.Muted)
        }
        Text(cleanEngineText(q.prompt), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
        // shows an option's label, falling back to its raw value
        val labelOf = { v: String -> cleanEngineText(q.options.firstOrNull { it.value == v }?.label ?: v) }
        when {
            q.yesNo -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AccentButton(labelOf("yes").replaceFirstChar { it.uppercase() }, Modifier.weight(1f), enabled = !vm.busy) { vm.answer(listOf("yes")) }
                SecondaryButton(labelOf("no").replaceFirstChar { it.uppercase() }, Modifier.weight(1f)) { if (!vm.busy) vm.answer(listOf("no")) }
            }
            q.order -> {
                // `remember(q)`: the working order restarts if a different question is shown. Starts from the engine's own default order.
                var order by remember(q) { mutableStateOf(q.default.ifEmpty { q.options.map { it.value } }) }
                SectionLabel("First on the stack at the top of this list; the last one ends on top of the stack and resolves first")
                order.forEachIndexed { i, v ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.SurfaceHigh).border(1.dp, Palette.Border, RoundedCornerShape(12.dp)).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${i + 1}. ${labelOf(v)}", Modifier.weight(1f).padding(vertical = 10.dp), fontSize = 13.sp, color = Palette.Text)
                        IconButton(onClick = { if (i > 0) order = order.toMutableList().also { it.add(i - 1, it.removeAt(i)) } }) {
                            Icon(Icons.Default.KeyboardArrowUp, "Move up", tint = Palette.TextSoft)
                        }
                        IconButton(onClick = { if (i < order.size - 1) order = order.toMutableList().also { it.add(i + 1, it.removeAt(i)) } }) {
                            Icon(Icons.Default.KeyboardArrowDown, "Move down", tint = Palette.TextSoft)
                        }
                    }
                }
                AccentButton("Use this order", Modifier.fillMaxWidth(), enabled = !vm.busy) { vm.answer(order) }
            }
            q.max <= 1 -> q.options.forEach { o ->
                Chip(cleanEngineText(o.label), false, onClick = { if (!vm.busy) vm.answer(listOf(o.value)) }, modifier = Modifier.fillMaxWidth())
            }
            else -> {
                var picked by remember(q) { mutableStateOf(emptyList<String>()) }
                SectionLabel(if (q.min == q.max) "Choose ${q.max}" else "Choose ${q.min} to ${q.max}")
                q.options.forEach { o ->
                    Chip(cleanEngineText(o.label), o.value in picked, onClick = {
                        picked = if (o.value in picked) picked - o.value else if (picked.size < q.max) picked + o.value else picked
                    }, modifier = Modifier.fillMaxWidth())
                }
                AccentButton("Confirm", Modifier.fillMaxWidth(), enabled = !vm.busy && picked.size >= q.min) { vm.answer(picked) }
            }
        }
        val dflt = q.default.joinToString(", ") { labelOf(it) }
        Text(
            "Let the engine decide" + if (dflt.isNotBlank()) " (it would choose: $dflt)" else "",
            color = Palette.Info, fontSize = 14.sp,
            modifier = Modifier.clickable { if (!vm.busy) vm.answer(listOf("default")) }.padding(vertical = 8.dp),
        )
        if (vm.resolution?.choices?.isNotEmpty() == true) {
            Text("Change the previous answer", color = Palette.Info, fontSize = 14.sp,
                modifier = Modifier.clickable { if (!vm.busy) vm.undoAnswer() }.padding(vertical = 4.dp))
        }
        Text("Mana is not tracked: paying just means it was paid. Your answer is saved with the stack, so the same result comes out every time.",
            fontSize = 12.sp, color = Palette.Muted)
    }
}

// ---- problems ---------------------------------------------------------------------------------------

/** Lists why the stack could not be resolved as entered; a problem about a stack item is a button that opens that item's sheet. */
@Composable
private fun FailureSheet(vm: AppViewModel) {
    val f = vm.failure ?: return
    val title = when (f.status) {
        "needs_input" -> "Something still has to be chosen"
        "invalid_scenario" -> "This stack is not possible"
        "unsupported" -> "Not supported yet"
        "incomplete_information" -> "The result depends on hidden cards"
        else -> "The engine stopped with an error"
    }
    Sheet(title, onClose = { vm.showFailure = false }) {
        for (p in f.problems) {
            val item = vm.itemOf(p)
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.SurfaceHigh).border(1.dp, Palette.Border, RoundedCornerShape(12.dp))
                    .then(if (item != null) Modifier.clickable { vm.showFailure = false; vm.selected = item.uid } else Modifier).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (item != null) Text((item.face ?: item.card) + " · tap to fix", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Palette.Accent)
                Text(cleanEngineText(p.message), fontSize = 13.sp, color = Palette.TextSoft)
            }
        }
        if (f.problems.isEmpty()) Text("Status: ${f.status}", color = Palette.TextSoft)
        f.assumptions.forEach { Text("Assumed: ${cleanEngineText(it)}", fontSize = 12.sp, color = Palette.Muted) }
        AccentButton("Back to the stack", Modifier.fillMaxWidth()) { vm.showFailure = false }
    }
}

// ---- the final summary ------------------------------------------------------------------------------

/** The end-of-resolution report: totals, the steps in words, assumptions, warnings, the engine's own choices and the log. */
@Composable
private fun SummarySheet(vm: AppViewModel) {
    val r = vm.resolution ?: return
    val res = r.result
    Sheet("Result", onClose = { vm.showSummary = false }) {
        Text("${res.steps.size} step${if (res.steps.size == 1) "" else "s"}" + if (r.choices.isNotEmpty()) ", ${r.choices.size} answer${if (r.choices.size == 1) "" else "s"} given" else "",
            fontSize = 13.sp, color = Palette.Muted)
        res.totalChanges?.let { ch ->
            for ((p, d) in ch.life) Line(if (d < 0) "Player $p loses ${-d} life (${r.life(p)})" else "Player $p gains $d life (${r.life(p)})", if (d < 0) -1 else 1)
            for (c in ch.created) Line("${c.name} created (${c.to})", 1)
            for (m in ch.moved) Line("${m.name}: ${m.from} → ${m.to}", 0)
            if (ch.isEmpty) Text("Nothing changed on the board.", color = Palette.TextSoft, fontSize = 13.sp)
        }
        // Opened from the life counter: write the life changes back to the two players' panels.
        if (vm.canApplyToLife) AccentButton("Apply to life counter", Modifier.fillMaxWidth()) { vm.applyToLife() }
        SectionLabel("Steps")
        res.steps.forEach { s ->
            Text("${s.number}. ${cleanEngineText(s.resolvedText)}" + if (s.fizzled) " (countered on resolution)" else "", fontSize = 13.sp, color = Palette.TextSoft)
        }
        if (res.assumptions.isNotEmpty()) {
            SectionLabel("Assumed")
            res.assumptions.forEach { Text("• ${cleanEngineText(it)}", fontSize = 13.sp, color = Palette.TextSoft) }
        }
        if (res.warnings.isNotEmpty()) {
            SectionLabel("Warnings")
            res.warnings.forEach { Text("• ${cleanEngineText(it)}", fontSize = 13.sp, color = Palette.DangerText) }
        }
        if (res.aiDecisions.isNotEmpty()) {
            SectionLabel("Chosen by the engine")
            res.aiDecisions.forEach { Text("• ${cleanEngineText(it)}", fontSize = 13.sp, color = Palette.TextSoft) }
        }
        // local to this sheet: whether the game log is unfolded
        var log by remember { mutableStateOf(false) }
        Text(if (log) "Hide the game log" else "Show the game log", color = Palette.Info, fontSize = 14.sp,
            modifier = Modifier.clickable { log = !log }.padding(vertical = 4.dp))
        if (log) res.log.forEach { Text(cleanEngineText(it), fontSize = 12.sp, color = Palette.Muted) }
        Text("Result computed by the Forge rules engine (${res.engine}). If it looks wrong, please report it.", fontSize = 12.sp, color = Palette.Muted)
    }
}

// A bullet line of the summary: tone > 0 green (gain), < 0 red (loss), 0 neutral.
@Composable
private fun Line(text: String, tone: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(if (tone > 0) Palette.Gain else if (tone < 0) Palette.Loss else Palette.Info)
        Text(text, fontSize = 13.sp, color = Palette.Text)
    }
}
