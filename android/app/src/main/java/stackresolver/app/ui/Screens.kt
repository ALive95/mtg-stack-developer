package stackresolver.app.ui

// The full-page screens other than the two main ones: the lists of examples and saved stacks, the dialogs
// to save and import, About (notices, licences, the images switch) and the engine check. Each is a
// composable that takes the AppViewModel and sets `vm.screen` to go elsewhere; MainActivity's `App`
// decides which one is shown. For how to read the Compose code see the primer at the top of CardViews.kt.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import stackresolver.app.engine.EngineHost
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import stackresolver.app.AppViewModel
import stackresolver.app.BuildInfo
import stackresolver.app.ScenarioEntry
import stackresolver.app.Screen
import stackresolver.app.SpikeRunner
import stackresolver.app.images.CardImages

/**
 * The frame every page shares: a back arrow with the title on top, then [content]. `statusBarsPadding`
 * and `navigationBarsPadding` keep the page clear of the system bars (the app draws edge to edge, see
 * MainActivity). `content: @Composable () -> Unit` is the page's body, passed in as a lambda.
 */
@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Palette.Background).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // this arrow icon is deprecated in favour of an auto-mirrored one (it flips in right-to-left languages); the plain one still works, so the warning is silenced
            @Suppress("DEPRECATION")
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = Palette.Text) }
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Text)
        }
        content()
    }
}

/**
 * A list of scenarios (examples or saved stacks): tap one to open it in the editor; with [onDelete] each
 * row also has a delete button. [header] is an optional composable shown above the list.
 */
@Composable
fun ScenarioList(title: String, entries: List<ScenarioEntry>, empty: String, onBack: () -> Unit, onOpen: (ScenarioEntry) -> Unit,
                 onDelete: ((ScenarioEntry) -> Unit)? = null, header: (@Composable () -> Unit)? = null) {
    // A copy that Compose watches (`mutableStateListOf`), so deleting a row removes it from the screen at once
    // without asking the view model for a new list. `remember(entries)` rebuilds it if `entries` changes.
    val list = remember(entries) { mutableStateListOf<ScenarioEntry>().also { it.addAll(entries) } }
    Page(title, onBack) {
        // LazyColumn is a scrolling list that only builds the rows currently visible (like Android's RecyclerView).
        // `key = { it.source }` gives each row a stable identity, so a deletion animates the right row.
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (header != null) item { header() }
            if (list.isEmpty()) item { Text(empty, color = Palette.Muted, fontSize = 14.sp) }
            items(list, key = { it.source }) { e ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.Surface)
                        .border(1.dp, Palette.Border, RoundedCornerShape(14.dp)).clickable { onOpen(e) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(e.title, fontWeight = FontWeight.SemiBold, color = Palette.Text, fontSize = 15.sp)
                        if (e.description.isNotBlank()) {
                            Text(e.description, color = Palette.Muted, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (onDelete != null) {
                        IconButton(onClick = { onDelete(e); list.remove(e) }) { Icon(Icons.Default.Delete, "Delete", tint = Palette.Muted) }
                    }
                }
            }
            item { Gap(24.dp) }
        }
    }
}

/** The built-in examples (the golden scenarios). `remember { vm.examples() }` reads the asset files once, not on every redraw. */
@Composable
fun ExamplesScreen(vm: AppViewModel) {
    ScenarioList(
        "Examples", remember { vm.examples() }, "No examples in this build.", onBack = { vm.screen = Screen.MAIN },
        onOpen = { vm.load(it.json, it.title) },
        header = {
            Text("The engine's test scenarios. Open one, then press Resolve. Your current stack is replaced (save it first if you want to keep it).",
                color = Palette.Muted, fontSize = 13.sp)
        },
    )
}

/** The saved stacks, with a button to save the current one (it asks for a name through [onSave]). */
@Composable
fun SavedScreen(vm: AppViewModel, onSave: () -> Unit) {
    ScenarioList(
        "Saved stacks", remember { vm.saved() }, "Nothing saved yet.", onBack = { vm.screen = Screen.MAIN },
        onOpen = { vm.load(it.json, it.title) },
        onDelete = { vm.deleteSaved(it.source) },
        header = { AccentButton("Save the current stack", Modifier.fillMaxWidth(), enabled = !vm.situation.isEmpty, onClick = onSave) },
    )
}

/** Asks for a name, then saves. */
@Composable
fun SaveDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    // the text being typed lives here, local to the dialog; it is only passed on when the user taps Save
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save stack") },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Palette.Sheet,
    )
}

/** Paste a scenario JSON, or open a file. */
@Composable
fun ImportDialog(onImport: (String) -> Unit, onOpenFile: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import a stack") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Paste a scenario (stack-scenario/1 JSON), or open a .json file.", fontSize = 13.sp, color = Palette.Muted)
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                    label = { Text("Scenario JSON") })
                TextButton(onClick = onOpenFile) { Text("Open a file…") }
            }
        },
        confirmButton = { TextButton(onClick = { onImport(text) }, enabled = text.isNotBlank()) { Text("Import") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Palette.Sheet,
    )
}

/** About: version, the Fan Content Policy notice, the card-images switch and cache, licences and links. */
@Composable
fun AboutScreen(vm: AppViewModel, onOpenUrl: (String) -> Unit) {
    val context = LocalContext.current
    // `LocalContext.current` (above) is the Android Context, needed for the preferences file the switch writes to.
    var images by remember { mutableStateOf(CardImages.enabled) }
    var cache by remember { mutableStateOf(CardImages.diskBytes()) }
    Page("About", onBack = { vm.screen = Screen.MAIN }) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Stack Resolver", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Text)
            Text("Version ${BuildInfo.versionName(vm.getApplication())} · working title", color = Palette.Muted, fontSize = 13.sp)
            Text(
                "Put spells and abilities on the stack, then resolve it one step at a time. Every ruling comes from the Forge rules engine, " +
                    "running on this phone: nothing is sent anywhere, and no result is written by hand or by an AI.",
                color = Palette.TextSoft, fontSize = 14.sp,
            )
            Text(
                "Stack Resolver is unofficial Fan Content permitted under the Fan Content Policy. Not approved/endorsed by Wizards. " +
                    "Portions of the materials used are property of Wizards of the Coast. ©Wizards of the Coast LLC.",
                color = Palette.TextSoft, fontSize = 13.sp,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Palette.Surface).padding(12.dp),
            )
            Link("Fan Content Policy") { onOpenUrl("https://company.wizards.com/en/legal/fancontentpolicy") }

            SectionLabel("Card images")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Load card images from Scryfall", color = Palette.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = images, onCheckedChange = { images = it; CardImages.setEnabled(context, it) })
            }
            Text("Images are downloaded on demand from Scryfall and kept in the app's cache (${cache / 1024} KB). " +
                "Without them the app draws its own card frames.", color = Palette.Muted, fontSize = 12.sp)
            Link("Clear the image cache") { CardImages.clear(); cache = CardImages.diskBytes() }

            SectionLabel("Open source")
            Text("This app is free software under the GNU General Public License, version 3 or later, like the Forge engine it is built on. " +
                "Its source code is on GitHub.", color = Palette.TextSoft, fontSize = 13.sp)
            Link("Source code (GitHub)") { onOpenUrl("https://github.com/ALive95/mtg-stack-developer") }
            Link("Forge rules engine") { onOpenUrl("https://github.com/Card-Forge/forge") }
            Link("Scryfall") { onOpenUrl("https://scryfall.com") }
            Text("Card data and rules: Forge (GPL-3.0). Card images: Scryfall. Scryfall and Forge are not produced by or endorsed by Wizards of the Coast.",
                color = Palette.Muted, fontSize = 12.sp)

            SectionLabel("Engine")
            Link("Run the engine check (speed and determinism)") { vm.screen = Screen.ENGINE_CHECK }
            Gap(24.dp)
        }
    }
}

// a tappable blue text line
@Composable
private fun Link(text: String, onClick: () -> Unit) {
    Text(text, color = Palette.Info, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onClick).padding(vertical = 6.dp))
}

/** The Phase 2 spike's measurements, kept as a diagnostics page. */
@Composable
fun EngineCheckScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val lines = remember { mutableStateListOf<String>() }
    var running by remember { mutableStateOf(false) }
    // rememberCoroutineScope: a coroutine scope tied to this screen, for starting work from a button's click handler
    // (`scope.launch { }` below). It is cancelled when the screen leaves.
    val scope = rememberCoroutineScope()
    Page("Engine check", onBack = { vm.screen = Screen.ABOUT }) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Runs the three proof-of-concept scenarios several times and reports timings, memory and whether runs are identical.",
                color = Palette.Muted, fontSize = 13.sp)
            AccentButton(if (running) "Running…" else "Run", Modifier.fillMaxWidth(), enabled = !running && vm.ready) {
                running = true
                lines.clear()
                // The runner reports each line from the engine thread; `Handler(mainLooper).post` hops to the main thread, which
                // is the only thread that may change the list the screen shows.
                val runner = SpikeRunner(context.applicationContext) { l ->
                    SpikeRunner.logLine(l)
                    android.os.Handler(android.os.Looper.getMainLooper()).post { lines += "${if (l.ok == false) "✗ " else ""}${l.label}: ${l.value}" }
                }
                runner.deviceInfo().forEach { lines += "${it.label}: ${it.value}" }
                scope.launch {
                    try {
                        // the measurements run on the engine thread (the same one every Forge call uses)
                        withContext(EngineHost.dispatcher) { runner.runScenarios() }
                    } catch (t: Throwable) {
                        lines += "ERROR: $t"
                    } finally {
                        running = false
                    }
                }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(lines) { Text(it, fontSize = 13.sp, color = Palette.TextSoft, modifier = Modifier.padding(vertical = 3.dp)) }
            }
        }
    }
}

/** Puts [content] in the middle of the available space. */
@Composable
fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}
