# 03. `resolver-core`: from scenario JSON to result JSON

`resolver-core` is the heart of the project: a Java library with no Android in it that takes a
scenario (JSON text), builds a Forge game, plays the actions, resolves the stack one object at a
time and returns a result (JSON). `resolver-cli` is a thin command line around it, and the
Android app calls it directly.

Read chapter 02 first (Forge's vocabulary: `Game`, `SpellAbility`, `MagicStack`, controller,
...) and keep `docs/scenario-format.md` open: it defines the JSON this chapter keeps referring to.
Paths are relative to `resolver-core/src/main/java/stackresolver/core/` unless stated
otherwise, and `file:line` pointers are from the time of writing (search for the name if a line
is off).

## 1. The pipeline

```
 scenario JSON text
        |
        v
 ScenarioParser.parse            scenario/ScenarioParser.java   checks the file's shape; builds a Scenario
        |
        v
 Resolver.run(Scenario)          Resolver.java                  conducts everything below
        |
        +--> ScenarioLoader.load          engine/ScenarioLoader.java    builds the Forge Game with the board
        |
        +--> for every action:
        |       ActionPlayer.play          engine/ActionPlayer.java      board mode: cast / activate for real
        |         \--> PutPlayer.put       engine/PutPlayer.java         stack mode: put directly on the stack
        |       StepRunner.settle          engine/StepRunner.java        state-based actions, triggers onto the stack
        |
        +--> StepRunner.resolveNext  (repeat until the stack is empty)   one resolution per step
        |       asks RecordingController / DecisionLog when a choice comes up
        |
        v
 result JSON (status, steps, final board, changes, log, expect checks)
```

Every class of the module belongs to one of these places:

| Package or class | Role |
|---|---|
| `scenario/Scenario` | The parsed scenario: records (`Scenario`, `PlayerSpec`, `CardSpec`, `Play`, `Resolve`, `Options`) |
| `scenario/ScenarioParser` | JSON to `Scenario`; checks structure, types, ids and references; reports all problems at once |
| `scenario/ScenarioException`, `Status` | How a run stops early, and the six outcomes (`resolved`, `needs_input`, `invalid_scenario`, `unsupported`, `incomplete_information`, `engine_error`) |
| `Resolver` | The front door. Runs a scenario and builds the result JSON |
| `ForgeBootstrap` | Starts Forge's static data (chapter 02, section 12) |
| `engine/ScenarioLoader` | Scenario to Forge `Game`: players, life, phase, zones, cards and their state |
| `engine/RunContext` | The bookkeeping of one run: scenario id to Forge card and back, stack objects of each action, assumptions, warnings |
| `engine/CardLookup`, `SyntheticCards` | Card name to Forge card (with "did you mean"); stand-in cards for hidden cards and "unspecified" targets |
| `engine/ActionPlayer` | Board mode: choose the spell or ability, kicker and X, modes, targets, pay, put on the stack for real |
| `engine/PutPlayer` | Stack mode: put a spell, ability or trigger straight on the stack, as already cast |
| `engine/CostPolicy` | What paying means here: no mana, choice costs only if named |
| `engine/RefResolver` | `"B"`, `"bears"`, `"@bolt"`, `"stack:1"`, `"?creature"` to Forge objects |
| `engine/StepRunner` | `settle` and `resolveNext`: the two ways the game moves forward |
| `engine/RecordingController`, `DecisionLog`, `ScenarioLobbyPlayer` | The player's brain: every Forge decision is answered from the scenario, asked, or left to the AI |
| `engine/EventRecorder` | Collects all Forge game events for the result |
| `ExpectChecker`, `Golden` | Checks a scenario's `expect` block; runs and compares golden scenarios |
| `CardCatalog`, `Abilities` | What the app (and CLI) ask about cards: search, printed data, everything a card can put on the stack |
| `poc/` | The Phase 1 proof of concept (`PocGame`, `PocScenarios`), kept as the smallest example of driving Forge |
| `tools/CardNameIndexTool` | Build-time tool that writes the card name index (not used while running) |
| `util/Names` | Normalising names and edit-distance suggestions |

## 2. The parser: `ScenarioParser`

`ScenarioParser.parse(String)` (`scenario/ScenarioParser.java:59`) turns JSON text into a
`Scenario`, or throws a `ScenarioException` with status `invalid_scenario`. It never looks at
card names and never touches Forge, so it is fast and testable without card data
(`ScenarioParserTest`).

**Design: collect, do not stop.** The parser object keeps a list of problems
(`ScenarioParser.problem`, line 91). Every check records a problem and the parsing goes on, so
the user sees all mistakes at once. Each problem has a **JSON path** (`actions[1].targets`) made
by the small helpers `at(path, key)` and `at(path, index)`, so the app can point at the field.

The checks, in two layers:

1. **Shape and types** (`scenario`, line 213; `player`, 356; `card`, 389; `action`, 467):
   - `onlyKeys` rejects unknown field names with a "did you mean" hint
     (`Names.didYouMean`), which catches `"tagets"`.
   - typed readers (`str`, `integer`, `bool`, `array`, `strings`) accept a missing field, or record
     a problem for a wrong type.
   - exactly one of `put`, `cast`, `activate` or `resolve` per action; `trigger` only with `put`;
     unknown cards are not checked here.
   - a card entry has exactly one of `card`, `token`, `unknown`; zone-only fields (`tapped`,
     `counters`, ...) only on the battlefield; `unknown` only in hand or library.
2. **Consistency** (`crossCheck`, line 591): player ids and card ids are unique and do not
   collide, `controller` and `turn.active` name real players, `"@id"` in a target names an
   **earlier** action.

The result is a tree of Java records defined in `scenario/Scenario.java`: `Scenario` has
`players` (`PlayerSpec`, each with a map zone to list of `CardSpec`), `prelude` and `actions`
(lists of `Action`, a sealed interface that is either a `Play` or a `Resolve`), `options`
(`strict`, `checkTiming`, `askDecisions`, `boards`), `choices` (raw JSON answers) and the raw
`expect` object. A `Play` carries `verb` (`CAST`, `ACTIVATE`, `PUT`), `source`, `player`, `face`,
`alt`, `ability`/`trigger` (text or 1-based index), `targets` (a list of lists of references),
`modes`, `x`, `kicker`, `costs`.

## 3. The conductor: `Resolver.run`

`Resolver` has three `run` overloads (`Resolver.java:75`, `:86`, `:122`): from JSON text, from a
parsed `JsonElement` (the app builds scenarios as JSON trees), and from a `Scenario`. The first
two parse and then call the third, which does the work. **It never throws**: everything that can
go wrong becomes a `status` and `problems` in the result.

`run(Scenario)` in order:

1. Creates the `RunContext` and tells the `DecisionLog` whether to ask questions (`options.decisions`)
   and which answers the scenario already has (`choices`).
2. `ScenarioLoader.load(ctx)` builds the game.
3. **Prelude**: each prelude action is played and everything is resolved at once. Decisions are
   not recorded yet, so Forge's AI answers silently. The prelude's events, log lines and
   assumptions are then discarded (`preludeEvents`, `preludeLog`), and the position of every card
   and every life total is recorded as the "before" picture. Only then
   `ctx.decisions.enable(true)`.
4. **Actions**: a `Play` goes to `ActionPlayer.play`; a `Resolve` runs `resolveStep` that many
   times (or `all`). After each action the stack is recorded in `timeline`.
5. The stack as it stands is recorded as `stackBeforeResolving` (and the board, if
   `options.boards`), then everything left is resolved, one `resolveStep` per object.
6. `afterChecks` (line 262): warns if the game ended, marks the result
   `incomplete_information` if an unknown card ended up on the battlefield or stack, notes
   unknown cards sent to graveyards or exile as assumptions, warns about placeholder targets that
   left the battlefield.
7. Three catch blocks (lines 193 to 199) turn a stop into a status:
   - `DecisionLog.NeedsInput`: a question for the user, status `needs_input`;
   - `ScenarioException`: its own status and problems;
   - any other `RuntimeException` or `StackOverflowError`: `engine_error`, with the first lines of
     the stack trace as the message.
8. The result JSON is assembled from what was reached, even after a stop: `status`, `problems`,
   `question` and `stackNow` if it stopped at a question, `assumptions`, `warnings`, `answers`,
   `aiDecisions`, `timeline`, `stackBeforeResolving`, `steps`, `final`, `changes`, `log`, `events`.
   Finally `ExpectChecker.check` adds the `expect` verdict if the scenario has an `expect` block.

The JSON-building helpers (`stack`, `step`, `resolveStep`, `finalState`, `permanent`, `changes`,
`gameLog`, `questionJson`) are private static methods further down the file; they only read the
Forge game and the `RunContext`. "What changed" is computed by comparing two snapshots of where
every card is (`snapshotZones` before, again after, `changes`), not by interpreting events.
Hidden unknown cards are counted together ("2 unknown cards: A's library to A's hand").

## 4. Building the game: `ScenarioLoader`

`ScenarioLoader.load(ctx)` (`engine/ScenarioLoader.java:63`):

1. Seeds Forge's global random generator with the scenario's `rngSeed`, so a scenario always gives
   the same result.
2. Builds one `RegisteredPlayer` per scenario player, each with a `ScenarioLobbyPlayer` (which
   creates the `RecordingController`), then `new Game(...)`, `setAge(GameStage.Play)`, and
   subscribes `ctx.events` to the event bus.
3. Maps the scenario's player ids ("A", "B") to the Forge `Player` objects (`ctx.players`).
4. Jumps to the phase and active player (`devModeSet`, chapter 02 section 3).
5. For each player: sets life, then fills each zone (`addCards`, line 145). A missing library
   becomes 40 hidden `unknown` cards (`SyntheticCards.unknown`).
6. `addCards` finds the card (`CardLookup.find`), creates it (`Card.fromPaperCard`, or
   `CardFactory.getCard` for a token), gives it a scenario id (the given one, else an automatic
   readable one like `mountain2`, via `RunContext.autoId`) and registers it
   (`RunContext.register`). On the battlefield it sets summoning sickness, tapped, damage and
   counters (`setCounters`; a planeswalker gets its printed loyalty), face down, transformed, a
   different controller. Auras and Equipment are attached last, after all cards exist
   (`attachments` list).
7. Errors (unknown card, unknown counter, a card that cannot transform) are collected and thrown
   together at the end as `invalid_scenario`.
8. Finally one `checkStateEffects` so that the starting position obeys the rules.

**Ids.** `RunContext` is the translator between the scenario's names and Forge's numeric card
ids: `register(id, card)`, `card(id)` (the card as it is *now*), `idOf(card)` (tokens and copies
created during the run get `token1`, `token2`, ... the first time they are needed), `describe`
and `clean` (turn Forge's texts such as "Lightning Bolt (82) deals 3 damage" into "Lightning Bolt
[bolt] deals 3 damage"). Because of this, the result never shows a Forge id.

**Cards.** `CardLookup.find(name)` normalises the name (`Names.normalize`: no case, accents or
apostrophes), asks `StaticData`, and falls back to loading the card's script (lazy database). It
keeps a cache. `CardLookup.notFound(name)` produces the "did you mean ..." message from the card
name index. `SyntheticCards` makes blank stand-in cards (an instant with no abilities for a hidden
card, "Unspecified Creature" and the like for `"?creature"` targets) by feeding Forge a handwritten
card script.

## 5. Board mode: `ActionPlayer.play`

`ActionPlayer.play(ctx, play, checkTiming)` (`engine/ActionPlayer.java:59`) casts or activates for
real, in the order of the casting rules (CR 601.2):

1. `a.put()`? Hand over to `PutPlayer` (section 6).
2. `sourceCard` (line 190): which Forge card? An id from the scenario, a card name on the
   battlefield (for `activate`), or, for `cast` by name, a card in the caster's hand, **or a new
   card created in that hand** (and recorded in `ctx.createdByActions`, so the result says it came
   from the hand).
3. `choose` (line 287) picks the spell or ability: `candidates` (line 251) lists what Forge offers
   (spells, alternative costs such as flashback, the other faces of a double-faced card; or
   activated abilities); `face`, `alt`, `ability` narrow it down; if still ambiguous the run stops
   with `needs_input` listing the options.
4. `kickerAndX` (line 143): kicker (via `GameActionUtil.getOptionalCostValues`/`addOptionalCosts`),
   a copy of the ability to work on, and X (required if and only if the cost has X).
5. `CostPolicy.apply`: the cost without mana, and with choice costs only if the action names the
   objects (section 8). Then `sa.canPlay()` for timing, zone and restrictions, unless
   `options.checkTiming` is false.
6. `GameAction.moveToStack` (spells): the card goes to the stack first.
7. `chooseModes` (line 400): for a modal spell, the modes by number or text, chained with
   `CharmEffect.chainAbilities`; missing modes stop with `needs_input` and a menu.
8. `chooseTargets` (line 467): for each targeting part, `RefResolver.target` gives the Forge object,
   `canTarget` must accept it, the target counts must be valid. Missing targets stop with
   `needs_input` ("use `?` for an unspecified target").
9. `freezeStack`, `CostPayment.payComputerCosts` with `CostPolicy.Decision`, `addAndUnfreeze`:
   the real cast. Forge fires the "spell cast" event here, so cards on the board with "whenever you
   cast" put triggers in the waiting list.
10. Checks Forge accepted it (the new top of the stack is our object), records it in
    `ctx.actionStackObjects` (under the action's id, for `"@id"` references) and
    `ctx.userStackObjects`, and calls `StepRunner.settle`, which moves the triggers onto the stack.

## 6. Stack mode: `PutPlayer.put`

`PutPlayer.put` (`engine/PutPlayer.java:53`) is the app's main way in. The user states the stack
as it is now, so nothing is cast, nothing is paid and nothing triggers by arriving.

- It uses the same choosing code as board mode (`ActionPlayer.choose`, `kickerAndX`,
  `chooseModes`, `chooseTargets`), but never the casting sequence.
- The **source** card (`source`, line 121) may be on the board, or a new card made from the name
  and put in the `None` zone, outside the game, so nothing on the board can see it or interact
  with it. A card with flashback, escape, disturb or harmonize starts in the graveyard instead.
- A **triggered ability** (`trigger`, line 168) is built by hand: find the `Trigger` on the card
  (by text or number), take its `Execute$` ability with `AbilityFactory.getAbility`, attach the
  trigger, and wrap it as a `WrappedAbility`. If the ability needs to know the event that
  triggered it ("that creature") the run stops with `unsupported`: the stack alone does not say
  what triggered it.
- **Costs the effect looks at** (`paidObjects`, line 247): "sacrifice a creature, deals damage
  equal to its power" (Fling). The action must name the creature in `costs`; it is moved to where
  paying would have put it, and recorded on the ability so the effect can read it.
- `withoutTriggers` (line 109) switches Forge's triggers off around the calls that move cards and
  add to the stack (`MagicStack.add`, not `addAndUnfreeze`), because whatever this would have
  triggered already happened. The scenario can add those triggers as further `put` actions.

## 7. `RefResolver`: references to objects

`RefResolver.resolve` (`engine/RefResolver.java:47`) turns a reference string into a player,
a card or a stack object, in this order: player id (`"B"`); `"@id"` (the spell or ability an earlier
action put on the stack; it may have left the stack since); `"stack:N"` (position, top is 1) or
`"stack:cardId"`; a scenario card id; a card name that only one card in public zones has.
Otherwise it throws with a "did you mean" hint.

`RefResolver.target` (line 135) adds what targets need: a card that is on the stack means the
spell it represents (a `SpellAbility`, which is what Forge wants as the target of a counterspell),
and `"?"`, `"?player"`, `"?creature"`, ... (line 157 `generic`) create a stand-in: the opponent,
or a placeholder permanent from `SyntheticCards` placed on a battlefield and kept only if the
ability can legally target it. Each stand-in is added to `ctx.assumptions`.

## 8. `CostPolicy`: what paying means here

(`engine/CostPolicy.java`) The scenario describes a stack, not how it was paid for:

- **Mana is never paid.** `Cost.copyWithNoMana` drops it.
- Costs without choice (sacrifice or tap the source itself, pay life, remove counters from it) are
  paid normally.
- Costs with a choice among objects ("sacrifice an artifact") were paid before the stack
  began: dropped, listed as an assumption, unless the action names the objects in `costs`; then they
  are paid for real (the named card dies, so its death trigger happens).
- If the effect uses the paid object, the object must be named, or the run stops with
  `needs_input` (`effectUsesPaid` looks for the cost part's hash name in the ability's parameters
  and in the card's `SVar`s).
- `CostPolicy.Decision` extends the AI's cost decision maker and substitutes the named cards
  for the choice parts.

## 9. Moving forward: `StepRunner`

(`engine/StepRunner.java`)

- `settle(ctx)` (line 51) is what happens between two priority passes: `checkStateEffects`, then
  `addAllTriggeredAbilitiesToStack`, then `checkStateEffects` again, then
  `noteNewStackObjects`. For each trigger or copy that the engine put on the stack and that
  targets, the AI chose the targets; if other legal targets existed this becomes a decision like
  any other (`retarget`, line 95), and a different answer re-targets the stack object. A copy of a
  counterspell that targets a spell on the stack is listed as an AI decision instead (it is not
  askable yet).
- `resolveNext(ctx)` (line 153): remembers the stack and the event position, calls
  `MagicStack.resolveStack()`, settles, and reports a `Step`: what resolved, whether it fizzled
  (any `GameEventSpellResolved` with `hasFizzled`), which other objects left the stack without
  resolving (countered by a spell), and the event range.
- `canContinue(ctx)`: the stack is not empty and the game is not over.

## 10. Decisions: `RecordingController` and `DecisionLog`

While the stack resolves, Forge asks the player's controller to decide things: the order of
two triggers, "you may", which card to discard, a number, a colour, which replacement effect
first. `RecordingController` (`engine/RecordingController.java:56`) extends `PlayerControllerAi`.
For each decision it overrides (about twenty) it follows one pattern:

1. ask the AI what it would do (`super.xxx(...)`); that is the **default**;
2. if decisions are off (setup, prelude) or the choice is forced (one option, or all options
   identical, like three identical Reckless Fireweaver triggers or discarding from a hand of
   identical cards), return the default;
3. otherwise call `DecisionLog.decide(...)` (line 214), which does one of three things:
   - the scenario's `choices` has an answer left: validate it and use it (`"default"` means the
     AI's choice);
   - none left and the mode is `ask`: record the question and throw `NeedsInput`, which
     unwinds the whole run (Forge's code is not paused; it is left, and `Resolver.run` catches);
   - none left and the mode is `auto`: use the default and list it in `aiDecisions`.

The helpers `pick`, `order`, `pickOne` and `yesNo` build the options (a card's scenario id is
the `value`, its description the `label`). So the **protocol with the app** is: run, get a
`needs_input` result with a `question`; add the answer to `choices`; run again from the start. A
run takes milliseconds, so this is simpler and safer than pausing.

## 11. Checking results: `ExpectChecker`, `Golden`

`ExpectChecker.check(expect, result)` (`ExpectChecker.java:45`) compares a scenario's `expect`
block with the result JSON and returns `{passed, checks: [{what, ok, expected, actual}]}`. Unknown
`expect` keys fail, so a typo cannot pass silently.

`Golden` runs every `scenarios/*.json` (not `*.result.json`) twice. A scenario passes when its
`expect` passed, both runs are identical, and, if `NN-name.result.json` exists, the result equals
it. `Golden.run(file, approve)` (line 80) can write the new result as the approved one. It is used
by `GoldenScenariosTest` (one TestNG case per file) and by the CLI's `golden` command.

## 12. Asking about cards: `CardCatalog` and `Abilities`

The app needs to know about cards before any scenario exists.

- `CardCatalog.search(query, max)` (`CardCatalog.java:162`): card names for the search box, in four
  tiers (exact, prefix, a word starts with it, substring from three letters), with typos only if
  nothing matches. Based on the name index of the lazy card reader.
- `CardCatalog.info(name)` (line 240): a `CardInfo` with the printed data (cost, type line, text,
  power, toughness, loyalty, colours, faces) and `options`: every `StackOption` the card can put on
  the stack. To get them (`options`, line 322) it builds a throw-away scenario with the card in
  the hand, graveyard and battlefield of player A, loads it with `ScenarioLoader`, and asks Forge:
  `ActionPlayer.candidates` for the spells and activated abilities, `getManaAbilities`, the card's
  `Trigger`s. Each option says what must be chosen when it is added (X, modes with their targets,
  kicker costs, targeting parts as `TargetSpec`s). An option maps one to one to a `put` action.
- `Abilities.describe(name)` is the same idea as JSON for the CLI's `abilities` command.

These are the only classes that return typed records (the app is Kotlin and reads them as
objects) instead of JSON. They decide nothing: kinds of target are read from Forge's
`ValidTgts` text and are approximate; the engine has the last word when the scenario runs.

## 13. The command line: `resolver-cli`

`resolver-cli/src/main/java/stackresolver/cli/Main.java` parses arguments (`resolve`, `validate`,
`abilities`, `search`, `card`, `golden`, `poc`; options `--text`, `--approve`, `--res`, `--eager`),
starts `ForgeBootstrap` (except for `validate`, which needs no card data), and calls the matching
`resolver-core` method. Forge prints progress to stdout, so `Main` sends `System.out` to stderr and
writes results through its own UTF-8 stream. The exit code is 0 for "resolved" (or all golden
scenarios passed), 1 for anything else, 2 for usage errors. `TextReport` renders a result as the
readable text of `resolve --text`.

## 14. Tracing scenario 01

The scenario, `scenarios/01-pyromancer-bolt-counterspell.json`:

```json
{
  "format": "stack-scenario/1",
  "players": [
    { "id": "A", "battlefield": [ { "id": "pyro", "card": "Young Pyromancer" } ] },
    { "id": "B" }
  ],
  "actions": [
    { "id": "bolt", "player": "A", "cast": "Lightning Bolt", "targets": ["B"] },
    { "id": "cs", "player": "B", "cast": "Counterspell", "targets": ["@bolt"] }
  ],
  "expect": { "status": "resolved", "stack": ["Counterspell", "Young Pyromancer", "Lightning Bolt"], ... }
}
```

In Magic terms: A controls Young Pyromancer. A casts Lightning Bolt at B. Young Pyromancer triggers
on the cast. B responds with Counterspell on the Bolt. The stack, top first, is Counterspell, the
Pyromancer trigger, Bolt; it resolves Counterspell (Bolt is countered), then the trigger (a 1/1
Elemental).

This is **board mode** (`cast`): the engine casts for real, which is why the Pyromancer
trigger appears by itself. (Scenario 21 is the same position in stack mode: there the user
would put the trigger on the stack by hand, with `{"put": "Young Pyromancer", "trigger": true}`.)

Suppose it is run with `./gradlew :resolver-cli:run --args="resolve scenarios/01-pyromancer-bolt-counterspell.json --text"`.

### Step 0: start up

`Main.main` reads the arguments and calls `ForgeBootstrap.initialize(res, lazy=true)`
(`ForgeBootstrap.java:97`): Forge's languages, types, card index, tokens, edition data and AI
profiles are loaded; no card script has been parsed yet. Then `Main` reads the file and calls
`Resolver.run(String)` (`Resolver.java:75`), which parses the text with Gson and calls
`run(JsonElement)` (`:86`).

### Step 1: parse

`ScenarioParser.parse(JsonElement)` (`ScenarioParser.java:70`) creates a parser and calls
`scenario(root)` (line 213):

- `format` is `stack-scenario/1`, so no problem. `name` is absent (empty), `rngSeed` is 0.
- `players` has two entries, each read by `player` (line 356): A has a `battlefield` list with one
  entry, read by `card` (line 389) into `CardSpec(id="pyro", card="Young Pyromancer", count=1, ...)`;
  B has no zones. Both have life 20 (`PlayerSpec.DEFAULT_LIFE`).
- `turn` is absent: active player A (the first), phase `MAIN1`.
- `actions` has two entries; `action` (line 467) turns each into a `Play` with `verb=CAST`.
  The first has `id="bolt"`, `player="A"`, `source="Lightning Bolt"`, `targets=[["B"]]` (a flat list
  becomes one group); the second has `id="cs"`, `player="B"`, `source="Counterspell"`,
  `targets=[["@bolt"]]`.
- `options` is absent: `strict=false`, `checkTiming=true`, `askDecisions=true`, `boards=false`.
- `expect` is kept as a raw `JsonObject` (its keys are checked against the known set).
- `crossCheck` (line 591): the ids A, B, `pyro`, `bolt`, `cs` are unique; the player of each action
  exists; `"@bolt"` names an earlier action. No problems, so the `Scenario` record is returned.

### Step 2: start the run

`Resolver.run(Scenario)` (`Resolver.java:122`) creates `new RunContext(s)` and calls
`ctx.decisions.configure(true, [])`: questions are asked, and there are no answers.

### Step 3: build the game

`ScenarioLoader.load(ctx)` (`ScenarioLoader.java:63`):

1. The random generator is seeded with 0.
2. Two `RegisteredPlayer`s with `ScenarioLobbyPlayer("A")` and `("B")`; `new Game(...)` makes two
   `Player`s through `ScenarioLobbyPlayer.createIngamePlayer`, each with a `RecordingController`.
3. `ctx.players` = {A, B}. `devModeSet(MAIN1, A)` puts the game in A's first main phase.
4. Player A, zone `battlefield`: `addCards` finds Young Pyromancer with `CardLookup.find`, which
   asks `StaticData`; the lazy database parses `young_pyromancer.txt` now. A `Card` is created,
   registered as `pyro`, added to A's battlefield with `Zone.add` (no triggers: it was already
   there), summoning sickness off.
5. Libraries: no `library` given, so each player gets 40 `SyntheticCards.unknown` cards.
6. `checkStateEffects(true)`: nothing to do.

Back in `Resolver.run`: the prelude is empty. The "before" picture is recorded: the zone of every
card (including the 80 unknown ones) and both life totals (20). `decisions.enable(true)`.

### Step 4: action 0, A casts Lightning Bolt (`ActionPlayer.play`)

1. `sourceCard`: `"Lightning Bolt"` is not a registered id, the verb is `CAST`, the player is A, the
   zone is the hand (the default). A's hand holds no Bolt, so the card is created
   (`CardLookup.find`, `Card.fromPaperCard`), registered under the action's id `bolt`, added to A's
   hand, and `ctx.createdByActions` notes "A's hand".
2. `choose`: `candidates` lists the card's spells, just one: the `DealDamage` ability of
   `lightning_bolt.txt`. No `face` or `alt`, so it is picked. The activating player is A.
3. `kickerAndX`: no kicker; the ability is copied; the cost is `{R}`, no X.
4. `CostPolicy.apply`: the cost without mana is empty. `sa.canPlay()`: an instant from the hand,
   the stack is empty, fine.
5. `GameAction.moveToStack`: the card moves to the stack zone. `chooseModes`: not modal.
6. `chooseTargets`: one targeting part (`ValidTgts$ Any`). The given target `"B"` goes through
   `RefResolver.target`, then `resolve`: `ctx.players` contains `"B"`, so the object is player B.
   `canTarget(B)` is true; B is added to the targets.
7. `freezeStack`, then `CostPayment` with the empty cost, then `addAndUnfreeze`: the spell is on the
   stack; Forge fires the "spell cast" event; Young Pyromancer's `SpellCast` trigger
   (`ValidCard$ Instant,Sorcery`, `ValidActivatingPlayer$ You`, `TriggerZones$ Battlefield`)
   matches, and is held in the waiting list.
8. The new top is Bolt, so it is recorded: `ctx.actionStackObjects["bolt"]`,
   `ctx.userStackObjects`.
9. `StepRunner.settle`: `checkStateEffects`; `addAllTriggeredAbilitiesToStack`, which asks A's
   controller to order the one trigger (`RecordingController.orderSimultaneousSa`: only one, so
   nothing to decide) and puts the Pyromancer trigger (a `WrappedAbility` for
   `SVar:TrigToken`, `DB$ Token`) on the stack above Bolt. `noteNewStackObjects` finds a new object not
   made by the user, but it has no targets, so nothing is asked.

Back in `Resolver.run`: `timeline[0]` records the stack: trigger (position 1), Bolt (2).

### Step 5: action 1, B casts Counterspell

The same path. `sourceCard` creates Counterspell in B's hand under the id `cs`. The cost `{U}{U}` is
dropped by `CostPolicy`. `chooseTargets`: the ability `Counter` with `TargetType$ Spell`; the target
`"@bolt"` goes to `RefResolver.resolve`: it starts with `@`, so
`ctx.actionStackObjects.get("bolt")` gives Bolt's `SpellAbility`, and `instanceOf` confirms it is
still on the stack. `RefResolver.target` returns it as the target object (a `SpellAbility`);
`canTarget` accepts a spell. Casting: Young Pyromancer does not trigger (B is not "you"). `settle`
adds nothing. `timeline[1]`: Counterspell, trigger, Bolt.

### Step 6: resolve

`stackBeforeResolving` is recorded: the three objects. Then `canContinue` is true and
`resolveStep` runs:

- **Step 1.** `snapshotZones` (Bolt: stack, Counterspell: stack, ...). `StepRunner.resolveNext`:
  the top is Counterspell; `MagicStack.resolveStack` runs `CounterEffect`, which removes Bolt from the
  stack to A's graveyard (events `SpellRemovedFromStack`, `CardChangeZone`, with no
  `SpellResolved` for Bolt); Counterspell goes to B's graveyard. `settle`. Bolt was on the stack
  before and is gone now, so it is in `removedWithoutResolving`; no `SpellResolved` had
  `hasFizzled`, so the outcome is `resolved`. `changes`: Bolt and Counterspell moved from `stack`
  to graveyards.
- **Step 2.** The top is the Pyromancer trigger. `resolveStack` runs `TokenEffect`, which creates the
  Elemental; `idOf` registers it as `token1` when the step's snapshot sees it. `changes.created`:
  Elemental Token on A's battlefield.
- The stack is empty, `canContinue` is false.

### Step 7: finish

`afterChecks`: the game has not ended; the 80 unknown cards are in libraries, so nothing to report;
no placeholders. Status stays `resolved`. `strict` is off. No exception was thrown.

`Resolver.run` assembles the JSON. Then `ExpectChecker.check`: the status is `resolved`; the stack
names before resolving (Counterspell, Young Pyromancer, Lightning Bolt) equal the expectation; both
lives are 20; A's battlefield (sorted names) is Elemental Token and Young Pyromancer; graveyards;
`countered` is computed from `removedFromStack` (`"Lightning Bolt [bolt]"` with the id removed);
zero AI decisions and zero assumptions. `passed` is true.

The JSON goes back to `Main`, which prints it (`TextReport.render` with `--text`) and exits
with code 0. The same file is the golden scenario `GoldenScenariosTest` runs: `Golden.run` runs it twice
and compares with `scenarios/01-pyromancer-bolt-counterspell.result.json`.

### What would change

- **Stack mode** (scenario 21): `ActionPlayer.play` hands the action to `PutPlayer.put`. The Bolt
  is moved to the stack with triggers suppressed and added with `MagicStack.add`; the trigger is
  built from the card's `Trigger`; Young Pyromancer does not have to be on the board.
- **A question** (scenario 26, two different triggers): during `settle`, Forge asks the
  controller to order the two triggers. `RecordingController.orderSimultaneousSa` sees that they
  differ, and `DecisionLog.decide` finds no answer, throws `NeedsInput`, and the run ends in the
  `NeedsInput` catch block with status `needs_input` and a `question`. With
  `"choices": [["pyro", "gutter"]]` (scenario 27) the same decision is answered from the scenario
  and the run completes.
- **A mistake** (scenario 19, a typo in a card name): the card is not found,
  `ScenarioException.invalid` carries a "did you mean" message, and the result has status
  `invalid_scenario` and `problems`, with no steps.

## 15. Tests

`resolver-core/src/test/java/stackresolver/core/`:

| Test | What it checks |
|---|---|
| `ScenarioParserTest` | Structure errors, paths, "all problems at once"; no Forge data needed |
| `CardCatalogTest` | Search order, printed data and stack options of difficult cards, board snapshots per step |
| `PocScenariosTest` | The Phase 1 scenarios pass and give identical results twenty times in a row |
| `GoldenScenariosTest` | One test per `scenarios/*.json`: expectations, approved result, determinism |

Run them with `./gradlew :resolver-core:test`. When you change engine code, the golden tests are
the safety net: a changed result is a deliberate decision, never an accident (chapter 01,
section 6).

## 16. Where to start when changing something

| You want to | Look at |
|---|---|
| Add a field to the scenario | `Scenario` (record), `ScenarioParser` (read and validate it), the class that uses it, `docs/scenario-format.md`, a golden scenario |
| Support a kind of cost or a new choice | `CostPolicy` or the matching override in `RecordingController` |
| Change what the result reports | `Resolver` (the JSON helpers), `TextReport`, the app's `RunResult.kt` |
| Show another fact about cards | `CardCatalog` (`CardInfo`, `StackOption`) and the app's use of it |
| Understand a wrong-looking ruling | The scenario's result `log` and `events`, then Forge (chapter 02, section 14). Do not fix it here. |
