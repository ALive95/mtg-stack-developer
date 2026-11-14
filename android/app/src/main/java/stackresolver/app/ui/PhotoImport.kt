// PhotoImport.kt: the full-screen "From a photo" flow of the Board view.
//
// Steps: choose (take a photo or pick one) -> reading (progress) -> review (the photo with boxes around
// the titles that were read, one row per card found, checkboxes, whose battlefield) -> "Add N cards".
// Nothing touches the situation until the user presses Add; then the existing view-model function
// addBoardCards puts all checked permanents on the chosen player's battlefield in one edit; checked instants
// and sorceries are put on the stack as their spell (vm.add), in reading order.
//
// The flow is shown in a Compose Dialog that covers the whole screen, owned by BoardView, so the
// app's navigation does not change. All the thinking (which lines are cards, how sure we are) is in
// model/PhotoCards.kt; reading the pixels is in photo/. This file is only screens and buttons.
package stackresolver.app.ui

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import stackresolver.app.AppViewModel
import stackresolver.app.engine.EngineHost
import stackresolver.app.model.Confidence
import stackresolver.app.model.MemoMatcher
import stackresolver.app.model.PhotoCards
import stackresolver.app.model.RecognisedCard
import stackresolver.app.photo.MlKitTextReader
import stackresolver.app.photo.PhotoBitmaps
import stackresolver.app.photo.PhotoScanner
import stackresolver.app.photo.TitleLookup
import stackresolver.core.CardCatalog
import java.io.File

private const val TAG = "StackResolver"

/** Where the flow is: nothing chosen yet, working on a photo, reviewing what was found, or failed. */
private sealed interface Stage {
    data object Choose : Stage
    data class Working(val message: String) : Stage
    /** [permanent]: for every name that may be chosen in a row, whether the card can be on the battlefield. */
    class Review(val bitmap: Bitmap, val cards: List<RecognisedCard>, val permanent: Map<String, Boolean>) : Stage
    data class Failed(val message: String) : Stage
}

/**
 * The whole flow in a full-screen dialog. [player] is the battlefield the entry button belonged to;
 * the user can change it in the review. Closing (the X, or Back) throws everything away.
 */
@Composable
fun PhotoImportDialog(vm: AppViewModel, player: String, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        // usePlatformDefaultWidth = false: use the whole screen width instead of a narrow dialog box
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Box(Modifier.fillMaxSize().background(Palette.Background).systemBarsPadding()) {
            PhotoImportContent(vm, player, onClose)
        }
    }
}

@Composable
private fun PhotoImportContent(vm: AppViewModel, player: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<Stage>(Stage.Choose) }
    // Survives the app being recreated while the camera is open (the system may kill us to free memory).
    var capturePath by rememberSaveable { mutableStateOf<String?>(null) }
    val reader = remember { MlKitTextReader() }
    DisposableEffect(Unit) { onDispose { reader.close() } }

    /** Reads the photo at [uri], finds the cards, and moves to the review. */
    fun process(uri: android.net.Uri, cleanup: File? = null) {
        stage = Stage.Working("Opening the photo")
        scope.launch {
            try {
                // One cache for the whole scan: each distinct text is looked up in the card index once. The index belongs
                // to the engine thread; lines that cannot be titles by their shape are not even sent to it.
                val memo = MemoMatcher { text, exactOnly -> CardCatalog.matchTitle(text, exactOnly) }
                val lookup = TitleLookup { texts ->
                    EngineHost.onEngineThread {
                        texts.map { t -> if (!CardCatalog.mayBeTitle(t)) null else memo(t, false).firstOrNull()?.let { PhotoCards.confidenceOf(it) } }
                    }
                }
                val scan = PhotoScanner.scan(context, uri, reader, lookup) { stage = Stage.Working(it) }
                stage = Stage.Working("Matching the names")
                val matchStart = System.nanoTime()
                val (cards, permanent) = EngineHost.onEngineThread {
                    val found = PhotoCards.recognise(scan.lines, memo)
                    // instants and sorceries cannot go to the battlefield: they are offered for the stack instead
                    found to found.flatMap { listOf(it.name) + it.alternatives }.distinct().associateWith { CardCatalog.isPermanent(it) }
                }
                val t = scan.timing
                val matchMs = t.matchMs + (System.nanoTime() - matchStart) / 1_000_000
                Log.i(TAG, "photo timing: decode ${t.decodeMs} ms, ocr ${t.ocrMs} ms, crops ${t.cropMs} ms (${t.crops} crops), match $matchMs ms (${memo.size} distinct texts)")
                Log.i(TAG, "photo: ${scan.lines.size} text lines, ${cards.size} cards")
                for (c in cards) Log.d(TAG, "photo card: ${c.name} (${c.confidence}) read as \"${c.readText}\" sideways=${c.sideways} ${c.note ?: ""}")
                stage = Stage.Review(scan.bitmap, cards, permanent)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) { // includes OutOfMemoryError on a very large photo
                Log.e(TAG, "photo import failed", t)
                stage = Stage.Failed(t.message ?: t.toString())
            } finally {
                cleanup?.delete()
            }
        }
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = capturePath
        capturePath = null
        if (saved && path != null) {
            val file = File(path)
            process(PhotoBitmaps.uriFor(context, file), cleanup = file)
        } else {
            path?.let { File(it).delete() }
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) process(uri)
    }
    val startCamera = {
        val file = PhotoBitmaps.newCaptureFile(context)
        capturePath = file.absolutePath
        try {
            takePicture.launch(PhotoBitmaps.uriFor(context, file))
        } catch (e: ActivityNotFoundException) {
            stage = Stage.Failed("There is no camera app on this device. Use \"Pick a photo\" instead.")
        }
    }
    val startPicker = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Cards from a photo", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = Palette.Text, modifier = Modifier.weight(1f))
            Box(
                Modifier.size(48.dp).clickable(onClick = onClose).semantics { contentDescription = "Close the photo import" },
                contentAlignment = Alignment.Center,
            ) { Text("✕", fontSize = 20.sp, color = Palette.Muted) }
        }
        when (val s = stage) {
            Stage.Choose -> ChooseStage(startCamera, startPicker)
            is Stage.Working -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = Palette.Accent)
                Text(s.message, color = Palette.Text, fontSize = 15.sp)
                Text("This happens on your phone; nothing is uploaded.", color = Palette.Muted, fontSize = 12.sp)
            }
            is Stage.Failed -> Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("The photo could not be read", color = Palette.DangerText, fontWeight = FontWeight.SemiBold)
                Text(s.message, color = Palette.Muted, fontSize = 13.sp)
                ChooseStage(startCamera, startPicker)
            }
            is Stage.Review -> ReviewStage(vm, s, player, onClose, startCamera, startPicker)
        }
    }
}

@Composable
private fun ChooseStage(takePhoto: () -> Unit, pickPhoto: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Photograph the battlefield, or pick a photo you already have. The card names are read on this phone " +
                "and matched against the card list; you review them before anything is added.",
            fontSize = 13.sp, color = Palette.Muted,
        )
        Text(
            "Works best with sharp, well-lit photos where every title is readable. Cards that cover each other " +
                "are found when their title shows.",
            fontSize = 12.sp, color = Palette.Faint,
        )
        AccentButton("Take a photo", Modifier.fillMaxWidth().semantics { contentDescription = "Take a photo with the camera" }, onClick = takePhoto)
        PhotoSecondaryButton("Pick a photo", Modifier.fillMaxWidth().semantics { contentDescription = "Pick a photo from the gallery" }, onClick = pickPhoto)
    }
}

/** A button less prominent than [AccentButton]. */
@Composable
private fun PhotoSecondaryButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.height(50.dp).clip(shape).background(Palette.SurfaceHigh).border(1.dp, Palette.BorderStrong, shape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Palette.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
}

/** One review row: a recognised card plus the user's choices about it. */
private class ReviewItem(val card: RecognisedCard, private val permanentByName: Map<String, Boolean>) {
    var name by mutableStateOf(card.name)

    /** Whether the card (under the name currently chosen) can be on the battlefield; if not it can go on the stack. */
    val isPermanent: Boolean get() = permanentByName[name] ?: true

    // Ticked by default only when we are sure of the name AND it is a permanent: a Lightning Bolt in a photo is
    // probably on the table as a spell that was cast or in a graveyard, not a permanent.
    var checked by mutableStateOf(card.checked && (permanentByName[card.name] ?: true))
    var tapped by mutableStateOf(false) // starts off even when the title reads sideways: that is only a hint
    /** The card's name as read first, then the other candidates: what the chips offer. */
    val options: List<String> = listOf(card.name) + card.alternatives
}

@Composable
private fun ReviewStage(
    vm: AppViewModel,
    stage: Stage.Review,
    initialPlayer: String,
    onClose: () -> Unit,
    takePhoto: () -> Unit,
    pickPhoto: () -> Unit,
) {
    val rows = remember(stage) { stage.cards.map { ReviewItem(it, stage.permanent) } }
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) } // true while the stack items are being built, so Add cannot be pressed twice
    var player by remember { mutableStateOf(initialPlayer) }
    var highlighted by remember { mutableIntStateOf(-1) }
    val chosen = rows.filter { it.checked }
    val toBoard = chosen.filter { it.isPermanent }
    val toStack = chosen.filter { !it.isPermanent }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PhotoWithBoxes(stage.bitmap, rows, highlighted)
            if (rows.isEmpty()) {
                Text("No cards recognised", fontWeight = FontWeight.SemiBold, color = Palette.Text, fontSize = 16.sp)
                Text(
                    "No line of text matched a card name. Try again closer to the cards, in better light, with every " +
                        "title unobstructed, or add the cards by name with \"+ Add a permanent\".",
                    fontSize = 13.sp, color = Palette.Muted,
                )
            } else {
                Text(
                    "${rows.size} card${if (rows.size > 1) "s" else ""} found. Tick the ones to add. Unsure ones and spells (instants and " +
                        "sorceries) are not ticked; a ticked spell goes on the stack. Tap a suggestion if one of those is right.",
                    fontSize = 12.sp, color = Palette.Muted,
                )
                rows.forEachIndexed { i, row -> ReviewRow(row, selected = i == highlighted) { highlighted = i } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhotoSecondaryButton("Take another", Modifier.weight(1f), onClick = takePhoto)
                PhotoSecondaryButton("Pick another", Modifier.weight(1f), onClick = pickPhoto)
            }
        }
        Column(
            Modifier.fillMaxWidth().background(Palette.Surface).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Battlefield of", color = Palette.Muted, fontSize = 13.sp)
                for (p in listOf("A", "B")) Segment("Player $p", player == p, Palette.player(p), Modifier.weight(1f)) { player = p }
            }
            // the label says what will happen: "Add 5 permanents, 2 to the stack", "Add 1 permanent", "Put 2 on the stack"
            val label = when {
                chosen.isEmpty() -> "Add cards"
                toStack.isEmpty() -> "Add ${toBoard.size} permanent${if (toBoard.size > 1) "s" else ""}"
                toBoard.isEmpty() -> "Put ${toStack.size} on the stack"
                else -> "Add ${toBoard.size} permanent${if (toBoard.size > 1) "s" else ""}, ${toStack.size} to the stack"
            }
            AccentButton(
                label,
                Modifier.fillMaxWidth().semantics { contentDescription = "Add the ticked cards: permanents to player $player's battlefield, spells to the stack" },
                enabled = chosen.isNotEmpty() && !adding,
            ) {
                adding = true
                // permanents: one edit; the tapped indices refer to the list handed over, in order
                if (toBoard.isNotEmpty()) {
                    vm.addBoardCards(toBoard.map { it.name }, player, toBoard.withIndex().filter { it.value.tapped }.map { it.index }.toSet())
                }
                // spells: as the card's spell, on top of the stack in reading order (the CardInfo comes from the engine thread)
                scope.launch {
                    for (r in toStack) {
                        val info = EngineHost.info(r.name)
                        val option = info?.options()?.firstOrNull { it.kind() == "spell" }
                        if (info != null && option != null) vm.add(info, option)
                    }
                    onClose()
                }
            }
        }
    }
}

/** The photo with a box around every title that was read: green when the row is ticked, amber when not, thick for the selected row. */
@Composable
private fun PhotoWithBoxes(bitmap: Bitmap, rows: List<ReviewItem>, highlighted: Int) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // aspectRatio keeps the photo's shape; heightIn stops a portrait photo from filling the screen
        Box(Modifier.heightIn(max = 340.dp).aspectRatio(bitmap.width.toFloat() / bitmap.height).clip(RoundedCornerShape(10.dp))) {
            Image(image, contentDescription = "The photo", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            Canvas(Modifier.fillMaxSize()) {
                // polygons are in bitmap pixels; the canvas is smaller
                val sx = size.width / bitmap.width
                val sy = size.height / bitmap.height
                rows.forEachIndexed { i, row ->
                    val color = if (row.checked) Palette.Gain else Palette.Accent
                    for (outline in row.card.outlines) {
                        val path = Path().apply {
                            outline.forEachIndexed { k, p -> if (k == 0) moveTo(p.x * sx, p.y * sy) else lineTo(p.x * sx, p.y * sy) }
                            close()
                        }
                        // a dark outline under the coloured one keeps the box visible on any photo
                        drawPath(path, Color.Black, style = Stroke(width = if (i == highlighted) 8f else 5f))
                        drawPath(path, color, style = Stroke(width = if (i == highlighted) 5f else 3f))
                    }
                    if (i == highlighted && row.card.outlines.isNotEmpty()) {
                        val p = row.card.outlines[0][0]
                        drawCircle(color, radius = 9f, center = Offset(p.x * sx, p.y * sy))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewRow(row: ReviewItem, selected: Boolean, onSelect: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Palette.Surface)
            .border(if (selected) 2.dp else 1.dp, if (selected) Palette.Accent else Palette.Border, shape)
            .clickable(onClick = onSelect).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Checkbox(
            checked = row.checked,
            onCheckedChange = { row.checked = it },
            colors = CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent),
            modifier = Modifier.semantics { contentDescription = "Add ${row.name}" },
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.name, color = Palette.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            val c = row.card
            val confColor = when (c.confidence) { Confidence.HIGH -> Palette.Gain; Confidence.MEDIUM -> Palette.Info; Confidence.LOW -> Palette.Accent }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.confidence.label, color = confColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("read as \"${c.readText}\"", color = Palette.Muted, fontSize = 12.sp)
            }
            c.note?.let { Text(it, color = Palette.Faint, fontSize = 12.sp) }
            if (!row.isPermanent) Text("not a permanent: tick to put it on the stack", color = Palette.Info, fontSize = 12.sp)
            if (row.options.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (alt in row.options.filter { it != row.name }) {
                        Text(
                            alt, color = Palette.Info, fontSize = 13.sp,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, Palette.BorderStrong, RoundedCornerShape(8.dp))
                                .clickable { row.name = alt; row.checked = true }
                                .semantics { contentDescription = "Use $alt instead" }.padding(horizontal = 9.dp, vertical = 7.dp),
                        )
                    }
                }
            }
            if (c.sideways && row.isPermanent) {
                // only a hint: the title reads vertically, so the card may be tapped
                val shapeChip = RoundedCornerShape(8.dp)
                Text(
                    if (row.tapped) "Tapped (tap to untap)" else "Looks sideways: tap if it is tapped",
                    color = if (row.tapped) Palette.OnAccent else Palette.TextSoft, fontSize = 12.sp,
                    modifier = Modifier.clip(shapeChip).background(if (row.tapped) Palette.Accent else Palette.SurfaceHigh)
                        .border(1.dp, Palette.BorderStrong, shapeChip).clickable { row.tapped = !row.tapped }
                        .semantics { contentDescription = "Mark ${row.name} as tapped" }.padding(horizontal = 9.dp, vertical = 7.dp),
                )
            }
        }
    }
}
