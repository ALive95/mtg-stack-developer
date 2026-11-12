package stackresolver.app

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import stackresolver.app.engine.EngineHost
import stackresolver.app.images.CardImages
import stackresolver.app.model.Problem
import stackresolver.app.model.Resolution
import stackresolver.app.model.RunResult
import stackresolver.app.model.ScenarioJson
import stackresolver.app.model.Situation
import stackresolver.app.model.StackItem
import stackresolver.app.model.other
import stackresolver.core.CardCatalog.CardInfo
import stackresolver.core.CardCatalog.StackOption
import stackresolver.core.CardCatalog.TargetSpec
import java.io.File

enum class MainView { STACK, BOARD }

enum class Screen { MAIN, EXAMPLES, SAVED, ABOUT, ENGINE_CHECK }

/** Where a card picked in the search goes: on the stack, or onto a player's battlefield. */
sealed interface SearchTarget {
    data object Stack : SearchTarget
    data class Board(val player: String) : SearchTarget
}

/** A saved or built-in scenario, for the lists. */
data class ScenarioEntry(val title: String, val description: String, val source: String, val json: String)

/**
 * The app's state and everything the user can do. The engine runs on its own thread
 * ([EngineHost.dispatcher]); this class only keeps Compose state and starts engine calls.
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    var engine by mutableStateOf<EngineHost.State>(EngineHost.State.Loading("Starting"))
        private set

    var situation by mutableStateOf(Situation())
        private set
    var resolution by mutableStateOf<Resolution?>(null)
        private set

    /** The last run could not resolve the stack: its problems are shown. */
    var failure by mutableStateOf<RunResult?>(null)
        private set
    var showFailure by mutableStateOf(false)
    var showSummary by mutableStateOf(false)

    var view by mutableStateOf(MainView.STACK)
    var screen by mutableStateOf(Screen.MAIN)

    var query by mutableStateOf("")
        private set
    var searchTarget by mutableStateOf<SearchTarget>(SearchTarget.Stack)
        private set
    var results by mutableStateOf<List<String>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set

    /** The stack item whose sheet is open. */
    var selected by mutableStateOf<Long?>(null)

    /** The board card whose sheet is open. */
    var selectedBoard by mutableStateOf<String?>(null)

    /** An engine stack object tapped while resolving (index in the stack on screen). */
    var selectedObject by mutableStateOf<Int?>(null)

    /** The last step's card at the top of the screen is closed. */
    var stepCardClosed by mutableStateOf(false)

    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    /** Card info by card name; `null` value = no such card. */
    val infos = mutableStateMapOf<String, CardInfo?>()
    private val loadingInfo = HashSet<String>()

    private var searchJob: Job? = null
    private val currentFile = File(app.filesDir, "current.json")
    val savedDir = File(app.filesDir, "saved").apply { mkdirs() }

    init {
        CardImages.init(app)
        viewModelScope.launch {
            EngineHost.start(app) { s -> viewModelScope.launch(Dispatchers.Main) { engine = s } }
        }
        // the situation from last time, if any (after the engine is up, to look up the cards)
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { currentFile.takeIf { it.isFile }?.readText() }
            if (text != null) {
                try {
                    setSituation(ScenarioJson.parse(text), save = false)
                } catch (e: Exception) {
                    Log.w("StackResolver", "could not restore the last situation", e)
                }
            }
        }
    }

    val ready: Boolean get() = engine is EngineHost.State.Ready
    val resolving: Boolean get() = resolution != null

    // ---- card info ------------------------------------------------------------------------------------

    /** Card info if loaded; starts loading it otherwise (the UI recomposes when it arrives). */
    fun info(name: String): CardInfo? {
        if (infos.containsKey(name)) return infos[name]
        if (loadingInfo.add(name)) {
            viewModelScope.launch {
                waitForEngine()
                val i = EngineHost.info(name)
                infos[name] = i
                loadingInfo.remove(name)
            }
        }
        return null
    }

    private suspend fun infoNow(name: String): CardInfo? {
        if (infos.containsKey(name)) return infos[name]
        waitForEngine()
        return EngineHost.info(name).also { infos[name] = it }
    }

    private suspend fun waitForEngine() {
        while (engine !is EngineHost.State.Ready) {
            if (engine is EngineHost.State.Failed) throw IllegalStateException("engine failed")
            delay(100)
        }
    }

    fun option(item: StackItem): StackOption? = info(item.card)?.options()?.let { optionFor(it, item) }

    private fun optionFor(options: List<StackOption>, item: StackItem): StackOption? = when (item.kind) {
        "spell" -> options.firstOrNull { it.kind() == "spell" && (item.face == null || it.face() == item.face) && it.alt() == item.alt }
            ?: options.firstOrNull { it.kind() == "spell" }
        else -> options.firstOrNull { it.kind() == item.kind && it.index() == item.index }
    }

    /** The target specs that apply to the item: per targeting part, in scenario order. */
    fun targetSpecs(item: StackItem): List<TargetSpec> {
        val o = option(item) ?: return emptyList()
        if (o.modes().isEmpty()) return o.targets()
        return item.modes.flatMap { m -> o.modeTargets().getOrNull(m - 1) ?: emptyList() }
    }

    // ---- search ---------------------------------------------------------------------------------------

    fun onQuery(q: String) {
        query = q
        searchJob?.cancel()
        if (q.isBlank()) {
            results = emptyList()
            searching = false
            return
        }
        searching = true
        searchJob = viewModelScope.launch {
            delay(180)
            waitForEngine()
            val found = EngineHost.search(q, 30)
            if (query == q) {
                results = found
                searching = false
            }
        }
    }

    fun searchFor(target: SearchTarget) {
        searchTarget = target
        if (target is SearchTarget.Board) view = MainView.BOARD
    }

    fun clearSearch() {
        onQuery("")
        searchTarget = SearchTarget.Stack
    }

    // ---- editing the stack ----------------------------------------------------------------------------

    private fun edit(change: (Situation) -> Situation) {
        if (resolving) backToEditing()
        setSituation(change(situation))
    }

    private fun setSituation(s: Situation, save: Boolean = true) {
        situation = s
        failure = null
        showFailure = false
        if (save) persist()
        // fill in labels and texts of items read from a file, once their cards are known
        val missing = s.stack.filter { it.text.isEmpty() }
        if (missing.isNotEmpty()) {
            viewModelScope.launch {
                for (item in missing) {
                    val info = infoNow(item.card) ?: continue
                    val o = optionFor(info.options(), item) ?: continue
                    situation = situation.update(item.uid) { it.copy(label = o.label(), text = o.text()) }
                }
            }
        }
    }

    private fun persist() {
        val s = situation
        viewModelScope.launch(Dispatchers.IO) {
            try {
                currentFile.writeText(ScenarioJson.pretty(ScenarioJson.export(s)))
            } catch (e: Exception) {
                Log.w("StackResolver", "could not save the situation", e)
            }
        }
    }

    /** Puts one of a card's options on top of the stack, with default targets, and opens it if something must be chosen. */
    fun add(info: CardInfo, option: StackOption) {
        if (!option.addable()) return
        val controller = situation.stack.firstOrNull()?.controller?.let { other(it) } ?: "A"
        val modes = if (option.modes().isEmpty()) emptyList() else (1..option.minModes().coerceAtLeast(1)).toList()
        val specs = if (option.modes().isEmpty()) option.targets() else modes.flatMap { option.modeTargets().getOrNull(it - 1) ?: emptyList() }
        var newUid = 0L
        edit { s ->
            s.push { uid ->
                newUid = uid
                StackItem(
                    uid = uid, card = info.name(), kind = option.kind(), label = option.label(), text = option.text(),
                    face = option.face(), alt = option.alt(), index = option.index(), controller = controller,
                    targets = specs.map { defaultTarget(it, controller, s.stack) },
                    x = if (option.xRequired()) 1 else null, modes = modes,
                )
            }
        }
        clearSearch()
        view = MainView.STACK
        val item = situation.item(newUid) ?: return
        if (option.xRequired() || option.modes().isNotEmpty() || item.targets.any { it.isEmpty() }) {
            selected = newUid
        }
    }

    /** A sensible target: the object right below for a counterspell, the opponent for "any target", else unspecified. */
    private fun defaultTarget(spec: TargetSpec, controller: String, below: List<StackItem>): List<String> = when {
        spec.onStack() -> below.firstOrNull { matchesStackKind(spec, it.kind) && it.controller != controller }?.let { listOf(it.ref) }
            ?: below.firstOrNull { matchesStackKind(spec, it.kind) }?.let { listOf(it.ref) }
            ?: emptyList()
        spec.canTargetPlayers() -> listOf(other(controller))
        spec.generic() != null -> listOf(spec.generic())
        else -> emptyList()
    }

    fun matchesStackKind(spec: TargetSpec, kind: String): Boolean = when (kind) {
        "spell", "copy" -> "spell" in spec.kinds()
        "ability" -> "ability" in spec.kinds()
        "trigger" -> "trigger" in spec.kinds()
        else -> false
    }

    /** Whether a permanent can be offered as a target for the spec (by its printed types; the engine decides). */
    fun matchesPermanent(spec: TargetSpec, card: String): Boolean {
        if (!spec.zones().contains("battlefield")) return false
        val info = info(card) ?: return true
        val type = info.typeLine().lowercase()
        return spec.kinds().any { k ->
            when (k) {
                "permanent", "card" -> true
                "player", "opponent", "spell", "emblem" -> false
                else -> type.contains(k)
            }
        }
    }

    fun setController(uid: Long, player: String) = edit { it.update(uid) { i -> i.copy(controller = player) } }

    /** Sets or toggles one target of a targeting part (`max` > 1: several can be chosen). */
    fun setTarget(uid: Long, part: Int, ref: String, max: Int) = edit { s ->
        s.update(uid) { item ->
            val parts = item.targets.toMutableList()
            while (parts.size <= part) parts += emptyList<String>()
            val cur = parts[part]
            parts[part] = when {
                max <= 1 -> listOf(ref)
                ref in cur -> cur - ref
                cur.size < max -> cur + ref
                else -> cur.drop(1) + ref
            }
            item.copy(targets = parts)
        }
    }

    fun setX(uid: Long, x: Int) = edit { it.update(uid) { i -> i.copy(x = x.coerceIn(0, 99)) } }

    fun setKicker(uid: Long, kicker: Int) = edit { it.update(uid) { i -> i.copy(kicker = kicker) } }

    /** Chooses or unchooses a mode; targets are laid out again for the chosen modes. */
    fun toggleMode(uid: Long, mode: Int) {
        val item = situation.item(uid) ?: return
        val o = option(item) ?: return
        val max = o.maxModes().coerceAtLeast(1)
        val modes = when {
            mode in item.modes -> item.modes - mode
            item.modes.size < max -> (item.modes + mode).sorted()
            else -> (item.modes.drop(1) + mode).sorted()
        }
        // keep the targets already chosen for modes that stay
        val old = item.modes.zip(chunks(o, item.modes, item.targets)).toMap()
        val targets = modes.flatMap { m ->
            old[m] ?: (o.modeTargets().getOrNull(m - 1) ?: emptyList()).map { defaultTarget(it, item.controller, situation.below(uid)) }
        }
        edit { it.update(uid) { i -> i.copy(modes = modes, targets = targets) } }
    }

    /** The item's targets split per chosen mode. */
    private fun chunks(o: StackOption, modes: List<Int>, targets: List<List<String>>): List<List<List<String>>> {
        var i = 0
        return modes.map { m ->
            val n = o.modeTargets().getOrNull(m - 1)?.size ?: 0
            val part = (0 until n).map { targets.getOrNull(i + it) ?: emptyList() }
            i += n
            part
        }
    }

    fun setCost(uid: Long, kind: String, boardId: String) = edit { s ->
        s.update(uid) { i ->
            val cur = i.costs[kind] ?: emptyList()
            i.copy(costs = i.costs + (kind to if (boardId in cur) cur - boardId else listOf(boardId)))
        }
    }

    fun move(uid: Long, toIndex: Int) = edit { it.move(uid, toIndex) }

    fun remove(uid: Long) {
        selected = null
        edit { it.remove(uid) }
    }

    // ---- editing the board ----------------------------------------------------------------------------

    fun addToBoard(card: String, player: String) {
        edit { it.addBoardCard(card, player) }
        clearSearch()
        view = MainView.BOARD
    }

    fun setLife(player: String, life: Int) = edit { it.withLife(player, life.coerceIn(-99, 999)) }

    fun setActivePlayer(player: String) = edit { it.copy(activePlayer = player) }

    fun toggleTapped(id: String) = edit { it.updateBoard(id) { c -> c.copy(tapped = !c.tapped) } }

    fun setCounter(id: String, kind: String, n: Int) = edit {
        it.updateBoard(id) { c -> c.copy(counters = (c.counters + (kind to n.coerceIn(0, 99))).filterValues { v -> v > 0 }) }
    }

    fun setDamage(id: String, n: Int) = edit { it.updateBoard(id) { c -> c.copy(damage = n.coerceIn(0, 99)) } }

    fun setBoardController(id: String, player: String) = edit { it.updateBoard(id) { c -> c.copy(controller = player) } }

    fun removeBoardCard(id: String) {
        selectedBoard = null
        edit { it.removeBoardCard(id) }
    }

    // ---- resolving ------------------------------------------------------------------------------------

    /** "Resolve": the first press runs the engine, then each press shows the next step (or its question). */
    fun resolveNext() = step(all = false)

    fun resolveAll() = step(all = true)

    private fun step(all: Boolean) {
        if (busy) return
        val r = resolution
        if (r != null) {
            if (r.done) return
            stepCardClosed = false
            resolution = if (all) r.toEnd() else r.next()
            return
        }
        if (situation.stack.isEmpty() && situation.raw == null) {
            message = "Search a card below and put something on the stack first"
            return
        }
        val s = situation
        engineCall({ Resolution.start(s) { EngineHost.runBlockingOnEngineThread(it) } }) { start ->
            if (start.result.failed) {
                failure = start.result
                showFailure = true
            } else {
                stepCardClosed = false
                resolution = if (all) start.toEnd() else start.next()
            }
        }
    }

    fun answer(values: List<String>) {
        val r = resolution ?: return
        engineCall({ r.answer(values) { EngineHost.runBlockingOnEngineThread(it) } }) { next ->
            if (next.result.failed) {
                failure = next.result
                showFailure = true
                resolution = r.copy(asking = false, all = false)
            } else {
                stepCardClosed = false
                resolution = next
            }
        }
    }

    fun undoAnswer() {
        val r = resolution ?: return
        engineCall({ r.undoAnswer { EngineHost.runBlockingOnEngineThread(it) } }) { back -> if (back != null) resolution = back }
    }

    /** Closes the question without answering (it comes back with the next "Resolve"). */
    fun dismissQuestion() {
        resolution = resolution?.copy(asking = false, all = false)
    }

    fun backToEditing() {
        resolution = null
        selectedObject = null
        showSummary = false
    }

    /** Back to the start of the resolution, keeping the stack. */
    fun again() {
        backToEditing()
    }

    /** Computes on the engine thread, then applies the result here (main thread). */
    private fun <T> engineCall(compute: () -> T, then: (T) -> Unit) {
        busy = true
        viewModelScope.launch {
            try {
                waitForEngine()
                val v = withContext(EngineHost.dispatcher) { compute() }
                then(v)
            } catch (e: Exception) {
                Log.e("StackResolver", "engine call failed", e)
                message = "Engine error: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    /** The stack item a problem is about, if any. */
    fun itemOf(p: Problem): StackItem? {
        val i = p.actionIndex
        if (i < 0 || situation.raw != null) return null
        return situation.stack.asReversed().getOrNull(i)
    }

    fun problemsOf(item: StackItem): List<Problem> = failure?.problems?.filter { itemOf(it)?.uid == item.uid } ?: emptyList()

    // ---- whole situations -----------------------------------------------------------------------------

    fun newSituation() {
        backToEditing()
        selected = null
        selectedBoard = null
        setSituation(Situation())
        view = MainView.STACK
        screen = Screen.MAIN
    }

    fun load(json: String, title: String) {
        try {
            val s = ScenarioJson.parse(json)
            backToEditing()
            selected = null
            selectedBoard = null
            setSituation(if (s.name.isBlank()) s.copy(name = title) else s)
            view = MainView.STACK
            screen = Screen.MAIN
            if (!s.editable) message = "This scenario uses features the editor does not show yet: it runs as written, but cannot be edited"
        } catch (e: Exception) {
            message = "Not a scenario: ${e.message}"
        }
    }

    fun rename(name: String) = edit { it.copy(name = name) }

    fun exportJson(): String = ScenarioJson.pretty(ScenarioJson.export(situation))

    fun examples(): List<ScenarioEntry> {
        val am = getApplication<Application>().assets
        val files = am.list("examples")?.sorted() ?: return emptyList()
        return files.filter { it.endsWith(".json") }.mapNotNull { f ->
            try {
                val json = am.open("examples/$f").bufferedReader().readText()
                val s = ScenarioJson.parse(json)
                ScenarioEntry(s.name.ifBlank { f.removeSuffix(".json") }, s.description, f, json)
            } catch (e: Exception) {
                null
            }
        }
    }

    fun saved(): List<ScenarioEntry> = (savedDir.listFiles()?.filter { it.name.endsWith(".json") } ?: emptyList())
        .sortedByDescending { it.lastModified() }
        .mapNotNull { f ->
            try {
                val json = f.readText()
                val s = ScenarioJson.parse(json)
                ScenarioEntry(s.name.ifBlank { f.name.removeSuffix(".json") }, s.description, f.path, json)
            } catch (e: Exception) {
                null
            }
        }

    fun save(name: String) {
        val clean = name.trim().ifBlank { "Untitled" }
        setSituation(situation.copy(name = clean))
        val file = File(savedDir, clean.replace(Regex("[^A-Za-z0-9 _-]"), "_").take(60) + ".json")
        file.writeText(exportJson())
        message = "Saved as \"$clean\""
    }

    fun deleteSaved(path: String) {
        File(path).takeIf { it.parentFile == savedDir }?.delete()
    }

    /** Text for "report a wrong result": the scenario, the answers given and what the engine said. */
    fun reportText(): String {
        val r = resolution
        val scenario = ScenarioJson.build(situation, r?.choices ?: emptyList(), boards = false)
        return buildString {
            appendLine("Stack Resolver: possible wrong result")
            appendLine("App ${BuildInfo.versionName(getApplication())}, engine ${r?.result?.engine ?: "forge"}")
            appendLine()
            appendLine("What looks wrong (please describe):")
            appendLine()
            appendLine()
            if (r != null) {
                appendLine("Result status: ${r.result.status}, ${r.result.steps.size} steps")
                r.result.steps.forEach { appendLine("  ${it.number}. ${it.resolvedText} (${it.outcome})") }
                r.result.assumptions.forEach { appendLine("  assumed: $it") }
                appendLine()
            }
            appendLine("Scenario (stack-scenario/1):")
            appendLine(ScenarioJson.pretty(scenario))
        }
    }
}

object BuildInfo {
    fun versionName(app: Application): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }
}
