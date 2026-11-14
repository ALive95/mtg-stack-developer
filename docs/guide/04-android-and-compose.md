# 04. Android and Jetpack Compose

This chapter explains the platform the app runs on, using the app's own code as examples: what an
Android app is made of (an *activity* and a *manifest*), how the screen is described with
*Jetpack Compose*, how state changes make the screen redraw (*recomposition*), where the app's
state lives (the *view model*), how work is moved off the screen's thread (*coroutines* and
*dispatchers*), and the one extra thread that runs the rules engine.

It assumes chapter 01 (Kotlin: `val`/`var`, data classes and `copy`, lambdas, extension functions,
`when`). Chapter 05 then walks through the app itself; chapter 06 covers the newer features.
Paths are relative to `android/app/src/main/java/stackresolver/app/` unless stated otherwise;
`file:line` pointers are from the time of writing (search for the name if a line is off).

## 1. What an Android app is

An Android app is not one program with a `main`. It is a bundle (an APK) that declares to the
system what *components* it offers; the system starts them when needed and can stop them when
memory is short. This app has exactly one component of interest, an **Activity**: one window with
a life cycle. (It also declares a `FileProvider`, a small helper that lets the camera app write a
photo into our cache folder; chapter 06.)

### The manifest: `android/app/src/main/AndroidManifest.xml`

The manifest is the app's declaration. The parts that matter here:

| Entry | Meaning |
|---|---|
| `<uses-permission android:name="android.permission.INTERNET"/>` | The app may use the network. Only card images from Scryfall use it; everything else is offline. No camera or storage permission is declared on purpose (photos go through the system camera and picker, see chapter 06). |
| `<activity android:name=".MainActivity" android:exported="true" ...>` | The window. `exported` means other apps may start it. |
| `<intent-filter>` with `MAIN` and `LAUNCHER` | "This is the app's front door": it gives the launcher icon. |
| `<intent-filter>` with `VIEW`, scheme `content`/`file`, mime type `application/json` | "I can open `.json` files": a scenario file opened from a file manager or an e-mail comes to us. |
| `android:launchMode="singleTask"` | At most one instance of the window. If a second scenario is opened while the app runs, the system does not start another window; it calls `onNewIntent` on the existing one. |
| `android:windowSoftInputMode="adjustResize"` | When the keyboard opens, the window shrinks instead of being covered. (The Compose side adds `imePadding()`, see `ui/MainScreen.kt`, `MainScreen`.) |
| `android:largeHeap="true"` | Asks for a bigger Java heap. Forge and the card database need it. |
| `android:allowBackup="false"` | Android's cloud backup does not copy the app's files. |
| `android:theme="@android:style/Theme.Material.NoActionBar"` | The theme of the window before Compose draws anything (no title bar). Colours inside the app come from `ui/Theme.kt`. |

The `build.gradle.kts` of the module (`android/app/build.gradle.kts`) sets `minSdk = 26` (Android
8.0 and newer), the version name and code, signing and the dependencies. Chapter 01 and
`docs/testing-on-phone.md` cover that side.

### Intents: how components talk

An **Intent** is a message: an action ("send this text", "view this file") plus data. When another
app shares a scenario to ours, Android delivers an Intent to `MainActivity`. The same mechanism
works outwards: `MainActivity.share` builds an `ACTION_SEND` Intent and asks Android to show its
share sheet; `MainActivity.openUrl` builds an `ACTION_VIEW` Intent for a link.

```kotlin
// MainActivity.kt (handleIntent): a scenario shared to the app, or opened with it
val text = when (intent?.action) {
    Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)     // shared as text
    Intent.ACTION_VIEW -> intent.data?.let { readUri(it) }             // opened as a file
    else -> null
} ?: return
vm.load(text, "Imported")
```

Files arrive as a `Uri` (an address like `content://...`), not as a path, so they are read through
`contentResolver.openInputStream(uri)` (`MainActivity.readUri`).

### The Activity and its life cycle

`MainActivity` (`MainActivity.kt:44`, `onCreate`) extends `ComponentActivity`, the base class of
activities that host Compose. Android calls its methods at fixed moments:

- `onCreate`: the window is being made. The app creates its view model, switches on edge-to-edge
  drawing (`enableEdgeToEdge()`: the app draws behind the status and navigation bars and the
  screens add padding for them), handles the Intent that started it and calls `setContent { ... }`,
  which hands the whole window to Compose.
- `onNewIntent`: a new Intent arrived while the activity already exists (see `singleTask`).
- Destruction: **the system destroys and recreates the activity** when the phone is rotated,
  when dark mode is switched, when the language changes, and when memory is short. That is not an
  edge case; it is the normal life of an Android window. Anything stored in the activity's own
  fields, or in `remember`, is lost then. This single fact explains much of the app's structure:
  state lives in a **view model**, which Android keeps alive across such recreations (section 4).

A `Context` is Android's handle to "the app and its environment": files folder, assets, system
services. An Activity is a `Context`, and so is the `Application` object. Code that needs files or
preferences takes one (`CardImages.init(context)`, `EngineHost.start(context, ...)`).

## 2. Composable functions

Jetpack Compose is a way to write the screen as Kotlin functions. You do not create views and
change them later (the older Android way); you write a function that **describes the screen for the
current state**. When the state changes, Compose calls the function again and updates only what
differs. Think of the screen as a pure function of state: `screen = f(state)`.

A function marked `@Composable` can be called only from other composable functions (or from
`setContent`). Calling one *emits* a piece of UI into the place where it is called. `MainActivity.App`
(`MainActivity.kt:108`) is the root:

```kotlin
@Composable
private fun App(vm: AppViewModel) {
    ...
    when (vm.screen) {                       // reads state: App depends on vm.screen
        Screen.LIFE -> LifeScreen(vm)        // each branch emits a whole screen
        Screen.MAIN -> MainScreen(vm, menu)
        Screen.EXAMPLES -> ExamplesScreen(vm)
        ...
    }
}
```

There is no navigation library: `vm.screen` is an enum, `App` shows the screen it names, and
"opening a screen" is `vm.screen = Screen.ABOUT`. Back is handled with `BackHandler(enabled = ...)`,
which intercepts the system back gesture while its condition is true.

### Layout: `Box`, `Column`, `Row`

Three containers do nearly all layout:

| Composable | Places its children |
|---|---|
| `Column` | one under the other |
| `Row` | side by side |
| `Box` | on top of each other (later children are drawn above earlier ones) |

A container takes its children as a trailing lambda: `Column { Text("a"); Text("b") }`. `Text`
draws text, `Spacer` leaves a gap, `Icon` draws an icon. Material 3 (`androidx.compose.material3`)
supplies ready-made parts: `AlertDialog`, `ModalBottomSheet`, `DropdownMenu`, `Switch`,
`OutlinedTextField`. The app draws most of its own buttons and chips from `Box` and `Text`
(`ui/Sheets.kt`: `AccentButton`, `Segment`; `ui/CardViews.kt`: `Chip`, `Pill`) to match the design.

`LazyColumn` is a vertical scrolling list that builds only the rows currently on screen (the
counterpart of Android's old `RecyclerView`): `ui/Screens.kt` (`ScenarioList`), the search results
(`ui/MainScreen.kt`, `SearchResults`) and the life history use it.

### Modifiers

Size, spacing, background, clicks and gestures are not parameters of each composable but a chain
of **modifiers**, applied in order:

```kotlin
// ui/CardViews.kt: ControllerBadge
Box(
    modifier.size(size).clip(CircleShape).background(Palette.player(player)),
    contentAlignment = Alignment.Center,
) { Text(player, ...) }
```

Read it left to right: this box is `size` wide and tall, then cut to a circle (`clip`), then
painted (`background`). Order matters: `padding(8.dp).background(red)` paints inside the padding,
`background(red).padding(8.dp)` paints under it. Most composables take a `modifier: Modifier =
Modifier` parameter so the caller can add to the chain, and put it first in their own.

Units: `dp` is a length that is the same physical size on every screen, `sp` the same for text and
scaled by the user's font-size setting. Touch handling works in raw pixels, so the code converts
with `LocalDensity` (`ui/MainScreen.kt`, `VisualStack`, `peekPx`).

Modifiers that appear often:

| Modifier | What it does |
|---|---|
| `fillMaxSize()`, `fillMaxWidth()`, `weight(1f)` | take all the space, or a share of it (`weight` splits what is left in a `Row`/`Column`) |
| `padding(...)`, `offset(x, y)` | space inside / shift the drawing position |
| `clip(shape)`, `background(color)`, `border(...)`, `shadow(...)` | looks |
| `clickable { ... }` | makes it tappable (with the ripple and accessibility role) |
| `verticalScroll(state)` | scrolls its content |
| `semantics { contentDescription = "..." }` | text for screen readers; also what `scripts/device.sh ui` lists |
| `zIndex(n)` | which overlapping sibling is drawn on top |
| `graphicsLayer { ... }` | moves, scales, rotates or fades the *drawn* result without laying it out again; cheap, used for every animation |
| `pointerInput(key) { ... }` | raw touch handling (drags, long presses) |
| `statusBarsPadding()`, `navigationBarsPadding()`, `imePadding()` | keep clear of the system bars and the keyboard |

## 3. State and recomposition

The central idea: **state** is a value that, when it changes, makes the composables that *read* it
run again. Compose provides it as `mutableStateOf(value)`: an observable cell.

```kotlin
var open by remember { mutableStateOf(false) }       // ui/MainScreen.kt, Header
...
IconButton(onClick = { open = true }) { ... }        // tapping changes the state
DropdownMenu(expanded = open, onDismissRequest = { open = false }) { ... }   // reads it
```

When `open` changes, Compose **recomposes**: it calls again exactly those composable functions
that read `open` (not the whole screen) and updates what differs. This is what "recomposition"
means. Three consequences to keep in mind:

- A composable can be called again at any moment, many times per second during an animation, so
  it must not do slow work or have side effects in its body. It only *describes* UI.
- Because `open` is read inside the lambda passed to `DropdownMenu`, only that part re-runs.
- Compose finds out what depends on what by recording reads while composing; there is no
  subscription code to write.

`by` is Kotlin's property delegation: `var open by remember { mutableStateOf(false) }` makes `open`
read and write like an ordinary variable while the state object sits behind it. (That is why files
import `androidx.compose.runtime.getValue` and `setValue`.) Without `by` you would write
`open.value`.

### `remember`

A composable function runs again and again, so a plain local variable would be reset on every run.
`remember { ... }` computes a value once and keeps it between recompositions, for as long as this
composable stays on screen:

```kotlin
// ui/CardViews.kt: CardImage
var image by remember(name, size) { mutableStateOf<ImageBitmap?>(...) }
```

`remember(name, size)` also forgets and recomputes when `name` or `size` changes: a different card
is a different image. A `remember`ed value is lost when the composable leaves the screen **or the
activity is recreated** (section 1). For small, purely visual things that is fine (is this menu
open?). For anything that matters, use the view model. For a few values that must survive
recreation without being app state (which player's "From a photo" button opened the dialog, the
camera's temp file path) the app uses `rememberSaveable`, which stores them in Android's saved
instance state (`ui/BoardView.kt`, `ui/PhotoImport.kt`).

### State hoisting

A pattern used everywhere: a composable does not own the state it shows; it takes the value and a
callback. `Stepper(value, onChange)` (`ui/Sheets.kt`) shows a number and calls `onChange(value + 1)`;
who stores the number is the caller's business. The sheets call `vm.setX(...)`, the player dialog
calls a lambda that sets a local `remember`ed variable. The state flows down, the events flow up
(`onClick`, `onChange`), and the composable stays easy to reason about and to reuse.

### Side effects: `LaunchedEffect`, `DisposableEffect`, `rememberCoroutineScope`

Composable bodies must be free of side effects, but some things have to happen *because* a
composable appeared: fetch an image, wait two seconds, keep the screen on. Compose has three tools:

| Tool | Use | Example in the app |
|---|---|---|
| `LaunchedEffect(keys) { ... }` | Starts a coroutine when the composable enters the screen; cancels and restarts it when a key changes; cancels it when the composable leaves. | `CardImage` loads its picture (`ui/CardViews.kt:136`); the life panel commits a running total two seconds after the last tap, restarting on every change of `pending` (`ui/LifeScreen.kt:175`); the table's animation clock (`ui/table/TableView.kt`, `LaunchedEffect(r.result, r.shown, ...)`); the Undo bar's six-second timer (`ui/MainScreen.kt`, `UndoBar`). |
| `DisposableEffect(key) { ...; onDispose { ... } }` | A set-up with a clean-up when the composable leaves. | `LifeScreen` sets `keepScreenOn = true` and undoes it on leaving (`ui/LifeScreen.kt:101`). |
| `rememberCoroutineScope()` | A coroutine scope tied to the composable, for starting work from an event handler (a click), where `LaunchedEffect` cannot be used. | `EngineCheckScreen` starts the measurements from the Run button (`ui/Screens.kt`). |

`rememberUpdatedState(x)` solves a small trap: a long-running effect (the "hold to repeat" touch
handler in `ui/LifeScreen.kt`, `HalfButton`) would keep calling the callback it saw when it
started; wrapping the callback makes it always call the newest one.

### Composition locals

`LocalContext.current` returns the Android `Context` of the place where it is called; `LocalDensity`
the pixel density; `LocalView` the Android `View` hosting the composition; `LocalFocusManager` the
keyboard focus. They are implicit parameters that Compose passes down the tree so no function has
to take them. `MainActivity.App` uses `LocalContext.current as MainActivity` to reach `share`.

### Gestures and animation

- **Taps**: `Modifier.clickable { ... }`.
- **Drags and long presses**: `Modifier.pointerInput(keys) { ... }` runs a coroutine that reads
  touch events. `detectDragGesturesAfterLongPress` (reorder the stack, `ui/MainScreen.kt`,
  `VisualStack`) and `detectHorizontalDragGestures` (swipe to remove) are prebuilt detectors;
  `awaitEachGesture` with `awaitFirstDown` and `waitForUpOrCancellation` is the low-level API the
  life counter uses to tell a tap from a hold (`ui/LifeScreen.kt`, `HalfButton`).
- **Animation of a value**: `animateDpAsState(target)` gives a value that glides to the target
  when it changes (the stack cards sliding into place). `Animatable(0f)` is a number you can set
  at once (`snapTo`) or animate (`animateTo`), from a coroutine; the swipe offset and the table's
  clock are Animatables.
- **Drawing**: `Canvas { ... }` gives a drawing scope (`drawLine`, `drawRect`) in pixels; the
  table's particles and the "slash" across a countered card are drawn there.

### Experimental APIs

A few Compose and Material 3 classes are marked experimental (`ModalBottomSheet`, `FlowRow`). A
function that uses one carries `@OptIn(ExperimentalMaterial3Api::class)` or
`@OptIn(ExperimentalLayoutApi::class)`: an acknowledgement that the API may still change.

## 4. The view model

If `remember` is lost on rotation, where does the app's real state live? In a **ViewModel**:
a class that Android keeps alive while the activity is destroyed and recreated, and drops when
the activity is finished for good. `AppViewModel` (`AppViewModel.kt`) is the only one. The activity
gets it with one line:

```kotlin
private val vm: AppViewModel by viewModels()      // MainActivity.kt: same instance after a rotation
```

and passes it to every screen as a parameter. The view model:

1. **Holds the state** the screens show, as `mutableStateOf` fields:

   ```kotlin
   var situation by mutableStateOf(Situation())      // AppViewModel.kt:89  what the user is building
       private set
   var resolution by mutableStateOf<Resolution?>(null)   // :92  the run being stepped through
       private set
   ```

   `private set` means only the view model writes the field; screens read it and call a function
   (`vm.setController(...)`, `vm.resolveNext()`) to change it. Because the fields are Compose
   state, any composable that reads `vm.situation` redraws when it changes.

2. **Holds every action**: about seventy small functions (`setX`, `toggleTapped`, `remove`,
   `lifeAdjust`, ...). Each edit of the stack goes through `edit(...)` (`AppViewModel.kt:307`),
   which ends a resolution in progress, drops the Undo offer, builds the new `Situation` with
   `copy`, stores it and saves it.

3. **Starts and finishes background work**, with coroutines (next section).

4. **Saves the state** to files in the app's private folder: the situation to `current.json`
   (`persist`, line 334), the life counter to `life.json` (`persistLife`, line 686); both are
   restored in the `init { ... }` block (line 186) when the app starts. Small settings (animation
   speed, card images on or off) go through `SharedPreferences`, Android's key-value store
   (a private XML file). Saved stacks are one JSON file each in `files/saved/`.

The state itself is **immutable**: `Situation`, `StackItem`, `LifeGame`, `Resolution` are data
classes, and an edit builds a new one with `copy`. Replacing the object is what triggers the
redraw; nothing is changed in place. It also makes Undo trivial: `UndoOffer` just keeps the old
`Situation` (`AppViewModel.kt:64`).

The model classes in `model/` know nothing about Android or Compose; they are plain Kotlin and
tested on the JVM (chapter 05). The view model is the thin layer that connects them to the screen.

## 5. Coroutines and dispatchers

A phone has one **main thread** (also called the UI thread) that draws the screen and handles
touches. If it is busy for more than a few hundredths of a second, the screen stutters; busy for
five seconds and Android offers to kill the app ("not responding"). So reading files, loading the
card database and running the rules engine must happen elsewhere, and the result must come back to
the main thread, because state that the screen shows must be changed there.

Kotlin's answer is **coroutines**: functions that can *suspend* (pause without blocking their
thread) and resume later, so asynchronous code reads like ordinary sequential code.

- `suspend fun f()` can pause. It can only be called from another suspend function or a coroutine.
  `AppViewModel.waitForEngine` (line 249) is a loop that `delay(100)`s until the engine is ready;
  `delay` pauses the coroutine, not the thread.
- `launch { ... }` starts a new coroutine inside a **scope**. `viewModelScope` belongs to the view
  model: its coroutines are cancelled automatically when the view model dies, and they start on
  the main thread.
- A **dispatcher** says which thread(s) run a coroutine. `Dispatchers.Main` is the UI thread,
  `Dispatchers.IO` a pool for files and network, `Dispatchers.Default` a pool for computation.
  `EngineHost.dispatcher` is the app's own: the single engine thread (next section).
- `withContext(dispatcher) { ... }` runs a block on another dispatcher and returns its result,
  suspending the caller meanwhile. This is the workhorse:

```kotlin
// AppViewModel.kt: the life counter from last time
viewModelScope.launch(safe) {                    // starts on the main thread
    val text = withContext(Dispatchers.IO) {     // hop to an IO thread to read the file
        lifeFile.takeIf { it.isFile }?.readText()
    }                                            // back on the main thread, with the text
    if (text != null) life = LifeGame.fromJson(text)   // so changing state here is safe
}
```

### The pattern for engine calls

Every engine call in the app has the same shape, `AppViewModel.engineCall` (line 593):

```kotlin
private fun <T> engineCall(compute: () -> T, then: (T) -> Unit) {
    busy = true
    viewModelScope.launch(safe) {
        try {
            waitForEngine()
            val v = withContext(EngineHost.dispatcher) { compute() }   // on the engine thread
            then(v)                                                    // back on the main thread
        } catch (e: Exception) { ... message = "Engine error: ..." }
        finally { busy = false }
    }
}
```

`compute` runs on the engine thread (slow, may take seconds in a debug build), `then` runs on the
main thread and changes state; the screen was never blocked. `<T>` is a generic: `compute`
produces some `T` and `then` consumes it.

### Not crashing

A coroutine that throws and is not caught kills the app. `AppViewModel.safe` (line 152) is a
`CoroutineExceptionHandler` passed to `launch(safe)`: it logs the error and shows "Something went
wrong: ..." as a message. `CLAUDE.md` calls this out: nothing started in the view model may crash
the app.

### Debouncing the search

`AppViewModel.onQuery` (line 268) shows how cancellation helps: every keystroke cancels the
previous search coroutine (`searchJob?.cancel()`), starts a new one that first waits 250 ms
(`delay(250)`), then asks the engine thread. If the user keeps typing, earlier searches never get
to run. Before it stores results it checks `query == q`, in case a slow search finished after the
text changed.

## 6. The engine thread: `engine/EngineHost.kt`

Forge is built for desktop. Two facts about it shape the app:

- **It is not thread safe.** Its card database and rules data are static objects. Two engine calls
  at once would corrupt each other.
- **It recurses deeply**, so a normal thread stack (about 1 MB) can overflow.

`EngineHost` is an `object` (a singleton) that solves both:

```kotlin
val dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
    Thread(null, { android.os.Process.setThreadPriority(THREAD_PRIORITY_BACKGROUND); r.run() },
           "forge-engine", 64L * 1024 * 1024).apply { isDaemon = true }
}.asCoroutineDispatcher()
```

- **One thread**, named `forge-engine`, made by `Executors.newSingleThreadExecutor`. Everything that
  touches Forge runs there, one call at a time, in order: `start`, `search`, `info`, `run`, and
  the photo import's name matching (`onEngineThread`).
- **A 64 MB stack** (the third argument of the `Thread` constructor) for Forge's recursion.
- **Background priority**, so loading the card database or resolving never starves the screen or
  the rest of the phone (on a slow emulator it showed as "Process system isn't responding").
- A *daemon* thread, which does not keep the app's process alive on exit.
- `asCoroutineDispatcher()` turns the executor into a dispatcher, so
  `withContext(EngineHost.dispatcher) { ... }` means "run this on the engine thread".

`EngineHost.start` (`engine/EngineHost.kt:42`) runs once at app start, in the background:

1. Unpack `assets/forge-res.zip` (the card scripts and data, built into the APK by Gradle) into
   the app's files folder. A marker file named after the install time (`lastUpdateTime`) makes
   this happen once per installed build.
2. Call `ForgeBootstrap.initialize(...)`: set up Forge's data without a GUI and load the card
   database (about six seconds on the emulator in a release build; see chapter 02 section 12).
3. Run a throwaway search so the search index is built now and not on the first keystroke.

It reports progress through a `State`: `Loading(what)`, `Ready(loadMs)` or `Failed(error)`. The
view model keeps it in `vm.engine`; `EngineBanner` (`ui/MainScreen.kt`) shows a banner while it
loads, and `engineCall` waits for it with `waitForEngine`.

**Two ways to call the engine, and when to use which.**

| Call | Use |
|---|---|
| `EngineHost.search(...)`, `info(...)`, `run(...)`, `onEngineThread { ... }` | `suspend` functions: call them from a coroutine; they switch to the engine thread by themselves. |
| `EngineHost.runBlockingOnEngineThread(scenario)` | A plain function that calls `Resolver.run` *directly*, on whatever thread calls it. It is what `model/Resolution` (plain Kotlin, no coroutines) is given as its `Engine`, and it is only ever called from code that is already on the engine thread, inside `engineCall`'s `compute`. Never call it from the main thread. |

That `Engine` is a function type, `(JsonObject) -> JsonObject` (`model/Resolution.kt`). The tests
pass `{ Resolver.run(it) }` instead, which is how the model is tested without any Android or
threads.

## 7. Where the data lives

| What | Where | Written by |
|---|---|---|
| The situation being edited | `files/current.json` (the scenario JSON) | `persist()` after every edit |
| Life counter | `files/life.json` (`stack-life/1`) | `persistLife()` |
| Saved stacks | `files/saved/*.json` | `save(name)` |
| Settings (animation speed, images on/off) | `SharedPreferences` file `settings` | `nextAnimationSpeed`, `CardImages.setEnabled` |
| Card images | `cache/scryfall/*.jpg` (Android may clear a cache folder when space is short) | `CardImages` |
| Forge's card scripts | `files/forge-res/` | `EngineHost.unpackResources`, once per installed build |
| A photo being imported | `cache/photos/capture-*.jpg` | `PhotoBitmaps.newCaptureFile` |

All of these are in the app's private storage: no other app can read them, and uninstalling the
app deletes them. (That is why an update with a different signing key, which requires an
uninstall, loses the saved stacks: `docs/testing-on-phone.md`.)

## 8. Reading the Compose code: a checklist

When you open a UI file and want to know what it does:

1. Find the `@Composable` functions; the one named after the screen is the entry. Its parameters
   tell you what it reads (`vm`) and what it reports (lambdas such as `onClose`).
2. Look at which `vm.` fields it reads: those are what make it redraw.
3. Look at which `vm.` functions its `onClick`/`onChange` lambdas call: those are what it can do.
4. Read the modifier chains left to right.
5. For anything surprising (`remember`, `LaunchedEffect`, `pointerInput`, `graphicsLayer`), come
   back to this chapter. Every file in `ui/` also starts with a header that says what it is for,
   and the primer at the top of `ui/CardViews.kt` repeats the basics.

Keep in mind: the screens never decide a Magic rule. They show what the engine reported
(`model/RunResult`) and send what the user chose (`model/ScenarioJson`). Chapter 05 shows how.
