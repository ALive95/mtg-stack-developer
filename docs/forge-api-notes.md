# Forge API notes (Phase 0)

Forge commit `07d4f918dadea14522c40a7a276ab46fff93b38a` (2 Nov 2026).

## 1. The engine does not need forge-gui

`forge-core`, `forge-game` and `forge-ai` have no dependency on `forge-gui` (checked with grep: no
`forge.gui.*`, `forge.model.*` or `GuiBase` in their sources). `FModel.initialize` (forge-gui) is
therefore **not** needed, and neither is an `IGuiBase` stub. `ForgeBootstrap` in `resolver-core`
does the subset of `FModel.initialize` that the engine uses:

| Step | Call | Source in FModel |
|---|---|---|
| Language | `Lang.createInstance("en-US")`, `Localizer.getInstance().initialize("en-US", res/languages/)` | l. 187–188 |
| Image dirs (never used, must be non-null) | `ImageKeys.initializeDirs(...)` | l. 165 |
| Card types | `FileSection.parseSections(res/lists/TypeLists.txt)` → `CardType.Helper.parseTypes`, `CardType.Constant.LOADED.set()` | `loadDynamicGamedata`, l. 395 |
| Non-stacking keywords | `res/lists/NonStackingKWList.txt` → `CardUtil.NON_STACKING_LIST` | same |
| Cards + tokens | `new CardStorageReader(res/cardsfolder, null, lazy)`, `new CardStorageReader(res/tokenscripts, null, false)`, `new StaticData(...)` (registers `StaticData.instance()`) | l. 86, 236 |
| AI | `AiProfileUtil.loadAllProfiles(res/ai)`, `AiCardLists.configure(...)` | l. 294–300 |

Skipped on purpose: preferences, quest, themes, deck generation matrices, formats/legality
predicates, card translations.

Consequence for Android: the app needs only the three engine modules plus their libraries
(guava-android, commons-lang3, commons-text, rssreader, slf4j + tinylog, sentry, jgrapht,
commons-math3) and the parts of `res/` listed above, not `forge-gui` or `forge-gui-mobile`.

`CardStorageReader` also reads `cardsfolder/cardsfolder.zip` when present (that is how Forge's
Android app ships the scripts).

## 2. Building a game headlessly

Template: `forge-gui-desktop/src/test/java/forge/ai/AITest.java`.

```java
List<RegisteredPlayer> players = ...;  // new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("A", null))
GameRules rules = new GameRules(GameType.Constructed);
Game game = new Game(players, rules, new Match(rules, players, "name"));
game.setAge(GameStage.Play);
game.getPhaseHandler().devModeSet(PhaseType.MAIN1, activePlayer);
game.getPhaseHandler().onStackResolved();
```

Cards: `Card.fromPaperCard(StaticData.instance().getCommonCards().getCard(name), owner)`,
`StaticData.instance().attemptToLoadCard(name)` first when loading lazily, then
`c.setGameTimestamp(game.getNextTimestamp())` and `owner.getZone(zone).add(c)`.

## 3. Casting with chosen targets

`PlayerControllerAi.playWithRollback(sa, chosen -> { chosen.resetTargets(); chosen.getTargets().add(target); })`
goes through the AI's real cast path (move to stack, pay costs, add) and rolls back if the cast
fails. Targets are `GameObject`s: `Player`, `Card`, or a `SpellAbility` on the stack
(`game.getStack().getSpellMatchingHost(card)`).

Used in `MagicStackIllegalTargetTest.aLegalTargetedCastStillWorksWithTheSafetyNet`.

## 4. Stack and triggers

`MagicStack` (forge-game/.../zone/MagicStack.java):

- `stack` is a `Deque`, new objects are `addFirst`-ed, so `iterator()` goes **top first**.
- Triggered abilities wait in `simultaneousStackEntryList` until
  `addAllTriggeredAbilitiesToStack()` puts them on the stack in APNAP order (CR 603.3b), calling
  `PlayerController.orderAndPlaySimultaneousSa` for each player. This is the hook for "order your
  triggers" choices.
- `resolveStack()` resolves the top object: fizzle check (`hasFizzled`), `AbilityUtils.resolve`,
  fires `GameEventSpellResolved(spell, hasFizzled, …)`, moves the card, `onStackResolved()`.
- One "resolve next" step = `resolveStack()`, `game.getAction().checkStateEffects(true)`,
  `addAllTriggeredAbilitiesToStack()`.

## 5. Events and log

`Game` has a Guava `EventBus`: `game.subscribeToEvents(obj)` with `@Subscribe` methods; events are
records implementing `GameEvent` with a visitor (`IGameEventVisitor`). There is also a ready
human-readable log: `game.getGameLog().getLogEntries(null)` (newest first, records
`GameLogEntry(type, message, sourceCard)`).

## 6. Player decisions

- `PlayerController` is abstract with ~113 decision methods.
- `PlayerControllerAi` decides everything itself; fine for the PoC, but it would make silent
  choices (plan, design decision 3).
- `forge-gui-desktop/src/test/java/forge/gamesimulationtests/util/PlayerControllerForTests.java`
  (841 lines) implements every method directly and throws on anything it does not expect
  ("Erring on the side of caution"). It is a better template for `ScriptedController`: start from
  `PlayerControllerAi` for mechanical choices (mana payment) and override every meaningful one to
  either read the scenario's recorded answer or suspend with `NEEDS_INPUT`.

## 7. Build

Forge's Maven build needs `wagon-ftp` and the full reactor. We instead compile the three modules'
sources from the submodule with Gradle (`forge-engine/build.gradle.kts`), mirroring their
`pom.xml` dependency lists. No resources to copy (the modules have no `src/main/resources`).
When moving the submodule, re-check those `pom.xml` files.

## 8. Phase 1 results (2 Nov 2026)

All four PoC tests pass (`PyromancerBoltCounterspellTest`, `FizzleAndDeathTriggerTest`), built
with `scripts/offline-build.sh` (plain `javac`, JDK 21 with `--release 17`):

- Forge's three engine modules compile from source in ~15 s with exactly the 15 libraries in
  `libs-offline.txt` (+ gson for later). Nothing else from Forge is needed.
- Lazy card database: 35,396 card names indexed from 34,134 files in ~5.2 s, total static data
  load ~7 s (cloud VM, 2 cores). Each scenario then runs in milliseconds.
- Pyromancer + Bolt + Counterspell: stack top first = Counterspell, Pyromancer trigger, Bolt.
  Result: Bolt countered, Elemental token, life unchanged. 20 runs give identical stack, zones,
  game log and event stream (card ids included).
- Bolt vs Unsummon: Bolt fizzles; `GameEventSpellResolved.hasFizzled() == true`, game log says
  "Lightning Bolt ability fizzles".
- Bolt on Doomed Traveler: after `resolveStack()` + `checkStateEffects` + `addAllTriggeredAbilitiesToStack`
  the death trigger is on the stack, then the Spirit token is created.

How a spell leaves the stack, as seen in the events:

| Case | Events |
|---|---|
| Resolves | `SpellResolved(hasFizzled=false)`, `CardChangeZone Stack→Graveyard`, `SpellRemovedFromStack` |
| Countered on resolution (all targets illegal) | `SpellResolved(hasFizzled=true)`, `CardChangeZone Stack→Graveyard`, `SpellRemovedFromStack` |
| Countered by a spell | `SpellRemovedFromStack`, `CardChangeZone Stack→Graveyard`, log `ZONE_CHANGE: Send countered spell to Graveyard`, **no** `SpellResolved` for it |

So the plan's "countered by a spell vs. countered on resolution" distinction is available from
the event stream without extra engine work.

Mana payment is done by `PlayerControllerAi` automatically (it tapped the right lands); fine for
now, but the scenario format should let the user say which permanents pay.

## Still to verify

- Startup time on Android (Phase 2).
- Whether `PlayerControllerAi` can be paused mid-decision cleanly (Phase 4).
- The Gradle build itself (needs Maven Central access: on a normal PC / in Android Studio).
