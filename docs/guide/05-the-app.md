# 05. The app

This chapter walks through the Android app (`android/app/`): the plain-Kotlin model, the view model,
the engine host, then each screen and sheet, and finally a trace of what happens from tapping
**Resolve** to the result on screen. It builds on chapter 04 (activity, composables, state, view
model, coroutines) and chapter 03 (what the engine does with a scenario). The features added most
recently (life counter, table animation, swipe to remove, photo import) have their own chapter, 06;
they are mentioned here where they fit into the structure.

`docs/android-app.md` describes the app from the user's side; read it first if you have not used
it. Paths are relative to `android/app/src/main/java/stackresolver/app/` unless stated otherwise;
`file:line` pointers are from the time of writing (search for the name if a line is off).

## 1. The shape of the app

```
 ui/ (composables)  ------>  AppViewModel  ------>  model/  (plain Kotlin, tested on the JVM)
 MainActivity                    |                    Situation -- ScenarioJson --> scenario JSON
 Screens, Sheets,                |                    Resolution <-- RunResult  <-- result JSON
 MainScreen, LifeScreen,         v
 table/TableView           EngineHost (one thread) ------>  resolver-core: Resolver, CardCatalog
```

The rule that holds it together (from `CLAUDE.md`): **rulings come from Forge, never from our code.**
The app builds a scenario from what the user entered, the engine resolves it, and the app shows
what the engine reported. Nowhere does Kotlin decide what a card does. The model does contain
*editing* rules ("a spell can only target what was on the stack before it", "a new object's
controller is the opponent of the one below"), but those are about what the user may enter, not
about what Magic does; the engine has the last word and reports a problem when an entry is not
possible.

| Folder | Role |
|---|---|
| `model/` | Plain Kotlin, no Android classes. The user's input (`Model.kt`, `Editing.kt`), conversion to and from JSON (`ScenarioJson.kt`, `RunResult.kt`), stepping through a result (`Resolution.kt`), the life counter's rules (`LifeGame.kt`), the animation's effects (`StepAnimation.kt`), photo matching (`PhotoCards.kt`) |
| `engine/` | `EngineHost`: the engine thread and every call into resolver-core |
| `images/` | `CardImages`: Scryfall pictures, cached |
| `photo/` | The Android half of the photo import (chapter 06) |
| `ui/` | The screens and sheets (composables), the theme, the table animation in `ui/table/` |
| top level | `MainActivity`, `AppViewModel`, `SpikeRunner` (the "Engine check" page) |

Because `model/` has no Android in it, `android/app/src/test` runs it on a normal JVM against the
real engine (`./gradlew :app:testDebugUnitTest`): build a situation the way the screens do, write
the scenario, run Forge, step through the result. That is the main safety net.

## 2. The model

### `Model.kt`: what the user is building

Four data classes (immutable; every edit returns a changed copy, chapter 04 section 4):

- **`StackItem`** (`model/Model.kt:33`): one object on the stack, entered by the user. `uid` is a
  number that never changes (the scenario id is `"s$uid"`, the reference other objects use to
  target it is `"@s$uid"`). `card`, `kind` (`spell`, `ability`, `trigger`, `copy`), `label`, `text`,
  `face` and `alt` (which face or alternative cost of the card), `index` (which ability or trigger,
  1-based), `controller` (`"A"` or `"B"`), `targets` (a list per targeting part; each entry is
  `"A"`, a board id, `"@s3"` for another stack object, or `"?..."` for "unspecified"), `x`,
  `modes`, `kicker`, `costs` (paid objects the effect looks at), `cast` ("Cast now": cast for real,
  so the board reacts) and `source` (an ability activated from a permanent of the board).
- **`BoardCard`** (`:69`): a card in a player's zone (battlefield, hand, graveyard or exile) with
  its id `b1`, `b2`, ..., tapped, counters, damage and controller.
- **`Situation`** (`:91`): everything entered: names, life of A and B, the board, the stack **top
  first**, whose turn it is, `nextUid`. Its methods are the editing operations: `push`, `update`,
  `remove`, `move`, `addBoardCard`, `updateBoard`, `removeBoardCard`, `withLife`. `remove` and
  `move` keep targets legal: removing an object clears every target that pointed at it; moving an
  object above its target clears that target. `raw` is the original text of an *imported* scenario
  that uses features the editor cannot show; then `editable` is false and the scenario runs as
  written but cannot be edited.
- `PLAYERS = ["A", "B"]` and `other(player)`: the engine and the app support exactly two players.
  The life counter's six seats are mapped onto A and B (chapter 06).

### `Editing.kt`: defaults and target rules

`Editing` is an `object` of functions on those classes, using the Java types of
`resolver-core`'s `CardCatalog` (`CardInfo`, `StackOption`, `TargetSpec`) that describe what a card
can put on the stack. `Editing.newItem` (`:39`) builds the item for a picked option: controller
(the opponent of the top object, or the controller of the permanent it comes from), default
targets (`defaultTarget`: the object below it for a counterspell, the opponent for "any target",
an unspecified placeholder for "target creature"), the first modes that need nothing more, X = 1.
Others: `setTarget`, `toggleMode`, `missingTargets`, `matchesPermanent`/`matchesCard` (which board
cards a target spec may offer), `optionFor` (which catalog option an item was made from).
`EditingTest` checks them, each time by resolving the result with the real engine.

### `ScenarioJson.kt`: Situation to scenario and back

- `ScenarioJson.build(situation, choices, boards)` (`:36`) makes the JSON the engine runs. For an
  editable situation, `editorScenario` writes both players (life and zones only when not at the
  defaults), the active player, and one **action per stack item, oldest first** (the situation
  keeps the stack top first, the scenario lists what was put on it first), by `put(item)` (`:112`).
  Each item becomes a `put` (already on the stack), a `cast` ("Cast now") or an `activate` (an
  ability activated from a board permanent). `choices` are the answers to the engine's questions
  so far. `boards = true` sets `options.boards`, which asks the engine to report the board after
  every step (the Board view and the table need it). For a `raw` situation the original JSON is
  used, with the app's own `choices` and `options` laid over it.

  For a stack of Lightning Bolt (A) and Counterspell (B) targeting it, this is the whole scenario:

  ```json
  { "format": "stack-scenario/1",
    "players": [ { "id": "A" }, { "id": "B" } ],
    "actions": [
      { "id": "s1", "put": "Lightning Bolt", "player": "A", "targets": [ ["B"] ] },
      { "id": "s2", "put": "Counterspell",   "player": "B", "targets": [ ["@s1"] ] }
    ],
    "options": { "boards": true } }
  ```

- `ScenarioJson.export` (`:54`) is the same without the app-only options: the format for saving,
  sharing and the bug report.
- `ScenarioJson.parse` (`:151`) reads a scenario (an example, a saved file, an import). What the
  editor can show becomes a `Situation`; **anything else makes the scenario read-only** (`raw`):
  board-mode casts with abilities or triggers, a prelude, hands in unknown shapes, unknown options.
  It is conservative on purpose: better to run the scenario as written than to lose a field when
  writing it back. `ModelEngineTest.goldenScenariosSurviveTheEditor` reads every golden scenario
  into the editor and back, and checks that it runs to the same status and exports to the same
  situation.

### `RunResult.kt`: the engine's answer as Kotlin

`RunResult.parse` turns the result JSON into data classes: `status`, `problems`, `assumptions`,
`warnings`, `question` (when the engine needs a decision), the stack before resolving
(`stackBefore`) and where it stopped (`stackNow`), `boardBefore`, a list of `Step`s (what resolved,
the outcome, `removedFromStack`, `stackAfter`, `changes` with life, cards moved and objects created,
and the board), the `final` board and the log. Every field has a default for when the engine leaves
it out, and `json` keeps the original so the bug report can attach it. `asks`, `failed` and
`resolved` summarise the status; a `Problem`'s `actionIndex` says which stack item it is about.

### `Resolution.kt`: stepping through a result

The engine runs a scenario to the end (or to the next question) in one call that takes a few
milliseconds in a release build. The app then **reveals** the result one step at a time.
`Resolution` (`:29`) is that revealed state: the `situation` that was run, the `choices` so far,
the `result`, and `shown` (how many steps are on screen). It is immutable; `next()` returns a copy
with `shown + 1`, or, when all steps are shown and the engine had a question, one with
`asking = true`. Its derived views are what the screens read: `stack` (the engine's stack after the
step on screen), `board`, `life(player)`, `lastStep`, `done`.

Answering a question does not pause the engine (there is nothing paused); `Resolution.answer`
adds the answer to `choices`, **builds the scenario again with all answers so far and runs it
again from the start**, then keeps the same `shown`. Runs are deterministic, so the first steps
come out identical, and the new run goes on past the question. `undoAnswer` drops the last answer
and runs again. The constructor `Resolution.start(situation, engine)` takes the engine as a
function, `typealias Engine = (JsonObject) -> JsonObject`: the app passes
`EngineHost.runBlockingOnEngineThread`, the tests pass `Resolver.run`.

### The other model files

- `LifeGame.kt`: the life counter (chapter 06).
- `StepAnimation.kt`: turns one step of a result into visual effects for the table (chapter 06).
- `PhotoCards.kt`: turns OCR text lines into recognised cards (chapter 06).

## 3. `AppViewModel`

`AppViewModel.kt` is about 800 lines, but it is a long list of small functions in groups, with
section comments in the file. The groups:

| Group | State it keeps | Functions |
|---|---|---|
| Engine | `engine` (`Loading`/`Ready`/`Failed`), `ready`, `busy` | `waitForEngine` |
| Card info | `infos` (a state map name to `CardInfo?`) | `info(name)` returns the info if loaded and otherwise starts loading it and returns `null`; the screen redraws when it arrives. `option(item)`, `targetSpecs(item)` |
| Search | `query`, `results`, `searching`, `searchTarget` | `onQuery` (debounced), `searchFor`, `clearSearch` |
| Editing the stack | `situation`, `selected` (the item whose sheet is open), `undo` | `add`, `setController`, `setTarget`, `setSource`, `setCast`, `setX`, `setKicker`, `toggleMode`, `setCost`, `move`, `remove`, `undoRemove`, `dropUndo` |
| Editing the board | `selectedBoard` | `addToBoard`, `addBoardCards`, `setLife`, `setActivePlayer`, `toggleTapped`, `setCounter`, `setDamage`, `setBoardController`, `removeBoardCard` |
| Resolving | `resolution`, `failure`, `showFailure`, `showSummary`, `selectedObject`, `stepCardClosed`, `view`, `tableShown`, `animationSpeed` | `resolveNext`, `resolveAll`, `answer`, `undoAnswer`, `dismissQuestion`, `backToEditing`, `again`, `preview`, `nextAnimationSpeed`, `tableNames` |
| Life counter | `life` | `lifeAdjust`, `lifeCommit`, `lifeNewGame`, `lifeSetup`, `lifeRename`, `openStack`, `canApplyToLife`, `applyToLife` |
| Whole situations | `screen`, `message` | `newSituation`, `load`, `rename`, `exportJson`, `examples`, `saved`, `save`, `deleteSaved`, `reportText` |

Four functions hold most of the logic:

- **`edit(change)`** (`:307`): every change of the situation goes through it: it leaves the
  resolution (the old result is stale), clears the Undo offer, and calls `setSituation(change(situation))`,
  which stores it, clears any failure, saves it (`persist`), and fills in the label and text of
  items read from a file once their card's info is known.
- **`add(info, option)`** (`:346`): the user picked a result of the search. It makes the item
  (`Editing.newItem`), pushes it with `edit`, clears the search, and opens the item's sheet right
  away if something must still be chosen (X, modes, a target with no default).
- **`step(all)`** (`:491`): "Resolve" and "Resolve all"; traced in section 6.
- **`engineCall(compute, then)`** (`:593`): the pattern for every call into the engine (chapter 04
  section 5).

`init` (`:186`) starts three background jobs when the app starts: restore the life counter, start
the engine, and restore the situation from last time (it waits for the engine, because filling in
card texts needs card info). `reportText()` builds the text for "Report a wrong result": the
scenario, the answers given and what the engine said.

The Undo of a removal (`remove`, `undoRemove`, `dropUndo`; the offer is an `UndoOffer`) is chapter 06.

## 4. `EngineHost` and `CardImages`

`engine/EngineHost.kt` (chapter 04 section 6) is the only door to the engine: one dedicated thread
with a 64 MB stack, an `unpackResources` step, `start` (unpack, initialise Forge, warm the search
index), and `search`, `info`, `run`, `onEngineThread`, `runBlockingOnEngineThread`. Its `State`
(`Loading`, `Ready`, `Failed`) drives the banner under the header.

On the other side of that door is `resolver-core`: `CardCatalog.search(text, max)` for the search
bar, `CardCatalog.info(name)` for the stack options of a card (what it can put on the stack, with
target specs, modes, X, kicker; chapter 03 section 12), and `Resolver.run(JsonObject)` for a
scenario.

`images/CardImages.kt` fetches card pictures from Scryfall on demand: one request at a time at
least 120 ms apart, with a descriptive User-Agent, a memory cache (an `LruCache` of an eighth of
the heap) and a disk cache (`cache/scryfall/`), never altering or cropping an image, and a switch
in About. A failed card is not asked for again that session; the app then draws its own card frame
(`ui/CardViews.kt`, `DrawnCard`). `CardImage` (composable) shows the image once `CardImages.load`
returns it, using `LaunchedEffect` (chapter 04).

## 5. The screens

`MainActivity.App` (`MainActivity.kt:108`) switches on `vm.screen`: `LIFE` (the home screen),
`MAIN` (the stack resolver), `EXAMPLES`, `SAVED`, `ABOUT`, `ENGINE_CHECK`. It also owns the "save"
and "import" dialogs and the file picker, and defines the back-button behaviour (from the
resolver's own pages to the resolver; from the resolver to the life counter; from the counter out
of the app).

### `ui/MainScreen.kt`: the stack resolver

`MainScreen` (`:117`) is a column: `Header`, `EngineBanner`, the area for the current view, and
`BottomBar`; over it the sheets (`Sheets(vm)`), and the Undo bar or a message.

- **`Header`** (`:155`): both players' life as pills (`vm.resolution?.life(p)` while resolving, with
  the change so far, else the situation's), the view switch (Stack, Board, Table; its label names
  the next view) and the menu.
- **The area** switches on `vm.view`: `MainView.STACK` shows `StackArea`, `BOARD` shows
  `BoardView`, `TABLE` (only while resolving) shows `table/TableView`.
- **`StackArea`**: while resolving it shows the engine's stack (`vm.resolution.stack`, read-only,
  tap for details); while editing the user's items, each turned into a `VisualItem`.
  `VisualStack` (`:367`) draws the stack as overlapping cards, the oldest at the top of the screen
  and the one that resolves next fully visible just above the search bar. Each card has a
  stack of modifiers: an offset animated to its slot (`animateDpAsState`), a `graphicsLayer` for
  drag and swipe, and three input handlers: a swipe to remove, a long-press drag to reorder
  (`detectDragGesturesAfterLongPress`; the new position is the slot nearest to where it was dropped,
  which calls `vm.move`) and a tap (`onTap`).
- **`StepCard`**: the card at the top that says what the last step did, from `stepLines` (life,
  tokens, cards moving, objects countered, new triggers). Not shown on the table, which
  shows the step itself.
- **`SearchResults` / `SearchResult` / `OptionButton`**: while the search bar has text, a list
  slides up with one block per matching card and one button per option the card offers (each face,
  ability, trigger; mana abilities and triggers that need the triggering event are shown disabled
  with the reason). Tapping calls `vm.add`.
- **`BottomBar`** (`:660`): the search field while editing; "Edit stack" and "Resolve all" while
  resolving; and the main button, labelled **Resolve**, **Answer** (the engine has a question) or
  **Again** (everything resolved).
- Helpers other files use: `refLabel`, `targetsText`, `cleanEngineText` (the engine puts ids like
  `[s1]` in its texts; this strips them), `PrimaryButton`, `SecondaryButton`.

### `ui/BoardView.kt`

The board. While editing: per player, the permanents (tap one for its sheet, `BoardCardSheet`:
tapped, counters, damage, controller, remove), buttons to add a permanent or a card in a hand,
graveyard or exile (they point the search bar at that player, `vm.searchFor`), "From a photo"
(chapter 06), and whose turn it is. While resolving: the board the engine reported after the step
on screen (`ResolvedPlayer`), read-only.

### `ui/Sheets.kt`: the bottom sheets

`Sheets(vm)` (`:61`) shows at most one sheet, picked by a `when` on view model fields (the order
is the priority):

| Sheet | Opens when | Shows |
|---|---|---|
| `QuestionSheet` (`:342`) | the engine has a question (`resolution.asking`) | yes/no buttons, an ordering list (up/down arrows), one option or several (min..max); "Let the engine decide", "Change the previous answer" |
| `FailureSheet` (`:409`) | `vm.showFailure` | the engine's messages; tapping one opens the item it is about |
| `SummarySheet` (`:440`) | `vm.showSummary` | totals, steps in words, assumptions, warnings, the engine's own choices, the log; "Apply to life counter" |
| `ItemSheet` (`:116`) | `vm.selected` is set | controller, "activated from", "already cast" or "cast now", modes, X, kicker, targets per targeting part (players, board cards, objects below on the stack, "does not matter"), the paid objects the engine asks for, remove, move to top |
| `BoardCardSheet` (`ui/BoardView.kt:182`) | `vm.selectedBoard` is set | one permanent |
| `ObjectSheet` (`:306`) | `vm.selectedObject` is set | an engine stack object while resolving (read-only) |

All are built on `Sheet(title, onClose) { ... }` (`:85`), a Material 3 `ModalBottomSheet`. The
buttons and steppers they share (`AccentButton`, `DangerButton`, `Segment`, `Stepper`) are also
defined in this file.

### The other files

- `ui/Screens.kt`: `ScenarioList` (used by `ExamplesScreen`, which lists the golden scenarios copied
  into the app's assets at build time, and `SavedScreen`), `SaveDialog`, `ImportDialog`,
  `AboutScreen` (notices, the images switch, licences, links) and `EngineCheckScreen` (runs
  `SpikeRunner`'s measurements).
- `ui/CardViews.kt`: the pieces cards are made of: `VisualItem` (one stack object for drawing),
  `StackCard`, `CardImage`, `DrawnCard`, pills, chips, badges.
- `ui/Theme.kt`: `Palette` (every colour, by role) and `StackTheme` (the dark Material scheme).
- `ui/LifeScreen.kt`, `ui/table/TableView.kt`, `ui/PhotoImport.kt`: chapter 06.
- `SpikeRunner.kt`: the Phase 2 spike (unpack, load, time the proof-of-concept scenarios), kept as
  the "Engine check" page in About.

## 6. Tracing "tap Resolve"

The stack is Lightning Bolt (A) targeting B, then Counterspell (B) targeting the Bolt. The user taps
**Resolve**. Step by step, with the function that does each:

**1. The button.** `BottomBar` (`ui/MainScreen.kt:660`) draws a `PrimaryButton` whose label is
"Resolve" (`vm.resolution` is null, `vm.ready` is true, the stack is not empty) and whose click
lambda is `if (done) vm.again() else vm.resolveNext()` (`:688`). The tap runs on the main thread.

**2. The view model.** `AppViewModel.resolveNext()` (`:481`) calls `step(all = false)` (`:491`).
There is no resolution yet, and the stack is not empty, so it takes a snapshot of the situation
(`val s = situation`) and calls `engineCall`.

**3. Off the main thread.** `engineCall` (`:593`) sets `busy = true` (the button label becomes "..."
and further presses are ignored), starts a coroutine in `viewModelScope`, waits until the engine is
ready, and does `withContext(EngineHost.dispatcher) { compute() }`. The main thread is free again;
the screen stays responsive.

**4. Situation to scenario.** On the engine thread `compute` runs
`Resolution.start(s) { EngineHost.runBlockingOnEngineThread(it) }` (`model/Resolution.kt:93`). It
first calls `ScenarioJson.build(situation)` (`:36`): `editorScenario` (`:62`) writes the JSON shown
in section 2, calling `put(item)` (`:112`) once per stack item, oldest first, with ids `s1`, `s2`
and the Counterspell's target written as `"@s1"`.

**5. The engine.** `EngineHost.runBlockingOnEngineThread` (`engine/EngineHost.kt:66`) calls
`Resolver.run(JsonElement)` (`resolver-core/.../Resolver.java:86`): parse and validate
(`ScenarioParser`), build the Forge game, put both objects on the stack, resolve until it is empty,
and record everything. Chapter 03 traces that in detail for scenario 01. It returns the result JSON:
status `resolved`, `stackBeforeResolving` (Counterspell, Lightning Bolt), `boardBeforeResolving`,
and `steps`: step 1 Counterspell resolves and counters the Bolt (`removedFromStack`), step 2 does
not exist (the stack is empty). Rulings, and the text of every step, come from Forge.

**6. Result JSON to Kotlin.** Back in `Resolution.start`, `RunResult.parse(...)`
(`model/RunResult.kt:43`) turns the JSON into the data classes of section 2, and
`Resolution(situation, emptyList(), result)` is created with `shown = 0`. That is the value
`engineCall` returns from the engine thread.

**7. Back on the main thread.** `engineCall` calls `then(start)`, the lambda from `step`
(`:505`). If `start.result.failed` (invalid scenario, a missing target, ...) it stores
`failure = start.result` and `showFailure = true`: `Sheets` then shows `FailureSheet` listing the
engine's messages, each tapping through to the item to fix. Otherwise it resets the Step card
(`stepCardClosed = false`), `tableShown = 0`, switches the view to the table unless animations are
off, and sets `resolution = start.next()`, which has `shown = 1`. Then `engineCall`'s `finally`
clears `busy`.

**8. The screen redraws.** `vm.resolution`, `vm.view` and `vm.busy` are Compose state, and the
composables that read them are called again (recomposition, chapter 04 section 3):

- `MainScreen` (`:117`) now takes the `TABLE` branch and calls `TableView(vm)`
  (`ui/table/TableView.kt:119`). Its `LaunchedEffect(r.result, r.shown, ...)` sees that
  `vm.tableShown` (0) is behind `r.shown` (1), builds `StepAnimation.of(r.result, 0)` (chapter 06)
  and plays its beats: the Counterspell glows and flies to B's graveyard, the Bolt shakes and
  flies to A's.
- With the view on the stack instead, `StackArea` reads `vm.resolution.stack`
  (`steps[0].stackAfter`, empty) and `StepCard` shows "Final step: the stack is empty" with
  lines that say what the step did (the Bolt countered, going to the graveyard).
- `Header` reads `r.life(p)` and `r.lifeDelta(p)`: life pills update.
- `BottomBar` reads `r.done`: all steps shown and no question, so the button now says **Again**.

**9. The next presses.** With several steps, a second tap on Resolve runs `step` again, but now
`resolution != null`: it does **no engine call**; it only sets `resolution = r.next()` (`:497`),
one step more. "Resolve all" does `r.toEnd()`. The steps were all computed in step 5.

**10. A question.** If the engine needed a decision (Mana Leak's "pay {3}?"), the result has status
`needs_input` and a `question`; the steps before it are shown normally, then `next()` returns a
`Resolution` with `asking = true` and `Sheets` shows `QuestionSheet`. The answer goes to
`vm.answer(values)` (`:533`), which calls `engineCall` with `Resolution.answer`: it appends the
answer to `choices`, **builds the scenario again with those answers and runs the whole thing
again** from the start (steps 4 to 6), keeps `shown`, and goes on to the next step. Nothing was
ever paused in the engine.

**11. Going back.** "Edit stack" calls `backToEditing()`: `resolution = null`, the view goes back
from the table to the stack. Any edit does the same through `edit(...)`. "Again" calls `again()`.

The whole path in one line: **button, `vm.resolveNext`, `engineCall`, (engine thread:)
`Resolution.start`, `ScenarioJson.build`, `Resolver.run`, `RunResult.parse`, (main thread:)
`vm.resolution`, recomposition.**

## 7. Tracing "pick a card from the search"

A shorter trace, because it shows the other direction (user input to state) and the info cache:

1. Typing calls `vm.onQuery(q)` (`:268`): it cancels the previous search coroutine, waits 250 ms,
   and asks `EngineHost.search` (the engine thread, `CardCatalog.search`). `vm.results` changes and
   `SearchResults` redraws.
2. Each `SearchResult` calls `vm.info(name)` (`:226`). The first call returns `null` and starts
   `EngineHost.info(name)` (`CardCatalog.info`); when it returns, `vm.infos[name]` changes (it is a
   state map) and the row redraws with its options. The cache means each card is asked for once.
3. Tapping an option calls `vm.add(info, option)` (`:346`): `Editing.newItem` makes the item,
   `edit { it.push { ... } }` puts it on top of the stack and saves `current.json`, the search
   clears, and if something must be chosen the item's sheet opens.
4. `MainScreen` redraws: `StackArea` builds `VisualItem`s from the new `situation` and
   `VisualStack` animates the new card into place.

## 8. Tests

`android/app/src/test/java/stackresolver/app/model/`, TestNG, run on the JVM:

| Test | Checks |
|---|---|
| `ModelEngineTest` | situation to JSON to engine to result to steps; answering a question by running again; problems that point at an item; editing keeps targets legal; every golden scenario survives a round trip through the editor |
| `EditingTest` | what picking a card from the search produces (controller, targets, modes), each checked by resolving it |
| `LifeGameTest` | the life counter's bookkeeping, layouts, saving, the link with the stack |
| `StepAnimationTest` | the effects and beats of a step, on golden scenarios and small stacks |
| `PhotoCardsTest` | photo text to cards (chapter 06) |

Nothing tests the composables themselves; the loop in `CLAUDE.md` (`scripts/device.sh`: install,
`ui`, `tap`, `shot`, `log`) is how the screens are checked. Chapter 07 has the recipes.
