package stackresolver.app

// The app's brain: one AppViewModel holds all state the screens show (the situation being edited, the
// running resolution, search results, the life counter, which screen is open) and every action the user
// can take. The screens in ui/ only read these fields and call these functions.
// Created by MainActivity (`by viewModels()`), read by every composable. The engine work itself is done
// by engine/EngineHost on its own thread; the rules and data live in model/ (plain Kotlin).
// Explained in docs/guide/04-android-and-compose.md (state, view model, coroutines) and 05-the-app.md.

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

// `Float` factors: 1 = as designed, 0.5 = twice as fast, 0 = skip the animation and show the result.
/** How fast the table view plays a step: [factor] multiplies the animation times; OFF shows the result at once. */
enum class AnimationSpeed(val label: String, val factor: Float) { NORMAL("normal", 1f), FAST("fast", 0.5f), OFF("off", 0f) }

/** The app's screens. LIFE (the life counter) is the home screen; MAIN is the stack resolver. */
enum class Screen { LIFE, MAIN, EXAMPLES, SAVED, ABOUT, ENGINE_CHECK }

/** Where a card picked in the search goes: on the stack, or onto a player's battlefield. */
sealed interface SearchTarget {
    // `data object` is a singleton with a readable toString; `data class Board` carries the player and zone.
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
  *
  * It is an `AndroidViewModel`: Android keeps one instance alive while the activity is destroyed and
  * recreated (screen rotation, dark mode switch), so nothing is lost on rotation. It dies when the app
  * is closed for good. Each `var x by mutableStateOf(...)` below is an observable cell: a composable
  * that reads `vm.x` is re-run automatically when it changes. `private set` means only this class
  * writes the value; the screens read it and call a function to change it.
  *
  * Work that must not block the screen goes in `viewModelScope.launch { ... }` (a coroutine that is
  * cancelled when the view model dies); `Dispatchers.IO` is the thread pool for file access and
  * `Dispatchers.Main` is the UI thread, the only one allowed to touch state the screen shows.
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    /** Progress of the engine start: Loading (with a text), Ready or Failed. The header shows a banner while Loading. */
    var engine by mutableStateOf<EngineHost.State>(EngineHost.State.Loading("Starting"))
        private set

    /** What the user is building: stack, board, life. Replaced (never modified) by every edit. */
    var situation by mutableStateOf(Situation())
        private set
    /** The run being stepped through, or `null` while editing. Non-null means "resolving". */
    var resolution by mutableStateOf<Resolution?>(null)
        private set

    /** The last run could not resolve the stack: its problems are shown. */
    var failure by mutableStateOf<RunResult?>(null)
        private set
    /** The sheet that lists the engine's problems is open. */
    var showFailure by mutableStateOf(false)
    /** The summary sheet (totals, assumptions, log) is open. */
    var showSummary by mutableStateOf(false)

    /** Which view the main screen shows: the stack, the board editor or the animated table. */
    var view by mutableStateOf(MainView.STACK)
    /** Which screen is open; MainActivity switches on it. Starts at the life counter. */
    var screen by mutableStateOf(Screen.LIFE)

    /** The text in the search bar. */
    var query by mutableStateOf("")
        private set
    /** Where the next picked card goes (the stack, or a player's battlefield). */
    var searchTarget by mutableStateOf<SearchTarget>(SearchTarget.Stack)
        private set
    /** Card names matching [query]. */
    var results by mutableStateOf<List<String>>(emptyList())
        private set
    /** A search is waiting for its debounce delay or for the engine. */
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

    /** An engine call is running; a second Resolve press is ignored meanwhile. */
    var busy by mutableStateOf(false)
        private set
    /** A one-line notice shown by the screen (an error, "Saved as ..."). */
    var message by mutableStateOf<String?>(null)

    /** The last removal, which the user can still undo; cleared by any other edit. */
    var undo by mutableStateOf<UndoOffer?>(null)
        private set

    /** Card info by card name; `null` value = no such card. */
    val infos = mutableStateMapOf<String, CardInfo?>()
    /** Names whose info is being fetched, so each is requested only once. */
    private val loadingInfo = HashSet<String>()

    // The running search coroutine; cancelled when the user types another letter (debounce, see [onQuery]).
    private var searchJob: Job? = null

    /** Nothing started here may crash the app: errors become a message. */
    private val safe = CoroutineExceptionHandler { _, e ->
        // A CoroutineExceptionHandler is called when a coroutine started with it throws and nothing caught the error:
        // the app shows a message instead of crashing. `{ _, e -> ... }`: the first parameter (the coroutine context) is unused.
        Log.e("StackResolver", "background task failed", e)
        viewModelScope.launch(Dispatchers.Main) { message = "Something went wrong: ${e.message ?: e.javaClass.simpleName}" }
    }
    // Two files in the app's private storage: the situation being edited and the life counter. Both are saved after every change.
    private val currentFile = File(app.filesDir, "current.json")
    private val lifeFile = File(app.filesDir, "life.json")

    /** The life counter (home screen). */
    var life by mutableStateOf(LifeGame())
        private set

    // SharedPreferences: Android's small key-value store, a private XML file.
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
    /** Folder of the saved stacks (one scenario JSON file each). */
    val savedDir = File(app.filesDir, "saved").apply { mkdirs() }

    // Runs when the view model is created, once per app run. Three background jobs start: restore the life counter,
    // start the engine, and restore the last situation (the last one needs the engine for card names, see below).
    init {
        CardImages.init(app)
        // the life counter from last time
        viewModelScope.launch(safe) {
            // `withContext(Dispatchers.IO)` runs the block on a file-access thread and gives back its value, so the UI thread never reads disk.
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
            // The callback runs on the engine thread, so the state change is posted to the main thread.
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

    /** The engine is loaded and can be called. */
    val ready: Boolean get() = engine is EngineHost.State.Ready
    /** A resolution is open (the user pressed Resolve and has not gone back to editing). */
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

    /** Like [info] but waits for the answer (for code already inside a coroutine). `suspend` = may pause without blocking its thread. */
    private suspend fun infoNow(name: String): CardInfo? {
        if (infos.containsKey(name)) return infos[name]
        waitForEngine()
        return EngineHost.info(name).also { infos[name] = it }
    }

    /** Pauses the calling coroutine until the engine is ready (polling every 100 ms); throws if it failed to start. */
    private suspend fun waitForEngine() {
        while (engine !is EngineHost.State.Ready) {
            if (engine is EngineHost.State.Failed) throw IllegalStateException("engine failed")
            delay(100)
        }
    }

    /** The catalog option a stack item was made from, if the card's info is loaded. */
    fun option(item: StackItem): StackOption? = info(item.card)?.options()?.let { Editing.optionFor(it, item) }

    /** The target specs that apply to the item: per targeting part, in scenario order. */
    fun targetSpecs(item: StackItem): List<TargetSpec> = option(item)?.let { Editing.targetSpecs(it, item.modes) } ?: emptyList()

    // ---- search ---------------------------------------------------------------------------------------

    /**
     * The search bar text changed. Searching starts after two letters and 250 ms without another keystroke
     * (the previous search is cancelled), then asks the engine thread; results arrive in [results].
     */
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

    /** The next card picked in the search goes to [target] (the stack or a player's battlefield). */
    fun searchFor(target: SearchTarget) {
        searchTarget = target
        if (target is SearchTarget.Board) view = MainView.BOARD
    }

    /** Empties the search bar and sends the next pick back to the stack. */
    fun clearSearch() {
        onQuery("")
        searchTarget = SearchTarget.Stack
    }

    // ---- editing the stack ----------------------------------------------------------------------------

    /**
     * Every change of the situation goes through here: it ends a resolution in progress (the stack changed,
     * so the old result is stale), drops the Undo offer and saves.
     */
    private fun edit(change: (Situation) -> Situation) {
        if (resolving) backToEditing()
        // Undo restores a whole earlier situation: after any other edit that would throw the edit away.
        undo = null
        setSituation(change(situation))
    }

    // `save = false` is used when restoring the file we just read, which would only write it back.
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

    // Writes the situation to current.json on the IO thread; `s` is copied first so a later edit cannot change what is written.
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

    /** Whether a stack object of this kind can be the target of `spec`. */
    fun matchesStackKind(spec: TargetSpec, kind: String) = Editing.matchesStackKind(spec, kind)

    /** Whether a permanent can be offered as a target for the spec (by its printed types; the engine decides). */
    fun matchesPermanent(spec: TargetSpec, card: String): Boolean = Editing.matchesPermanent(spec, info(card)?.typeLine())

    /** Whether a card of the board (any zone) can be offered as a target for the spec. */
    fun matchesBoardCard(spec: TargetSpec, c: stackresolver.app.model.BoardCard): Boolean =
        Editing.matchesCard(spec, info(c.card)?.typeLine(), c.zone)

    /** Changes who controls a stack item (A or B). */
    fun setController(uid: Long, player: String) = edit { it.update(uid) { i -> i.copy(controller = player) } }

    /** Sets or toggles one target of a targeting part (`max` > 1: several can be chosen). */
    fun setTarget(uid: Long, part: Int, ref: String, max: Int) = edit { s -> s.update(uid) { Editing.setTarget(it, part, ref, max) } }

    /** Activates an ability from a permanent on the board, or (`null`) from a copy outside the game. */
    fun setSource(uid: Long, boardId: String?) = edit { s -> s.update(uid) { Editing.setSource(it, boardId?.let { id -> s.boardCard(id) }) } }

    /** A spell put on the stack as already cast, or cast for real so the board's permanents trigger. */
    fun setCast(uid: Long, cast: Boolean) = edit { it.update(uid) { i -> i.copy(cast = cast) } }

    /** Sets X of a spell or ability (0 to 99). */
    fun setX(uid: Long, x: Int) = edit { it.update(uid) { i -> i.copy(x = x.coerceIn(0, 99)) } }

    /** Sets how many times the kicker is paid. */
    fun setKicker(uid: Long, kicker: Int) = edit { it.update(uid) { i -> i.copy(kicker = kicker) } }

    /** Chooses or unchooses a mode; targets are laid out again for the chosen modes. */
    fun toggleMode(uid: Long, mode: Int) {
        val item = situation.item(uid) ?: return
        val o = option(item) ?: return
        edit { s -> s.update(uid) { Editing.toggleMode(it, o, mode, s.below(uid)) } }
    }

    /** Chooses a board card as the paid object of a cost kind ("sacrifice"), or clears it if it was already chosen. */
    fun setCost(uid: Long, kind: String, boardId: String) = edit { s ->
        s.update(uid) { i ->
            val cur = i.costs[kind] ?: emptyList()
            i.copy(costs = i.costs + (kind to if (boardId in cur) cur - boardId else listOf(boardId)))
        }
    }

    /** Moves a stack item to another place (0 = top), as after a drag. */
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

    /** Adds a card to a player's zone (the board editor's "Add a permanent"). */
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

    /** Sets a player's starting life in the situation (not the life counter). */
    fun setLife(player: String, life: Int) = edit { it.withLife(player, life.coerceIn(-99, 999)) }

    /** Whose turn it is (the engine needs it for sorcery timing and trigger order). */
    fun setActivePlayer(player: String) = edit { it.copy(activePlayer = player) }

    /** Taps or untaps a permanent. */
    fun toggleTapped(id: String) = edit { it.updateBoard(id) { c -> c.copy(tapped = !c.tapped) } }

    /** Sets the number of counters of one kind on a permanent (0 removes the kind). */
    fun setCounter(id: String, kind: String, n: Int) = edit {
        it.updateBoard(id) { c -> c.copy(counters = (c.counters + (kind to n.coerceIn(0, 99))).filterValues { v -> v > 0 }) }
    }

    /** Sets the damage marked on a permanent. */
    fun setDamage(id: String, n: Int) = edit { it.updateBoard(id) { c -> c.copy(damage = n.coerceIn(0, 99)) } }

    /** Gives a permanent to the other player. */
    fun setBoardController(id: String, player: String) = edit { it.updateBoard(id) { c -> c.copy(controller = player) } }

    /** Removes a card from the board and closes its sheet. */
    fun removeBoardCard(id: String) {
        selectedBoard = null
        edit { it.removeBoardCard(id) }
    }

    // ---- resolving ------------------------------------------------------------------------------------

    /** "Resolve": the first press runs the engine, then each press shows the next step (or its question). */
    fun resolveNext() = step(all = false)

    /** "Resolve all": shows every remaining step up to the next question. */
    fun resolveAll() = step(all = true)

    /**
     * Shared by [resolveNext] and [resolveAll]. If a resolution is open, just reveal more of it (no engine
     * call). Otherwise run the engine once on its thread ([engineCall]); on success the result is stored in
     * [resolution], on failure the problems are shown. See guide chapter 05, "Tracing Resolve".
     */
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

    /** The user answered the engine's question: run again with the answer added, then show the next step. */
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

    /** Takes back the last answer ("Change the previous answer"). */
    fun undoAnswer() {
        val r = resolution ?: return
        engineCall({ r.undoAnswer { EngineHost.runBlockingOnEngineThread(it) } }) { back -> if (back != null) resolution = back }
    }

    /** Closes the question without answering (it comes back with the next "Resolve"). */
    fun dismissQuestion() {
        resolution = resolution?.copy(asking = false, all = false)
    }

    /** Leaves the resolution and goes back to editing the stack. */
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

    // `<T>` is a generic: `compute` produces some T on the engine thread and `then` consumes it on the main thread.
    // `finally` always clears `busy`, even if the engine threw.
    /** Computes on the engine thread, then applies the result here (main thread). */
    private fun <T> engineCall(compute: () -> T, then: (T) -> Unit) {
        busy = true
        viewModelScope.launch(safe) {
            try {
                waitForEngine()
                // the heavy part: runs on the engine thread; this coroutine is suspended (the UI stays responsive) until it returns
                val v = withContext(EngineHost.dispatcher) { compute() }
                // back on the main thread (viewModelScope uses Dispatchers.Main), so `then` may change state the screen shows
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

    /** The engine problems that concern one stack item (for the orange label on its card). */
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

    /** Everyone back to the starting life. */
    fun lifeNewGame() {
        life = life.newGame()
        persistLife()
    }

    /** Number of players and starting life; starts a new game. */
    fun lifeSetup(count: Int, startingLife: Int) {
        life = life.setup(count, startingLife)
        persistLife()
    }

    /** Renames a seat's player. */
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

    // Saves the life counter to life.json (pending running totals are committed in the copy that is written).
    private fun persistLife() {
        // built on the calling thread (cheap), written on the IO thread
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

    /** "New stack": empties the editor and opens the resolver. */
    fun newSituation() {
        backToEditing()
        selected = null
        selectedBoard = null
        setSituation(Situation())
        view = MainView.STACK
        screen = Screen.MAIN
    }

    /** Opens a scenario (an example, a saved stack, a shared or imported file) in the editor. */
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

    /** Names the current stack. */
    fun rename(name: String) = edit { it.copy(name = name) }

    /** The current stack as scenario JSON text (for sharing and saving). */
    fun exportJson(): String = ScenarioJson.pretty(ScenarioJson.export(situation))

    /** The built-in examples: the golden scenarios copied into the app's assets at build time. */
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

    /** The saved stacks, newest first; files that no longer parse are skipped. */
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

    /** Saves the current stack under a name (letters, digits, space, - and _ only, so it is a safe file name). */
    fun save(name: String) {
        val clean = name.trim().ifBlank { "Untitled" }
        setSituation(situation.copy(name = clean))
        val file = File(savedDir, clean.replace(Regex("[^A-Za-z0-9 _-]"), "_").take(60) + ".json")
        file.writeText(exportJson())
        message = "Saved as \"$clean\""
    }

    /** Deletes a saved stack; only files inside the saved folder can be removed. */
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

/** The app's version name (set in build.gradle.kts), shown in About and in bug reports. */
object BuildInfo {
    fun versionName(app: Application): String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }
}
