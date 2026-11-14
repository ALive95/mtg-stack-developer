package stackresolver.app

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import stackresolver.app.engine.EngineHost
import stackresolver.app.images.CardImages
import stackresolver.app.model.Editing
import stackresolver.app.model.LifeGame
import stackresolver.app.model.StackLink
import stackresolver.app.model.lifeDelta
import stackresolver.app.model.Problem
import stackresolver.app.model.Resolution
import stackresolver.app.model.RunResult
import stackresolver.app.model.ScenarioJson
import stackresolver.app.model.Situation
import stackresolver.app.model.StackItem
import stackresolver.core.CardCatalog.CardInfo
import stackresolver.core.CardCatalog.StackOption
import stackresolver.core.CardCatalog.TargetSpec
import java.io.File

/** What the resolver's main area shows: the stack, the board editor, or (while resolving) the animated table. */
enum class MainView { STACK, BOARD, TABLE }

/** How fast the table view plays a step: [factor] multiplies the animation times; OFF shows the result at once. */
enum class AnimationSpeed(val label: String, val factor: Float) { NORMAL("normal", 1f), FAST("fast", 0.5f), OFF("off", 0f) }

/** The app's screens. LIFE (the life counter) is the home screen; MAIN is the stack resolver. */
enum class Screen { LIFE, MAIN, EXAMPLES, SAVED, ABOUT, ENGINE_CHECK }

/** Where a card picked in the search goes: on the stack, or onto a player's battlefield. */
sealed interface SearchTarget {
    data object Stack : SearchTarget
    data class Board(val player: String, val zone: String = "battlefield") : SearchTarget
}

/**
 * An edit that can be taken back for a few seconds ("Removed Lightning Bolt · Undo").
 * [before] is the whole situation before the edit, so Undo also brings back the targets that pointed
 * at a removed item. [id] tells two offers with the same text apart (each one restarts the timer).
 */
data class UndoOffer(val text: String, val before: Situation, val id: Long = System.nanoTime())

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
    var screen by mutableStateOf(Screen.LIFE)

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

    /** The last removal, which the user can still undo; cleared by any other edit. */
    var undo by mutableStateOf<UndoOffer?>(null)
        private set

    /** Card info by card name; `null` value = no such card. */
    val infos = mutableStateMapOf<String, CardInfo?>()
    private val loadingInfo = HashSet<String>()

    private var searchJob: Job? = null

    /** Nothing started here may crash the app: errors become a message. */
    private val safe = CoroutineExceptionHandler { _, e ->
        Log.e("StackResolver", "background task failed", e)
        viewModelScope.launch(Dispatchers.Main) { message = "Something went wrong: ${e.message ?: e.javaClass.simpleName}" }
    }
    private val currentFile = File(app.filesDir, "current.json")
    private val lifeFile = File(app.filesDir, "life.json")

    /** The life counter (home screen). */
    var life by mutableStateOf(LifeGame())
        private set

    /** Settings that survive restarts (animation speed). */
    private val prefs = app.getSharedPreferences("settings", Application.MODE_PRIVATE)

    /** Animation speed of the table view. */
    var animationSpeed by mutableStateOf(
        AnimationSpeed.entries.firstOrNull { it.name == prefs.getString("animationSpeed", null) } ?: AnimationSpeed.NORMAL,
    )
        private set

    /** How many steps of the current resolution the table view has already played (it catches up with `shown`). */
    var tableShown by mutableIntStateOf(0)

    /** The resolution whose life changes were last applied to the counter: "Apply" works once per run. */
    private var lifeAppliedTo by mutableStateOf<Resolution?>(null)
    val savedDir = File(app.filesDir, "saved").apply { mkdirs() }

    init {
        CardImages.init(app)
        // the life counter from last time
        viewModelScope.launch(safe) {
            val text = withContext(Dispatchers.IO) { lifeFile.takeIf { it.isFile }?.readText() }
            if (text != null) {
                try {
                    life = LifeGame.fromJson(text)
                } catch (e: Exception) {
                    Log.w("StackResolver", "could not restore the life counter", e)
                }
            }
        }
        viewModelScope.launch(safe) {
            EngineHost.start(app) { s -> viewModelScope.launch(Dispatchers.Main + safe) { engine = s } }
        }
        // the situation from last time, if any (after the engine is up, to look up the cards)
        viewModelScope.launch(safe) {
            val text = withContext(Dispatchers.IO) { currentFile.takeIf { it.isFile }?.readText() }
            if (text != null) {
                try {
                    setSituation(ScenarioJson.parse(text), save = false)
                    if (!situation.editable) preview()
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
            viewModelScope.launch(safe) {
                try {
                    waitForEngine()
                    infos[name] = EngineHost.info(name)
                } finally {
                    loadingInfo.remove(name)
                }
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

    fun option(item: StackItem): StackOption? = info(item.card)?.options()?.let { Editing.optionFor(it, item) }

    /** The target specs that apply to the item: per targeting part, in scenario order. */
    fun targetSpecs(item: StackItem): List<TargetSpec> = option(item)?.let { Editing.targetSpecs(it, item.modes) } ?: emptyList()

    // ---- search ---------------------------------------------------------------------------------------

    fun onQuery(q: String) {
        query = q
        searchJob?.cancel()
        if (q.trim().length < 2) {
            // one letter matches thousands of cards: wait for the second
            results = emptyList()
            searching = false
            return
        }
        searching = true
        searchJob = viewModelScope.launch(safe) {
            delay(250)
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
        // Undo restores a whole earlier situation: after any other edit that would throw the edit away.
        undo = null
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
            viewModelScope.launch(safe) {
                for (item in missing) {
                    val info = infoNow(item.card) ?: continue
                    val o = Editing.optionFor(info.options(), item) ?: continue
                    situation = situation.update(item.uid) { it.copy(label = o.label(), text = o.text()) }
                }
            }
        }
    }

    private fun persist() {
        val s = situation
        viewModelScope.launch(Dispatchers.IO + safe) {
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
        val uid = situation.nextUid
        edit { s -> s.push { Editing.newItem(it, info, option, s.stack, s.board) } }
        clearSearch()
        view = MainView.STACK
        val item = situation.item(uid) ?: return
        if (option.xRequired() || option.modes().isNotEmpty() || Editing.missingTargets(item, Editing.targetSpecs(option, item.modes)) > 0) {
            selected = uid
        }
    }

    fun matchesStackKind(spec: TargetSpec, kind: String) = Editing.matchesStackKind(spec, kind)

    /** Whether a permanent can be offered as a target for the spec (by its printed types; the engine decides). */
    fun matchesPermanent(spec: TargetSpec, card: String): Boolean = Editing.matchesPermanent(spec, info(card)?.typeLine())

    /** Whether a card of the board (any zone) can be offered as a target for the spec. */
    fun matchesBoardCard(spec: TargetSpec, c: stackresolver.app.model.BoardCard): Boolean =
        Editing.matchesCard(spec, info(c.card)?.typeLine(), c.zone)

    fun setController(uid: Long, player: String) = edit { it.update(uid) { i -> i.copy(controller = player) } }

    /** Sets or toggles one target of a targeting part (`max` > 1: several can be chosen). */
    fun setTarget(uid: Long, part: Int, ref: String, max: Int) = edit { s -> s.update(uid) { Editing.setTarget(it, part, ref, max) } }

    /** Activates an ability from a permanent on the board, or (`null`) from a copy outside the game. */
    fun setSource(uid: Long, boardId: String?) = edit { s -> s.update(uid) { Editing.setSource(it, boardId?.let { id -> s.boardCard(id) }) } }

    /** A spell put on the stack as already cast, or cast for real so the board's permanents trigger. */
    fun setCast(uid: Long, cast: Boolean) = edit { it.update(uid) { i -> i.copy(cast = cast) } }

    fun setX(uid: Long, x: Int) = edit { it.update(uid) { i -> i.copy(x = x.coerceIn(0, 99)) } }

    fun setKicker(uid: Long, kicker: Int) = edit { it.update(uid) { i -> i.copy(kicker = kicker) } }

    /** Chooses or unchooses a mode; targets are laid out again for the chosen modes. */
    fun toggleMode(uid: Long, mode: Int) {
        val item = situation.item(uid) ?: return
        val o = option(item) ?: return
        edit { s -> s.update(uid) { Editing.toggleMode(it, o, mode, s.below(uid)) } }
    }

    fun setCost(uid: Long, kind: String, boardId: String) = edit { s ->
        s.update(uid) { i ->
            val cur = i.costs[kind] ?: emptyList()
            i.copy(costs = i.costs + (kind to if (boardId in cur) cur - boardId else listOf(boardId)))
        }
    }

    fun move(uid: Long, toIndex: Int) = edit { it.move(uid, toIndex) }

    /**
     * Removes an item from the stack (swiped away, or "Remove" in its sheet). Targets that pointed at
     * it are cleared ([Situation.remove]); [undoRemove] brings back the item and those targets.
     */
    fun remove(uid: Long) {
        val item = situation.item(uid) ?: return
        val before = situation
        selected = null
        edit { it.remove(uid) }
        undo = UndoOffer("Removed ${item.face ?: item.card}", before)
    }

    /** Takes back the last removal (the whole situation as it was just before it). */
    fun undoRemove() {
        val u = undo ?: return
        edit { u.before }
    }

    /** The undo offer timed out. */
    fun dropUndo(offer: UndoOffer) {
        if (undo?.id == offer.id) undo = null
    }

    // ---- editing the board ----------------------------------------------------------------------------

    fun addToBoard(card: String, player: String, zone: String = "battlefield") {
        edit { it.addBoardCard(card, player, zone) }
        clearSearch()
        view = MainView.BOARD
    }

    /**
     * Puts several cards onto a player's battlefield in one edit (the photo import): each gets its own
     * board id, so two copies of a card stay two permanents, and they are saved together.
     */
    fun addBoardCards(cards: List<String>, player: String, tapped: Set<Int> = emptySet()) {
        if (cards.isEmpty()) return
        edit { s ->
            cards.foldIndexed(s) { i, acc, card ->
                val next = acc.addBoardCard(card, player)
                if (i in tapped) next.updateBoard(next.board.last().id) { it.copy(tapped = true) } else next
            }
        }
        view = MainView.BOARD
        message = "Added ${cards.size} card${if (cards.size > 1) "s" else ""} to player $player's battlefield"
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
                tableShown = 0
                // the table plays the steps, unless animations are off
                if (animationSpeed != AnimationSpeed.OFF) view = MainView.TABLE
                resolution = if (all) start.toEnd() else start.next()
            }
        }
    }

    /** Normal → fast → off → normal (the table view's "Speed" button); remembered. */
    fun nextAnimationSpeed() {
        animationSpeed = AnimationSpeed.entries[(animationSpeed.ordinal + 1) % AnimationSpeed.entries.size]
        prefs.edit().putString("animationSpeed", animationSpeed.name).apply()
    }

    /** The names to show for players A and B on the table: the linked life counter players', or "Player A/B". */
    fun tableNames(): Map<String, String> {
        val link = life.link
        fun name(p: String) = link?.let { life.players.getOrNull(it.seatOf(p))?.name } ?: "Player $p"
        return mapOf("A" to name("A"), "B" to name("B"))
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
        tableShown = 0
        if (view == MainView.TABLE) view = MainView.STACK
        selectedObject = null
        showSummary = false
    }

    /** Back to the start of the resolution, keeping the stack. */
    fun again() {
        backToEditing()
        if (!situation.editable) preview()
    }

    /**
     * Runs the situation and shows its stack before anything resolves. Used for imported scenarios
     * the editor cannot show (board-mode casts, a prelude): the engine builds their stack.
     */
    fun preview() {
        val s = situation
        engineCall({ Resolution.start(s) { EngineHost.runBlockingOnEngineThread(it) } }) { start ->
            if (start.result.failed) {
                failure = start.result
                showFailure = true
            } else {
                stepCardClosed = false
                resolution = start
            }
        }
    }

    /** Computes on the engine thread, then applies the result here (main thread). */
    private fun <T> engineCall(compute: () -> T, then: (T) -> Unit) {
        busy = true
        viewModelScope.launch(safe) {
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

    // ---- life counter ---------------------------------------------------------------------------------

    /** +1 / −1 (or ±10 while held) on a seat; saved when the running total is committed. */
    fun lifeAdjust(seat: Int, delta: Int) {
        life = life.adjust(seat, delta)
    }

    /** The running total of a seat goes into the history (the screen calls this ~2 s after the last tap). */
    fun lifeCommit(seat: Int) {
        life = life.commit(seat)
        persistLife()
    }

    fun lifeNewGame() {
        life = life.newGame()
        persistLife()
    }

    /** Number of players and starting life; starts a new game. */
    fun lifeSetup(count: Int, startingLife: Int) {
        life = life.setup(count, startingLife)
        persistLife()
    }

    fun lifeRename(seat: Int, name: String) {
        life = life.rename(seat, name)
        persistLife()
    }

    /**
     * Opens the stack resolver for two seats of the counter: [link] says which seat is player A and
     * which is B. Their life totals go into the situation (only if they differ, since changing the
     * situation ends a resolution that is being looked at).
     */
    fun openStack(link: StackLink) {
        life = life.commitAll().copy(link = link)
        persistLife()
        val lives = life.lifeFor(link)
        if (lives.any { (p, v) -> situation.life[p] != v }) {
            edit { s -> lives.entries.fold(s) { acc, (p, v) -> acc.withLife(p, v) } }
        }
        screen = Screen.MAIN
    }

    /** The finished resolution changed life totals that can still be written back to the counter. */
    val canApplyToLife: Boolean
        get() {
            val r = resolution ?: return false
            return r.done && life.link != null && r !== lifeAppliedTo && (r.lifeDelta("A") != 0 || r.lifeDelta("B") != 0)
        }

    /** "Apply to life counter": adds the stack's life changes to the linked seats, then shows the counter. */
    fun applyToLife() {
        val r = resolution ?: return
        val link = life.link ?: return
        life = life.applyStack(link, mapOf("A" to r.lifeDelta("A"), "B" to r.lifeDelta("B")))
        lifeAppliedTo = r
        persistLife()
        showSummary = false
        screen = Screen.LIFE
    }

    private fun persistLife() {
        val text = life.commitAll().toJson()
        viewModelScope.launch(Dispatchers.IO + safe) {
            try {
                lifeFile.writeText(text)
            } catch (e: Exception) {
                Log.w("StackResolver", "could not save the life counter", e)
            }
        }
    }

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
            if (!s.editable) {
                message = "This scenario uses features the editor does not show yet: it runs as written, but cannot be edited"
                preview()
            }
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
