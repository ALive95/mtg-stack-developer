# 06. The newer features

Four features were added on 14 November 2026, after the structure of chapter 05 was in place:

1. the **life counter**, the app's home screen (two to six players), linked to the stack resolver;
2. the **table animation**: a resolution plays as an animation instead of a list;
3. **swipe to remove** a card from the stack, with Undo;
4. the **photo import**: cards found in a photo of the table. This one is a prototype that is still
   being tuned; this chapter describes it as built, and the details will change.

Read chapters 04 and 05 first. Paths are relative to `android/app/src/main/java/stackresolver/app/`
unless stated otherwise; `file:line` pointers are from the time of writing (search for the name if a
line is off). As everywhere in the app, none of these features decides a Magic rule: the life
counter is bookkeeping, the animation draws what the engine reported, the photo import compares
text with card names.

## 1. The life counter

### What the user sees

The app opens on the life counter (`Screen.LIFE`, the default of `AppViewModel.screen`). One
coloured panel per player (2 to 6), each turned to face its player around a phone lying flat on
the table. Tap the upper half of a panel for +1, the lower half for -1; hold for steps of 10. A
change shows as a running total next to the life ("-3") and goes into the history two seconds
after the last tap, so five quick taps are one history line "-5". The hub in the middle has a menu
(new game, players and starting life, dice and coin, history) and a **Stack** button that opens the
stack resolver with two of the players as A and B. The screen stays on while the counter is shown.

### The model: `model/LifeGame.kt`

Plain Kotlin, no Android, tested in `LifeGameTest`. All immutable data classes:

| Class | Holds |
|---|---|
| `LifePlayer(name, life, color)` | one player; `color` indexes the UI palette |
| `LifeEvent(seat, delta, lifeAfter)` | one line of the history |
| `Seat(row, col, colSpan, quarterTurns)` | where one player's panel sits and how it is turned |
| `SeatLayout(rows, cols, seats)` | the grid for a number of players |
| `StackLink(a, b)` | which two seats play the resolver's players A and B |
| `LifeGame(players, startingLife, history, pending, link)` | the whole counter |

`LifeGame` methods (each returns a new game): `adjust(seat, delta)` changes the life now and adds
to `pending[seat]`, the running total; `commit(seat)` moves that total into `history` (capped at 500
entries) and `commitAll()` does it for every seat; `newGame()`, `setup(count, startingLife)` (keeps
names and colours, drops the link if its seats no longer exist), `rename`, `linkOrDefault()`,
`lifeFor(link)`, `applyStack(link, deltas)`, and `toJson()`/`fromJson` (format `stack-life/1`, saved as
`files/life.json`). Life is clamped to -999..9999.

### Seat layout and rotation

`LifeGame.seatLayout(n)` (`model/LifeGame.kt:203`) returns the grid. Rows count from the top, `col`
from the left, and the order of the seats is clockwise around the table seen from above, the
bottom seat first. `quarterTurns` is how far the panel is turned clockwise so its player reads it
upright: 0 for a player at the bottom edge, 2 (upside down) for the top edge, 1 for a player on
the left, 3 on the right.

```
 2 players   3 players    4 players    5 players    6 players
 +-------+   +-----+-----+  +-----+-----+  +-----+-----+  +-----+-----+
 |  P2   |   | P2  | P3  |  | P2  | P3  |  | P3  | P4  |  | P3  | P4  |
 | (180) |   | 90  | 270 |  | 90  | 270 |  | 90  | 270 |  | 90  | 270 |
 +-------+   +-----+-----+  +-----+-----+  +-----+-----+  +-----+-----+
 |  P1   |   |    P1     |  | P1  | P4  |  | P2  | P5  |  | P2  | P5  |
 |  (0)  |   |    (0)    |  | 90  | 270 |  | 90  | 270 |  | 90  | 270 |
 +-------+   +-----------+  +-----+-----+  +-----+-----+  +-----+-----+
                                           |    P1     |  | P1  | P6  |
                                           |    (0)    |  | 90  | 270 |
                                           +-----------+  +-----+-----+
```

Player numbers are the seat index plus one, and the number under each name is its
`quarterTurns` times 90 degrees. The rules in the code are: for two players, bottom then top. Otherwise an odd count has one panel across the bottom
(`Seat(rows-1, 0, 2, 0)`, spanning both columns) followed by the left column from bottom to top
(`quarterTurns = 1`) and the right column from top to bottom (`quarterTurns = 3`); an even count has
only the two columns. `LifeGameTest` checks that every layout covers its grid once per cell, and
the shape for 2 and 5 players.

Drawing it is `ui/LifeScreen.kt`:

- `SeatGrid` (`:155`) makes a `Column` of `Row`s, one row per grid row, and gives each panel
  `Modifier.weight(colSpan)`, so a seat spanning two columns is twice as wide.
- `Panel` (`:171`) clips and colours one panel and puts a `PanelFace` inside a box turned by
  `Modifier.rotateQuarterTurns(place.quarterTurns)`.
- **`rotateQuarterTurns`** is a custom layout modifier. For a quarter or three-quarter turn the
  content is *measured with width and height swapped* (a tall cell holds a wide panel turned on its
  side), the box then reports the swapped size, and the content is drawn rotated about its centre
  with `placeWithLayer { rotationZ = 90f * q }`. Rotating with a graphics layer also rotates touch
  input, so the tap areas turn with the panel.
- `PanelFace` draws the name (top left, because the hub covers the top centre), the faint + and -
  marks, and the life number, sized from the panel (45% of its height, at most a third of its
  width). The running total is placed beside the number with a small `layout { }` modifier that
  measures it but reports zero size, so it does not push the number.
- The hub (`Hub`, `:293`) sits on the border between the two middle rows (`(rows + 1) / 2`), so it
  never covers a life number.

### Taps, holds and the two-second commit

`HalfButton` (`ui/LifeScreen.kt:234`) uses the low-level touch API: `awaitEachGesture` loops once
per finger-down-to-up; `awaitFirstDown` suspends until a finger lands; a `launch` starts a timer
that, after 500 ms, calls `onDelta(10 * sign)` every 450 ms; `waitForUpOrCancellation` suspends until
the finger lifts, then the timer is cancelled and, if it never fired, the gesture counts as one tap
(`onDelta(sign)`). A hold therefore does not also count as a tap.

The tap becomes a state change like this:

1. `HalfButton` calls `onDelta` which is `vm.lifeAdjust(seat, delta)` (`AppViewModel.kt:624`):
   `life = life.adjust(seat, delta)`.
2. `vm.life` is Compose state, so `LifeScreen` recomposes: the number and the running total show.
3. `Panel` has `LaunchedEffect(pending)` (`ui/LifeScreen.kt:175`): when `pending` changes, the
   coroutine restarts, waits 2000 ms (`COMMIT_AFTER_MS`) and calls `vm.lifeCommit(seat)`. Another
   tap within the two seconds changes `pending`, which cancels and restarts the wait.
4. `lifeCommit` (`:629`) does `life = life.commit(seat)` and `persistLife()`, which writes
   `life.json` on the IO thread (`:686`).

### The link with the stack resolver

The engine resolves a stack between two players, A and B; the counter has up to six. The mapping is
a `StackLink(a, b)`: seat numbers. It is saved with the game.

- **Opening the stack.** The hub's Stack button: with two players the link is `StackLink(0, 1)`
  at once; with more, `WhoDialog` asks who is A (usually whose turn it is) and who is B. Then
  `vm.openStack(link)` (`AppViewModel.kt:657`) commits any running totals, stores the link, and
  copies the two seats' life into the situation (`life.lifeFor(link)`), only if it differs, because
  changing the situation ends a resolution that is being looked at. Then `screen = Screen.MAIN`. Back from
  the resolver returns to the counter.
- **Names.** `vm.tableNames()` gives the table animation the linked players' names instead of
  "Player A"/"Player B".
- **Writing results back.** When a resolution is finished and changed life totals,
  `vm.canApplyToLife` is true (`resolution.done`, a link exists, this resolution was not applied
  yet, a non-zero change) and the summary sheet shows **Apply to life counter**. `vm.applyToLife()`
  calls `life.applyStack(link, deltas)`, which adds each player's *change* (`Resolution.lifeDelta`)
  to the linked seat and commits it as one history line, and shows the counter. **Deltas, not
  totals**, so a life change made on the counter while the stack was open is not lost. The
  resolution is remembered (`lifeAppliedTo`) so Apply works once per run.

### Tests and where to look

`LifeGameTest` (quick changes become one history line, cancelling changes leave none, new game,
setup keeps names, layouts, JSON round trip, a link to a missing seat is dropped, applying a stack
result). On a device: `scripts/device.sh ui` lists each panel by its `contentDescription` (for
example "Player 1, 20 life"), and `tap` on the half-buttons' descriptions ("Player 1: gain 1 life").

## 2. The table animation

### What the user sees

While resolving, the main screen shows a **table**: player B's seat at the top, A's at the bottom,
the stack in the middle. Each step the engine reported is played as short animations: the
resolving card glows and flies to its graveyard (or to the battlefield, if it is a permanent
spell); a countered spell is slashed and flies away; a dying creature shakes and explodes; an
exiled card dissolves; a bounced card slides off; a token pops in; life totals count; damage that
does not kill flashes; counters pulse. **Skip** jumps to the end of the steps shown, **Speed**
cycles normal, fast and off (saved in `SharedPreferences`; "off" goes back to the old list view).

### Two halves: *what* happens and *how it looks*

The split is deliberate, and it keeps the rules out of the drawing code:

- `model/StepAnimation.kt` (plain Kotlin, tested on the JVM) turns one step of the engine's
  result into a list of **effects**. Nothing is guessed about rules: every effect is read from what
  the engine reported (`changes.moved`, `changes.created`, `changes.life`, the board before and
  after). The only guess is cosmetic: a card that left the battlefield for a graveyard "explodes"
  if it had power and toughness on the board before (a creature), else it "shatters".
- `ui/table/TableView.kt` draws those effects.

### Effects and beats: `model/StepAnimation.kt`

An **effect** (`sealed interface Effect`, `:24`) is one visual thing:

| Effect | Meaning |
|---|---|
| `Resolve(name, source, kind, controller, countered, to)` | the object that resolved; `to` is where its card went (graveyard, battlefield, exile), or `null` for an ability or trigger (it just fades); `countered` = it fizzled |
| `Countered(name, stackIndex, to)` | another stack object was countered |
| `Dies`, `Destroyed`, `Exiled`, `Bounced` | a permanent left the battlefield for a graveyard (creature, other permanent), exile, or hand/library |
| `Enters(id, name, player, token)` | a permanent or token appeared |
| `Life(player, delta)`, `Damaged(id, player, amount)`, `Counters(id, player, delta)` | numbers that changed |

A **beat** is a group of effects that play together, and the beats of a step play one after the
other (`StepAnimation.beats: List<List<Effect>>`):

1. the resolving object (glow, or slash and shake);
2. what it did to things that were already there (countered objects, permanents leaving, damage,
   counters, life);
3. what appeared (tokens, entering permanents), so a token made by a death trigger never shows
   before the death.

Empty beats are dropped. `StepAnimation.of(step, before, stackBefore)` (`:82`) builds it from one
`Step`, the board and the stack just before it; `StepAnimation.of(result, index)` (`:172`) finds
those two from the step before. `entering` lists permanents that are on the board after the step
but not before: the table keeps an invisible place for them while the step plays, so they pop in
where they will stay. `ZoneRef.parse("B's graveyard")` splits the engine's zone names into player
and zone. `StepAnimationTest` checks the effects on golden scenarios (a countered spell, a fizzle
and a bounce, a death trigger with its token, a stolen creature dying in its owner's graveyard)
and on small stacks.

### Drawing: `ui/table/TableView.kt`

Five ideas:

**1. The clock.** A `LaunchedEffect(r.result, r.shown, vm.animationSpeed)` (in `TableView`, `:139`)
is the timeline. `vm.tableShown` counts how many steps the table has played; the effect loops
`while (vm.tableShown < r.shown)`. For each step it builds the `StepAnimation` and, for each beat,
runs an `Animatable` from 0 to 1 over `BEAT_MS[beat] * speed.factor` milliseconds (1100, 1000 and
700 ms at normal speed). On every frame it publishes `playing = Playing(index, anim, beat, value)`.
Replacing `playing` is what redraws the table. Pressing Resolve again changes `r.shown`, which
restarts the effect, which catches up. "Resolve all" therefore plays the steps one after another;
Skip just sets `vm.tableShown = r.shown`.

**2. Progress per effect.** `Playing.progressOf(effect)` (`:102`) says 1 for effects in finished
beats, 0 for beats not started, and the beat's progress for the current one. Each drawing
function asks it for the effects that concern it.

**3. What is on the table while a step plays.** The board and stack from *before* the step
(`boardBefore`, `stackBefore`), so a dying creature is still there to explode; between steps, the
current ones. Seats (`Seat`, `:201`) show name, life (`LifeNumber`, counting towards its new value),
graveyard and exile piles (`Pile`; `pileCount` adds what has already arrived in finished beats) and
the permanents (`PermanentView`, `:282`).

**4. Positions.** To fly a card from the stack to a graveyard, the animation needs to know where
each place is on screen. Each element registers itself: `register(key)` (`:170`) returns a
`Modifier.onGloballyPositioned { ... }` that stores the element's rectangle in a state map,
`places`, under a key: `"perm:<id>"`, `"gy:A"`, `"exile:B"`, `"life:A"`, `"stack:0"`, `"edge:B"`.
The rectangles are relative to the table's own top-left corner.

**5. The overlay.** `Overlay` (`:491`) is drawn over the whole table, and for each effect in
progress draws the moving part in table coordinates, from `places`: `Flyer` (a small copy of the
card moving from its place to the target, with an ease in-out curve), `Ghost` (a dark card sliding
from a dead permanent into the graveyard), `Particles` (an explosion, or light motes for exile; a
`Random` with a fixed seed so the pattern is stable from frame to frame), `FloatingText` ("-3"
rising and fading). The permanent itself reacts in `PermanentView`: it computes an alpha, scale,
sideways shake, offset and red flash from the effects that concern it, and applies them with
`graphicsLayer`.

`MainScreen` shows `TableView` only when `vm.view == MainView.TABLE`, which `step` sets after the
first Resolve unless animations are off. The Header's view button cycles Table, Stack, Board.

## 3. Swipe to remove, with Undo

On the stack view, a card can be dragged sideways off the screen. `VisualStack`
(`ui/MainScreen.kt:367`) gives every card a second `pointerInput` (`:434`) with
`detectHorizontalDragGestures`, active only while editing (`onSwipeAway != null`):

- during the drag, an `Animatable` `swipeX` follows the finger (`snapTo`), and the card fades with
  the distance (the alpha is computed in the `graphicsLayer` block, at draw time);
- on release, past 35% of the card's width it animates off the screen on that side (`animateTo`,
  160 ms) and then calls `onSwipeAway(topIndex)`; otherwise it springs back;
- a horizontal drag starts only after the finger moves sideways past the touch slop, so vertical
  scrolling and the long-press drag (which needs the finger to stay still first) keep working.

`onSwipeAway` is `vm.remove(uid)` (`AppViewModel.kt:408`): it keeps the situation as it was
(`val before = situation`), removes the item with `edit { it.remove(uid) }` (which also clears every
target that pointed at it), and sets `undo = UndoOffer("Removed <card>", before)` (the offer must be
set *after* `edit`, because `edit` clears any earlier offer). The same function is used by the
item sheet's "Remove from stack" button.

`UndoBar` (`ui/MainScreen.kt:750`) shows "Removed Lightning Bolt · **Undo**" above the bottom bar,
with a `LaunchedEffect(offer.id)` that waits 6 seconds and calls `vm.dropUndo(offer)`. Tapping
Undo calls `vm.undoRemove()`, which does `edit { u.before }`: it puts the **whole earlier
situation** back, which also restores the targets that pointed at the removed item. Any other
edit drops the offer (inside `edit`), so Undo can never throw away later edits. The offer's `id`
(`System.nanoTime()`) makes a second removal restart the timer; a card that comes back by Undo
starts at offset zero because the swipe offset is `remember`ed inside `key(item.key)`.

## 4. The photo import (prototype, still being tuned)

> Status: it works on the emulator with a synthetic photo and the pipeline has been tried on a few
> real ones; the settings below (thresholds, which crops are re-read) are being adjusted from
> test photos, and a better text reader may replace ML Kit. Treat the numbers as provisional; the
> structure is what to learn. The research is in `docs/research/` and the plan in
> `docs/workplan-2026-11-14.md`, item 5.

### What the user sees

On the Board view, each player's section has a **From a photo** button. It opens a full-screen
dialog: take a photo with the camera, or pick one; wait while it is read; then **review**: the photo
with a box around every title that was read, and one row per card found, with a checkbox,
alternative names when unsure, a "tapped" toggle and a choice of whose battlefield. **Add N
permanents** puts the ticked permanents on that player's battlefield in one edit; ticked instants
and sorceries go on the stack as their spell instead. Nothing touches the situation until the user
presses Add.

### The pipeline

```
 camera / picker --> decode (bounded, rotated) --> OCR, whole photo --> which lines name a card?
                                                        |                     |
                                                        |   no, and sideways or upside down
                                                        |                     v
                                                        |      crop, turn, OCR again (small crops)
                                                        v                     |
                                              all text lines (photo coordinates) <--+
                                                        |
                                              matching and grouping (engine thread)
                                                        |
                                              review sheet --> Add --> vm.addBoardCards / vm.add
```

**1. Capture** (`photo/PhotoBitmaps.kt`, `ui/PhotoImport.kt`). *Take a photo* starts the system
camera app with `ActivityResultContracts.TakePicture`, giving it the address of an empty file in
this app's cache folder (`PhotoBitmaps.newCaptureFile`, made shareable with a `FileProvider`
declared in the manifest, `res/xml/file_paths.xml`). Because the camera app writes into *our*
file, the app needs **no camera permission**. *Pick a photo* uses `PickVisualMedia`, which hands
back a `content://` address with no storage permission either. The capture file's path is kept in
`rememberSaveable`, so the flow survives the system recreating the app while the camera is in front.

**2. Decode** (`PhotoBitmaps.decode`). A phone photo is 12 megapixels or more (about 48 MB as a
bitmap). The long side is capped at 2400 pixels: a first pass reads only the size, `inSampleSize`
shrinks by powers of two while decoding, and the exact size follows. The EXIF orientation tag
(phones store portrait photos as sideways pixels plus a tag) is applied once, here.

**3. OCR, behind an interface** (`photo/TextReader.kt`). `TextReader.read(bitmap)` returns the text
lines found, each as an `OcrLine`: the text and the polygon around it in the photo's pixels. The
corner order of the polygon is the text's own reading order, which is what lets the code derive the
text direction (`OcrLine.angle`: 0 reads left to right, 90 downwards, 180 upside down). The only
implementation today is `MlKitTextReader`, Google's on-device recogniser with the model bundled in
the APK (works offline from the first launch). Its listener-based API is turned into a `suspend`
function with `suspendCancellableCoroutine`. The interface exists so that a different engine
(Tesseract, which is open source, in case ML Kit's closed-source licence is a problem for a GPL
release; see the "Questions" section of the workplan) can replace it without touching anything
else.

**4. Scan, in two stages** (`photo/PhotoScanner.kt`, `PhotoScanner.scan`). Stage 1 reads the whole
photo once. ML Kit reads vertical text by itself (a tapped card's title) but often from the wrong
end: "Counterspell" reading downwards comes back as upside-down gibberish. So, stage 2: the lines
that name no card (checked with `TitleLookup`, which asks the card name index on the engine thread)
and that look sideways or upside down (`PhotoCards.cropRequests`) are cut out of the
full-resolution photo as small crops (`PhotoCards.cropRect`), turned both ways (or half a turn) and
read again; a reading that lies on the original line's spot (`isSameSpot`) and names a card
replaces the gibberish, keeping the original line's box. Small crops are fast, so this costs little.
The log (`scripts/device.sh log`, tag `StackResolver`) prints every OCR line with its box and
angle, and the timing of each stage.

**5. Matching** (`model/PhotoCards.kt`, `PhotoCards.recognise`; and `CardCatalog.matchTitle` in
`resolver-core`). `recognise` runs on the engine thread, because the card name index belongs to
it. For every line:

- `CardCatalog.matchTitle(text, exactOnly)` compares the text with card names, best first. It is
  text only, with no Magic rule: the text and the names are normalised (case, accents,
  punctuation); an exact full-title match wins; otherwise names within about one edit per six
  characters qualify (short names must match exactly, because one edit turns one short card name
  into another); a mana cost glued on the end by the reader ("Lightning Bolt R") is stripped; lines
  that look like a type line ("Legendary Creature - Elf") or like rules text (many words) are
  dropped; a face name ("Stomp") gives its whole card (Bonecrusher Giant). Each match carries its
  edit `distance`, whether it is `exact`, and a `gap` to the next different card.
  `CardCatalog.mayBeTitle` is a cheap shape test used to skip lines before asking.
- A line that matches nothing may hold two titles side by side (`splitLine`): exact titles inside
  it, accepted only if they make up nearly the whole line.
- **Grouping into physical cards.** A title read twice (overlapping boxes) is one card; two
  copies of a card far apart are two; the two faces of a split or adventure card close together
  are one (`pairFaces`). A title with several unmatched text lines right above it (the card's rules
  text happening to contain a card name, like "Sacrifice a Forest") is demoted to unsure, and a
  quote of a card that also has a real title elsewhere is left out.
- **Confidence** (`Confidence`, `PhotoCards.confidenceOf`): HIGH ("sure": exact match with no tie),
  MEDIUM ("likely": one typo, no competitor), LOW ("unsure"). HIGH and MEDIUM rows are ticked by
  default; LOW rows are not, and show their alternatives.
- A title that reads sideways sets `sideways` on the `RecognisedCard`: a hint that the card may be
  tapped, shown but never applied on its own.

The result is a list of `RecognisedCard` in reading order (rows of about three title heights, left
to right). `MemoMatcher` caches each distinct question, so two Forests cost one search.
`PhotoCardsTest` checks all of this on the JVM against the real card list.

**6. Review** (`ui/PhotoImport.kt`). The flow is a state machine, `Stage`: `Choose`, `Working(message)`,
`Review(bitmap, cards, permanent)` or `Failed(message)`. In the review, a `ReviewItem` holds the
user's choices per row (which name, ticked, tapped). A row is ticked at the start only when the
name is sure *and* the card can be on the battlefield (`CardCatalog.isPermanent`): a Lightning Bolt
in a photo is probably on the table as a spell that was cast, so it starts unticked and, if
ticked, goes on the stack. `PhotoWithBoxes` draws the polygons over the photo (green when ticked,
amber when not, thick for the selected row). **Add** calls `vm.addBoardCards(names, player, tapped)`
(`AppViewModel.kt`: one `edit`, so one save; each card gets its own board id, so two Forests stay
two permanents) and, for instants and sorceries, `vm.add(info, option)` for
each in reading order.

### Where the work happens

| Step | Thread |
|---|---|
| decode, cropping | IO / Default dispatchers |
| ML Kit | its own threads; the `suspend` wrapper resumes the coroutine |
| name lookup and `recognise` | the engine thread, through `EngineHost.onEngineThread { ... }` |
| review UI, adding to the situation | the main thread |

### Tuning it: how to look

The log lines "ocr full ...", "ocr crop ..." and "photo card: ..." show what the reader saw and
what became of it. To try a photo on the emulator without a camera, push it and use "Pick a
photo": `adb push photo.jpg /sdcard/Pictures/` (in Git Bash prefix the command with
`MSYS_NO_PATHCONV=1`, as `scripts/device.sh` does). Changing a threshold means changing `PhotoCards` and its test (a
plain JVM test), then `scripts/device.sh install` and trying the photo again.
