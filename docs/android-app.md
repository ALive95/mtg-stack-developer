# The Android app (Phase 5)

The app opens on a **life counter**; the **stack resolver** is one tap away. The resolver is a stack: you search a card, put its spell or one of its abilities on the stack, fix
targets and choices, and resolve one step at a time. Every ruling comes from the Forge engine
running on the phone (`resolver-core`); the app only builds the scenario and shows the result.
The layout follows the "Stack Resolver screens" design canvas.

## Using it

**Life counter (home screen).** One coloured panel per player (2–6), for a phone lying flat in the
middle of the table: with 2 players the top panel is upside down, facing the opponent; with 3–6 the
panels are in two columns turned toward the players on the left and on the right, plus one panel
across the bottom for an odd number. Tap the upper half of a panel for +1, the lower half for −1
(upper and lower as its player sees it); hold for steps of 10. A running total ("−3") shows next to
the life for 2 s, then goes into the history as one line. The hub in the middle: **⋮** (new game,
players and starting life 20/30/40/custom with names, dice and coin, history) and **Stack**, which
opens the resolver. With two players they are A (bottom) and B (top); with more, the app asks "Who
is involved?" (player A, usually whose turn it is, and player B). Their life totals go into the
stack's situation, and the resolver's summary offers **Apply to life counter**, which adds the
stack's life changes to those two panels. The screen stays on while the counter is shown; Back from
the resolver returns to it. Everything is saved (`life.json`).

**Main screen (the resolver).** The header shows both players' life (and the change while resolving), a
**Board/Stack** toggle and the menu. Below it, the stack as overlapping cards: the bottom object
at the top of the screen, the top object (it resolves next, outlined label "Resolves next") fully
visible just above the search bar. Long-press a card and drag it up or down to reorder. Swipe a
card sideways to remove it: "Removed Lightning Bolt · Undo" stays for 6 s, and Undo brings back the
card and the targets that pointed at it (Remove in the item sheet offers Undo too). Tap a card to open
its sheet.

**Adding.** Type in the search bar. Each result shows everything from the card that can go on
the stack: the spell (or each face of a split, adventure or modal card, and alternative costs such
as flashback), each activated ability and each triggered ability. Mana abilities are shown but
disabled (they never use the stack); triggers that refer to what triggered them ("that spell's
controller") are disabled with the reason. Tapping an option puts it on top, with defaults:

| What | Default |
|---|---|
| controller | the opponent of whoever controls the object below (a stack usually goes back and forth); A on an empty stack. An ability or trigger of a card that is on the board belongs to that permanent's controller |
| an activated ability of a card on the board | activated from that permanent: its costs are paid now (tapping, sacrificing), so what that triggers happens too |
| a target on the stack (Counterspell, Stifle) | the topmost object below it that it can target, preferring the opponent's |
| "any target", "target player" | the opponent |
| "target creature/permanent" | an unspecified one (the engine adds a blank placeholder and lists the assumption) |
| modes | the first modes whose targets all have a default |
| X | 1 (the sheet opens to set it) |

The item sheet opens by itself when something must still be chosen (X, modes, a target with no
default). The card shows an orange label while a target is missing.

**Item sheet.** Controller (A/B), "Already cast" or "Cast now" (cast for real: the board's
permanents see it being cast, so Young Pyromancer and similar triggers go on the stack above it),
for an ability of a card on the board "Activated from" that permanent or from outside the game,
modes, X, kicker, targets per targeting part (players, permanents on the board, cards in a graveyard
or exile, objects below it on the stack, "Does not matter"), and, when the engine asks for it, the paid object the effect uses
(Fling's sacrificed creature). Remove from stack, move to the top.

**Board view.** Optional. **From a photo** (next to "+ Add a permanent"): take a picture of the
battlefield or pick one; the card titles are read on the phone and matched against the card list,
and a review screen shows the photo with boxes around what was read and one row per card (sure
ones ticked, unsure ones with alternatives, instants and sorceries unticked: ticked, they go on
the stack). **Add** puts the ticked permanents on the chosen player's battlefield. See "Photo import"
below.

**Board view details.** Per player: life, permanents (tap one to set tapped, +1/+1 and −1/−1
counters, damage, loyalty, controller, or remove it), "+ Add a permanent" (the search bar then adds
to that player's battlefield), known cards in hand, graveyard and exile (only needed when something
looks at them: Deathrite Shaman's graveyard targets, a discard), and whose turn it is. Permanents
react while the stack resolves and can be targets.

**Resolving.** **Resolve** runs the engine and shows the first step; each press shows the next.
While resolving, the main area shows the **table**: player B's seat at the top, A's at the bottom
(name, life, graveyard and exile piles, permanents), the stack in the middle. Each step plays as an
animation (about 1–3 s): the resolving card glows and flies to its graveyard or battlefield (an
ability fades); a spell countered on resolution is slashed and shaken first; spells it counters fly
to their graveyard; creatures that die explode, other permanents shatter, exiled ones dissolve,
bounced ones slide off toward their player; tokens pop in; life totals count with a floating "−3";
damage flashes red. **Resolve all** plays the steps one after the other; **Skip** jumps to the end;
**Speed** cycles normal / fast / off. The header button cycles Table → Stack (the engine's stack as
full cards, with the step's changes on a card at the top) → Board.
A card at the top lists what the step did (life, tokens, cards moving, objects countered, new
triggers). **Resolve all** shows every step up to the next question. The stack on screen is the
engine's stack after the step, including triggers the engine added. The Board view shows the
engine's board after the step. **Edit stack** goes back to editing; when everything has resolved,
**Summary** shows the totals, assumptions, warnings, the engine's own decisions and the game log,
and **Again** starts over.

**Questions.** When the engine needs a decision (order of triggers, "you may", Mana Leak's
"pay {3}?", choose a card), a sheet asks it: yes/no, an ordering (up/down arrows), one option or
several. "Let the engine decide" shows what the AI would choose. "Change the previous answer" takes
the last answer back.

**Problems.** If the stack cannot be resolved as entered (a missing target, a sorcery's illegal
target, a cost the effect depends on), a sheet lists the engine's messages; tapping one opens the
item it is about.

**Menu.** Life counter, Resolve all, New stack, Examples (the golden scenarios), Saved stacks (save, open,
delete), Share as JSON (the `stack-scenario/1` file, Android share sheet), Import JSON (paste or
open a file; `.json` files can also be opened with the app), Report a wrong result (shares the
scenario, the answers and the steps), About (Fan Content Policy notice, licences, Scryfall
setting, engine check).

The current stack is saved automatically and comes back when the app is reopened.

## How it works

```
 Compose UI (ui/)  ──>  AppViewModel  ──>  model/ (plain Kotlin, tested on the JVM)
                           │                 Situation ── ScenarioJson ──> scenario JSON
                           │                 Resolution <── RunResult <── result JSON
                           ▼
                     EngineHost (one thread, 64 MB stack) ──> resolver-core: CardCatalog, Resolver
```

| File | What |
|---|---|
| `model/Model.kt` | `Situation` (stack top first, board, life, active player), `StackItem`, `BoardCard`; editing operations that keep targets legal (moving an item above its target clears that target) |
| `model/Editing.kt` | defaults for new items, targets, modes; which permanents and stack objects a target spec accepts |
| `model/ScenarioJson.kt` | `Situation` ⇄ `stack-scenario/1`. Items become `put` actions (`cast` for "Cast now", `activate` for an ability activated from the board), ids `s1`, `s2`, …, references `@s1`. Reading keeps whatever the editor cannot show as `raw`: such a scenario runs as written and its stack is shown, but it cannot be edited |
| `model/RunResult.kt` | the result JSON as Kotlin data |
| `model/LifeGame.kt` | the life counter: players, life, history, running totals, seat layout for 2–6 players, the link of two seats to players A and B, `life.json` |
| `model/StepAnimation.kt` | one step as animation beats: the resolving object, then what it did (countered, dies, destroyed, exiled, bounced, damage, counters, life), then what appeared (tokens, permanents) |
| `model/PhotoCards.kt` | photo import: OCR lines (text, box, angle) → one recognised card per physical title, with confidence and alternatives |
| `model/Resolution.kt` | step-by-step display of one run; answering a question appends to `choices` and runs again from the start (deterministic, milliseconds), so nothing is ever paused inside the engine |
| `engine/EngineHost.kt` | unpacks `forge-res.zip` on the first launch of a build, loads the card database in the background, runs every engine call on the engine thread |
| `images/CardImages.kt` | Scryfall images: one API request at a time, ≥120 ms apart, with a descriptive User-Agent; memory and disk cache; never altered; off switch in About |
| `ui/LifeScreen.kt` | the life counter screen (panels turned with a layout modifier, hold-to-repeat, hub, dialogs) |
| `ui/table/TableView.kt` | the animated table: seats, the stack in the middle, an overlay that draws flights, particles and floating numbers between positions recorded with `onGloballyPositioned` |
| `photo/`, `ui/PhotoImport.kt` | photo import: capture or pick, bounded decode with EXIF rotation, OCR behind the `TextReader` interface (ML Kit for now), review screen |
| `ui/` | `MainScreen` (header, visual stack, step card, search, bottom bar), `Sheets` (item, question, problems, summary, stack object), `BoardView`, `Screens` (examples, saved, about, engine check), `CardViews` (card frames, pills, chips), `Theme` |
| `SpikeRunner.kt` | the Phase 2 measurements, now the "engine check" page in About |

Engine side, for the app:

- `CardCatalog.search(text, max)`: exact, prefix, word-prefix, then substring matches over the
  card name index; typos fall back to close names. CLI: `search <text>`.
- `CardCatalog.info(name)`: cost, type line, text, P/T, loyalty, colours, faces, and the stack
  options with their target specs (kinds, zones, min/max, the generic reference when an
  unspecified target is allowed), modes and the targets of each mode, X, kicker. Mana abilities
  are flagged; triggers that refer to what triggered them are flagged unsupported. CLI:
  `card "<name>"`.
- `"options": { "boards": true }` in a scenario adds the board before resolving and after each
  step (`boardBeforeResolving`, `steps[].board`): the Board view while resolving.
- `CardCatalog.matchTitle(text)`: a line of text read from a photo → ranked card names (exact,
  then at most one edit per six characters; type lines, rules text and flavour text rejected;
  face names map to their card). `CardCatalog.isPermanent(name)`.
- Stack mode now accepts graveyard alternative costs: `{ "put": "Think Twice", "alt": "Flashback" }`
  starts in the graveyard, and the card is exiled when it resolves.

## Photo import

1. **Capture**: the system camera (`TakePicture` into the app's cache through a `FileProvider`, so no
   camera permission) or the photo picker (`PickVisualMedia`).
2. **Decode**: long side at most 2400 px, EXIF rotation applied.
3. **Read**: text recognition on the phone (`photo/TextReader.kt`; the implementation is Google's
   ML Kit text recognition with its bundled model, `photo/MlKitTextReader.kt`, so it works offline).
   Each line comes back with its box and angle.
4. **Match**: each line that could be a title goes through `CardCatalog.matchTitle` on the engine
   thread.
5. **Group** (`model/PhotoCards.kt`): one row per physical title (the same title read twice is merged,
   two copies far apart stay two), faces of one split or adventure card merged, a name quoted in
   rules text demoted, a sideways title offered as "tapped" (never ticked by itself).
6. **Review** and **Add**.

ML Kit is closed source: whether to ship it in a GPL app is an open question (see the work plan);
the `TextReader` interface lets it be replaced (Tesseract is the open alternative). It adds about
26 MB to the APK (two ABIs: `arm64-v8a` for phones, `x86_64` for the emulator).

## Building and testing

Android Studio: open `C:\dev\stack app`, run the **app** configuration. Release builds are much
faster than debug builds for the engine (about 15×); use the release variant to judge speed
(*Build Variants* → app → release; it is signed with the debug key).

Tests:

```
gradlew :resolver-core:test          # engine: 61 TestNG tests (golden scenarios, catalog incl. photo titles, ...)
gradlew :app:testDebugUnitTest       # app model against the real engine: 55 TestNG tests
```

The app's unit tests (`android/app/src/test`) build situations the way the UI does, write the
scenario JSON, run the engine and step through the result, answer questions, and read every golden
scenario into the editor and back.

Testing on the emulator or a phone: `scripts/device.sh` (CLAUDE.md, "Testing on a device") and
`docs/testing-on-phone.md` (USB, Wi-Fi, APK file, test builds from GitHub Actions).

## State of this version (14 November 2026)

First run on the emulator (Pixel 3a, API 34, release build) on 14 November: the stack editor, drag
to reorder, search, item sheet, resolving, questions and the summary work; then the life counter,
swipe to remove, the table animation and the photo import were added and checked there with
screenshots and screen recordings (`build/device/`). Not yet tried on a real phone.

## State on 13 November 2026 (before the first device run)

Written in Claude's cloud workspace, which cannot run Gradle or an emulator. Checked there:
the Kotlin sources compile with Kotlin 2.2.10 and the Compose compiler against the same AndroidX
and Compose jars as the Gradle build (taken from the PC's Gradle cache), and the model tests and all
engine tests pass on the JVM. **Not yet run on a device:** layout, touch handling and Scryfall
downloads are untested. Things to look at first:

1. Gradle sync and build (new dependencies: `foundation`, `material-icons-core`,
   `lifecycle-viewmodel-ktx`, TestNG for unit tests; all already in the Gradle cache).
2. First launch: the card database loads in the background (banner under the header), then
   search works.
3. Drag to reorder (long-press), sheets, the step card, the question sheet (example 26 or 28).
4. Card images (needs internet; About → switch).
5. API 26–28: Forge and our code use some Java 16+ library calls (`Stream.toList`, `List.copyOf`);
   core library desugaring should cover them, but it has not been tried on an old Android.

Known gaps: damage divided among several targets (Fire) is not supported by the format; the board
editor has no libraries or unknown cards (scenarios that use them, or a prelude, open read-only);
the trigger suggestions of plan option 3 are not built ("Cast now" covers the case of a board that
reacts to a cast); triggers are always put from a copy of the card outside the game; no light theme;
texts are English only.
