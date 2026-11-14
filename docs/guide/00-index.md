# Code guide: index

This guide explains how Stack Resolver works, from the basics, for a reader who knows programming
and Magic: The Gathering but not Kotlin, Android, Gradle or the Forge rules engine. It is written
for Lorenzo, who is learning the codebase, but it should help anyone who opens the repository.

The guide is a set of chapters. Each one builds on the previous ones, so the first time through
read them in order. Afterwards use them as a reference: the chapters name real classes and
methods, and many give `path:line` pointers. Line numbers drift as the code changes; the names do
not, so search for the name if a line is off.

## Reading order

| # | Chapter | What it covers | Status |
|---|---|---|---|
| 00 | `00-index.md` (this file) | Reading order, map of the repository, glossary | written |
| 01 | [`01-tools-and-languages.md`](01-tools-and-languages.md) | The JVM, Java versus Kotlin (a crash course in exactly the features this code uses), Gradle, the Forge submodule and the overlay, building and testing | written |
| 02 | [`02-forge.md`](02-forge.md) | The Forge concepts the engine code uses (game, player, card, zones, spell ability, stack, triggers, replacement effects, state-based actions, player controller, events) and how `ForgeBootstrap` starts Forge without a GUI | written |
| 03 | [`03-resolver-core.md`](03-resolver-core.md) | The pipeline scenario JSON to result JSON, class by class, with scenario 01 (Young Pyromancer, Lightning Bolt, Counterspell) traced through all of it; the card catalog; golden tests; the command line | written |
| 04 | [`04-android-and-compose.md`](04-android-and-compose.md) | Android basics: activity and manifest, composable functions, state and recomposition, `remember`, the view model, coroutines and dispatchers, the engine thread | written |
| 05 | [`05-the-app.md`](05-the-app.md) | The app: `model/`, `AppViewModel`, `EngineHost`, each screen and sheet, and a trace of "tap Resolve" from the button to the engine and back | written |
| 06 | [`06-new-features.md`](06-new-features.md) | Life counter (seats, rotation, link with the stack), table animation (effects, beats, positions), swipe to remove with Undo, photo import (a prototype, still being tuned) | written |
| 07 | [`07-recipes.md`](07-recipes.md) | How to: add a golden scenario, add a sheet, add a field to the scenario format end to end, upgrade Forge, make a release build or test APK, test on a device with `scripts/device.sh` | written |

Other documents that complement the guide (they are shorter and more specific):

- `CLAUDE.md`: working rules for Claude Code in this repository (the one rule, layout, build and device commands).
- `docs/plan.md`: the product plan, design decisions and the progress log (section 11).
- `docs/scenario-format.md`: the JSON the app sends to the engine and what comes back. Chapter 03 refers to it constantly.
- `docs/forge-overview.md` and `docs/forge-api-notes.md`: notes on Forge. Chapter 02 builds on them.
- `docs/android-app.md`: the app, briefly.

## The idea in one paragraph

The user builds a Magic stack in the app (spells, abilities and triggers, each with its targets).
The app writes that stack as a **scenario**: a JSON document. A **resolver** hands the scenario
to **Forge**, an existing open-source Magic rules engine, which plays out the stack one object at a
time. The resolver reports what happened as a **result**, another JSON document, and the app shows
it step by step. All of this runs on the phone, with no server.

**The one rule** (from `CLAUDE.md`): rulings come from Forge, never from our code. Nothing in this
repository decides what a Magic card does. If a result looks wrong, the engine is wrong (and the
problem is flagged, to be reported to Forge), not the app.

## Map of the repository

```
stack app/
├── CLAUDE.md                  working notes for Claude Code
├── README.md, LICENSE         GPL-3.0
├── build.gradle.kts           root build file: Java settings shared by all modules
├── settings.gradle.kts        lists the modules below
├── gradle/, gradlew(.bat)     the Gradle wrapper (downloads the right Gradle version)
├── forge/                     git submodule: the Forge rules engine, pinned at one commit. Never edited.
├── forge-engine/              Gradle module that compiles three Forge modules from forge/
│   ├── build.gradle.kts       which source folders, which libraries, the overlay check
│   ├── overlay/               our patches: files that replace Forge's files of the same path
│   └── OVERLAY.md             how the overlay works and how to re-apply it after a Forge upgrade
├── resolver-core/             pure Java 17, no Android: scenario JSON -> Forge game -> result JSON
│   └── src/main/java/stackresolver/core/
│       ├── Resolver.java          the front door: run(scenario) -> result
│       ├── ForgeBootstrap.java    starts Forge's data layer without a GUI
│       ├── CardCatalog.java       card search and "what can this card put on the stack" for the app
│       ├── Abilities.java         the same idea as JSON, for the command line
│       ├── ExpectChecker.java     checks a scenario's "expect" block
│       ├── Golden.java            runs and compares the golden scenarios
│       ├── scenario/              Scenario (the data), ScenarioParser (validation), Status, ScenarioException
│       ├── engine/                everything that touches Forge games (see chapter 03)
│       ├── poc/                   the Phase 1 proof of concept, kept as the smallest example
│       ├── tools/                 build-time tools (card name index)
│       └── util/Names.java        name normalisation and "did you mean"
├── resolver-cli/              command line runner (resolve, validate, abilities, card, search, golden, poc)
├── scenarios/                 golden scenarios NN-name.json and their approved NN-name.result.json
├── android/app/               the Android app (Kotlin, Jetpack Compose)
│   └── src/main/java/stackresolver/app/
│       ├── model/             plain Kotlin: Situation, StackItem, ScenarioJson, RunResult, Resolution, Editing,
│       │                      LifeGame (life counter), StepAnimation (table effects), PhotoCards (photo matching)
│       ├── engine/            EngineHost: runs the engine on its own thread
│       ├── ui/                the screens and sheets (composables); LifeScreen; table/TableView; PhotoImport
│       ├── photo/             the Android half of the photo import (camera, decode, text reader)
│       ├── images/            card images from Scryfall
│       ├── AppViewModel.kt    the app's state
│       └── MainActivity.kt    the Android entry point
├── scripts/                   device.sh (build, install and drive the app with adb), offline-build.sh
├── docs/                      plan, scenario format, Forge notes, this guide
└── build/                     build output and leftovers (ignored)
```

Dependencies between the modules, from bottom to top:

```
forge (submodule) -> forge-engine -> resolver-core -> resolver-cli
                                          \-> android/app
```

`resolver-core` never depends on Android, so it can be tested on a normal computer. The app
depends on `resolver-core` and calls it directly, in the same process.

## Glossary

Terms of this project first, then of the tools around it.

**Scenario.** The JSON document describing a situation: two players, optionally a board, and
a list of actions that put things on the stack. Format `stack-scenario/1`, described in
`docs/scenario-format.md`. Inside the code it is the `Scenario` record, built by `ScenarioParser`.

**Result.** The JSON document the engine returns: status, the stack before resolving, one entry
per resolution step, the final board, what changed, the log. Format `stack-result/1`. Built by
`Resolver`.

**Action.** One entry of a scenario's `actions` list: either a `Play` (put, cast or activate
something) or a `Resolve` ("resolve 1", "resolve all"). In the code, `Scenario.Action`.

**Stack mode (`put`).** The main way to enter a stack. The user states the stack as it is now:
every object was already cast, costs are paid, and nothing is triggered by putting it there.
Implemented by `PutPlayer`.

**Board mode (`cast`, `activate`).** The scenario describes the board and then casts and
activates for real, so that the engine adds the triggers these cause (a "whenever you cast"
trigger, for example). Implemented by `ActionPlayer`.

**Stack object.** Anything on the stack: a spell, an activated ability, a triggered ability or a
copy. In Forge, a stack object is a `SpellAbilityStackInstance` wrapping a `SpellAbility`.

**Step.** One resolution: the top stack object resolves, then triggers are collected. One entry
of the result's `steps`. `StepRunner.resolveNext` performs it.

**Settle.** What happens between two priority passes: state-based actions are checked, waiting
triggers go on the stack, state-based actions are checked again. `StepRunner.settle`.

**Prelude.** Actions that happened earlier this turn (storm count, "a creature died this turn").
Each is resolved completely and kept out of the result.

**Decision / question.** A choice that only comes up during resolution (order of triggers,
"you may", choose a card). It is answered from the scenario's `choices` list, or becomes a
question (status `needs_input`), or is left to Forge's AI. `DecisionLog` handles this. The app
answers a question by adding the answer to `choices` and running the scenario again from the
start.

**Assumption.** A default the run applied that the user did not state (an unspecified target, a
cost taken as paid). Listed in the result so nothing is silent.

**Status.** How a run ended: `resolved`, `needs_input`, `invalid_scenario`, `unsupported`,
`incomplete_information` or `engine_error` (the `Status` enum).

**Golden scenario.** A scenario in `scenarios/` whose result is frozen in a `.result.json` file.
A test runs it and fails if the result differs, so a change in behaviour cannot go unnoticed.
Re-approving a changed result (`golden --approve`) is done on purpose, after reading the
difference. See `Golden` and `GoldenScenariosTest`.

**Overlay.** Our small patches to Forge: files in `forge-engine/overlay/java` that replace the
Forge files of the same package path when the engine is compiled. The submodule itself is never
changed.

**Submodule.** A git repository inside another one, pinned to a specific commit. `forge/` is one.

**Synthetic card.** A stand-in that is not a real Magic card: an "Unknown Card" for a hidden
card, or an "Unspecified Creature" for a target the user left open (`SyntheticCards`).

**CardCatalog.** The part of `resolver-core` that tells the app about cards: search, printed text
and every option that can go on the stack from the card.

**Engine thread.** In the app, the engine runs on a thread of its own so the screen never
freezes while Forge works. See chapter 04.

**APNAP.** "Active player, non-active player": the order in which simultaneous triggers are
put on the stack (rule 603.3b). Forge does this; we only ask the player to order their own.

**State-based actions (SBA).** The rules checks that happen whenever a player would get priority
(lethal damage, zero life, the legend rule). `GameAction.checkStateEffects` in Forge.

**Fizzle.** A spell or ability whose targets are all illegal on resolution: it is countered by
the rules and does nothing. Forge reports it as `GameEventSpellResolved` with `hasFizzled()` true.

**JVM.** The Java Virtual Machine: the program that runs compiled Java and Kotlin code.

**Gradle.** The build tool. It compiles, runs tests and packages the app. Chapter 01.

**Record (Java), data class (Kotlin).** A class whose job is to hold values. Both give you
construction, accessors, equality and printing for free. Chapter 01.

**Activity.** Android's name for one window of an app, with a life cycle. The system may destroy
and recreate it at any time (rotation, dark mode), so the app keeps its state in a view model.
`MainActivity`. Chapter 04.

**Manifest.** `AndroidManifest.xml`: the app's declaration to Android (permissions, the activity,
which files it can open). Chapter 04.

**Intent.** An Android message ("share this text", "open this file"). How a scenario reaches the app
from another app. Chapter 04.

**Composable.** A Kotlin function marked `@Composable` that describes part of the screen for the
current state. Chapter 04.

**State, recomposition.** A value held in `mutableStateOf(...)` is *state*: when it changes, Compose
calls again (*recomposes*) exactly the composables that read it. This is how every screen stays
in step with the data. Chapter 04.

**`remember`.** Keeps a value across recomposition for as long as a composable is on screen; lost
when the activity is recreated (use the view model for anything that matters). Chapter 04.

**Modifier.** A chain of instructions (size, padding, background, click, gesture, animation layer)
attached to a composable. Order matters. Chapter 04.

**View model.** A class Android keeps alive across rotations. Ours, `AppViewModel`, holds all of the
app's state and every action the screens can take. Chapters 04 and 05.

**Coroutine, dispatcher.** A coroutine is a function that can pause without blocking its thread;
a dispatcher says which thread runs it (`Main`, `IO`, our own engine thread). Chapter 04.

**Situation.** What the user has entered: the stack (top first), the board, life, whose turn. An
immutable data class; the app turns it into a scenario to run. `model/Model.kt`. Chapter 05.

**Resolution.** The state of one run as the user steps through it: the result, and how many steps
are on screen. `model/Resolution.kt`. Chapter 05.

**Sheet.** A panel that slides up over the main screen (item, question, problems, summary).
`ui/Sheets.kt`. Chapter 05.

**Seat.** One player's place at the life counter: a grid cell and how far the panel is turned so
the player reads it upright (`Seat`, `LifeGame.seatLayout`). Chapter 06.

**Stack link.** Which two seats of the life counter are the resolver's players A and B
(`StackLink`). Chapter 06.

**Effect, beat.** For the table animation, an *effect* is one visual thing a step did (a card
flies to a graveyard, a creature explodes, life counts down); a *beat* is a group of effects that
play together. A step has up to three beats: the resolving object, what it did to other things,
what appeared. `model/StepAnimation.kt`. Chapter 06.

**Undo offer.** After removing a card from the stack, the whole earlier situation is kept for six
seconds so Undo can restore it (`UndoOffer`). Chapter 06.

**OCR, `TextReader`.** Optical character recognition: reading text from a photo. In the photo
import it sits behind the `TextReader` interface (ML Kit today). Chapter 06.

**Confidence.** How sure the photo import is of a card name: sure, likely or unsure
(`Confidence`); only the first two are ticked by default. Chapter 06.
