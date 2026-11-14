# 02. Forge

Forge is an open-source Magic: The Gathering rules engine written in Java. Ours is the only
code in the repository that decides what a Magic card does, and we do not write it: Forge does.
This chapter explains the parts of Forge that `resolver-core` uses, in the vocabulary of Forge,
so that chapter 03 (our code) reads easily.

It builds on two shorter documents that you can read first or after: `docs/forge-overview.md`
(a tour of the modules and the card script language) and `docs/forge-api-notes.md` (what we
verified about the API, with the `FModel` line numbers). Class names below are real; paths are
relative to `forge/` (the submodule) unless stated otherwise. Forge is large and its code is not
written for people who want to read it, so this chapter tells you where to look and what to
ignore.

## 1. What we use of Forge

Forge has many modules. We compile three of them from the submodule (chapter 01, section 4):

| Module | Contains | Our use |
|---|---|---|
| `forge-core` | The card database: reads card scripts into `CardRules`, editions, tokens (`StaticData`, `PaperCard`) | Yes |
| `forge-game` | The rules engine: `Game`, players, zones, stack, effects, costs, triggers, replacement and static abilities | Yes |
| `forge-ai` | The computer player (`PlayerControllerAi`), one decision method per kind of choice | Yes, as a base class |
| `forge-gui` and the GUI modules | Desktop and mobile apps, preferences, quest mode, deck editors | No |

The engine modules do not depend on the GUI modules (checked: no `forge.gui` import in them), so
we run the rules without any interface. What the GUI would normally set up before a game, we do
ourselves in `ForgeBootstrap` (section 12).

## 2. Cards are scripts

All cards (about 34,000) are small text files in `forge-gui/res/cardsfolder/<letter>/`. These
are the three cards of scenario 01, verbatim:

```
Name:Lightning Bolt
ManaCost:R
Types:Instant
A:SP$ DealDamage | ValidTgts$ Any | NumDmg$ 3 | SpellDescription$ CARDNAME deals 3 damage to any target.
```

```
Name:Counterspell
ManaCost:U U
Types:Instant
A:SP$ Counter | TargetType$ Spell | ValidTgts$ Card | SpellDescription$ Counter target spell.
```

```
Name:Young Pyromancer
ManaCost:1 R
Types:Creature Human Shaman
PT:2/1
T:Mode$ SpellCast | ValidCard$ Instant,Sorcery | ValidActivatingPlayer$ You | TriggerZones$ Battlefield | Execute$ TrigToken | TriggerDescription$ Whenever you cast ...
SVar:TrigToken:DB$ Token | TokenScript$ r_1_1_elemental | TokenOwner$ You
```

How to read them:

- Each line is `Prefix:content`. `A:` is an **ability** (`SP$` is a spell, `AB$` an activated
  ability), `T:` is a **trigger**, `R:` a replacement effect, `S:` a static ability, `K:` a
  keyword, `SVar:` a named piece other lines refer to.
- Inside a line, `Key$ Value` pairs are separated by `|`. The first pair names the **API**
  (`DealDamage`, `Counter`, `Token`): which Java class does the work when the ability resolves.
  These classes are in `forge-game/src/main/java/forge/game/ability/effects/` (`DealDamageEffect`,
  `CounterEffect`, `TokenEffect`, ... about 200 of them). Almost all of the rules knowledge lives
  there and in how scripts combine them.
- `ValidTgts$ Any` says what may be targeted; `ValidCard$ Instant,Sorcery` and
  `ValidActivatingPlayer$ You` say which spell cast triggers Young Pyromancer.
- `Execute$ TrigToken` means: when the trigger fires, the ability to put on the stack is the
  line `SVar:TrigToken:`. `DB$` ("drawback") marks an ability that is not cast by itself but
  is the effect of another thing. `SubAbility$` would chain a following effect.
- Tokens have scripts too (`forge-gui/res/tokenscripts/r_1_1_elemental.txt`).

A script is parsed into a **`CardRules`** (immutable: what the card is). A `CardRules` plus a
set and rarity form a **`PaperCard`**: the card as printed. Both live in `forge-core` and carry
no game state. `StaticData.instance()` is the global database of them.

Our code never parses scripts itself; it asks `CardLookup.find(name)`, which asks `StaticData`.

## 3. Game, Match, players

A `Game` (`forge.game.Game`) is one game in progress: its players, zones, the stack, the phase
handler, the event bus and the game log. Creating one takes:

- `RegisteredPlayer`: a player entering a match, with a `Deck` (we pass empty decks and place
  every card by hand) and a `LobbyPlayer` (the player's identity). Our `ScenarioLobbyPlayer`
  extends `LobbyPlayerAi`.
- `GameRules` (the game type, here `Constructed`) and `Match` (the series of games; we need only
  one, but the constructor wants it).

`new Game(registered, rules, match)` creates one in-game `Player` per registered player, by
calling `LobbyPlayer.createIngamePlayer`, which is where our controller is plugged in
(section 10). After that `game.setAge(GameStage.Play)` says the game has begun, so the rules
apply as in a real game.

Code that works on a game usually starts from `game.getStack()`, `game.getAction()`,
`game.getPhaseHandler()`, `game.getTriggerHandler()` and `game.getPlayers()`.

**Phase and turn.** `PhaseHandler` knows whose turn it is and in which phase (`PhaseType`:
`MAIN1`, `COMBAT_DECLARE_ATTACKERS`, `END_OF_TURN`, ...). We never play a turn: we jump to the
phase the scenario names with the developer shortcut
`game.getPhaseHandler().devModeSet(phase, activePlayer)`. This matters for timing checks (a
sorcery needs an empty stack in a main phase) and for "this turn" effects.

## 4. Cards in a game: `Card`, zones

A `Card` (`forge.game.card.Card`) is a card inside one game: the **object** of the rules. It has
a numeric id chosen by Forge, an owner, a controller, a game timestamp (used to order
continuous effects), counters, damage, tapped state, and its current characteristics, which can
change (an animated land, a copy).

`Card.fromPaperCard(paperCard, owner)` creates one from a printed card. Tokens come from
`CardFactory.getCard(paperToken, owner, game)`. Cards with more than one face (double-faced,
split, adventure, modal) hold a `CardState` for each face, named by `CardStateName` (`Original`,
`Backside`, `Secondary`, `LeftSplit`, `RightSplit`, ...). `ActionPlayer` has to pick the right
face when casting.

**Zones.** `ZoneType` lists the zones: `Hand`, `Library`, `Graveyard`, `Battlefield`, `Exile`,
`Stack`, `Command`, and also `None` (outside the game). Each player has their own zones
(`player.getZone(ZoneType.Hand)`, `player.getCardsIn(zone)`); `game.getCardsIn(zones)` collects
across players.

There are two very different ways to put a card somewhere, and our code uses both on purpose:

- `zone.add(card)` simply puts it there. No rules, no events, no triggers. `ScenarioLoader` uses
  it to build the board ("this creature is already on the battlefield"), and `PutPlayer` uses it to
  keep a source card outside the game (`ZoneType.None`).
- `game.getAction().moveTo...` (`moveToStack`, `moveToGraveyard`, `exile`, `moveToHand`, ...)
  is the real thing: replacement effects are applied, zone-change events are fired and triggers
  (dies, enters the battlefield) can happen.

Because the setup uses `zone.add`, a creature put on the battlefield by a scenario does not
trigger "enters the battlefield": it was already there.

## 5. Spell abilities

`SpellAbility` (`forge.game.spellability.SpellAbility`) is Forge's one class for "something that
can be on the stack": a spell, an activated ability or a triggered ability. It holds:

- the **API** (`getApi()`, an `ApiType` such as `DealDamage`, `Counter`, `Token`, `Charm`) and
  the parameters from the script (`getParam`, `getMapParams`);
- the **host card** (`getHostCard()`): the card it comes from; the **activating player**
  (`getActivatingPlayer()`), who controls it on the stack;
- the **cost** (`getPayCosts()`, a `Cost`);
- the **targets**: `usesTargeting()`, `getTargetRestrictions()` (what is legal), `getTargets()`
  (what was chosen, a `TargetChoices`), `canTarget(object)`, `resetTargets()`;
- **sub-abilities** (`getSubAbility()`, a chain of `AbilitySub`): "deal damage, then draw a card".
  A **modal** spell (`ApiType.Charm`) keeps its modes as sub-abilities; choosing modes means
  linking the chosen ones into a chain (`CharmEffect.chainAbilities`).
- flags: `isSpell()`, `isActivatedAbility()`, `isTrigger()`, `isCopied()`, `getAlternativeCost()`
  (flashback, evoke, ...), `getCardStateName()` (which face).

A **triggered ability** on the stack is a `WrappedAbility`: a `SpellAbility` that wraps the
effect (built from the `Execute$` line) together with the `Trigger` that caused it and who
decides optional parts. `PutPlayer.trigger` builds one by hand for stack mode.

**Costs.** A `Cost` is a list of `CostPart` objects: `CostPartMana`, `CostSacrifice`,
`CostDiscard`, `CostTapType`, `CostExile`, `CostReturn`, ... `CostPayment` pays them, asking a
`CostDecisionMakerBase` (the "visitor") which objects to use. `CostPolicy` in our code subclasses
the AI's decision maker so that it can say "sacrifice exactly this card".

## 6. The stack

`MagicStack` (`forge.game.zone.MagicStack`) is the stack. Its entries are
`SpellAbilityStackInstance` objects, each wrapping a `SpellAbility`. Iterating it (it is
iterable) goes from the **top down**. The methods our code calls:

| Method | What it does |
|---|---|
| `add(sa)` | Puts the spell or ability on the stack. Does not itself run cast triggers (used by `PutPlayer`). |
| `freezeStack(sa)` / `addAndUnfreeze(sa)` | The real casting pair (used by `ActionPlayer`). While frozen, new objects wait; `addAndUnfreeze` adds the spell, which fires the "spell cast" events, and releases the triggers they caused into the waiting list. |
| `peek()`, `size()`, `isEmpty()` | The top entry and size. |
| `addAllTriggeredAbilitiesToStack()` | Moves waiting triggers onto the stack in the order of rule 603.3b: the active player's first, each player ordering their own through `PlayerController.orderAndPlaySimultaneousSa`. |
| `resolveStack()` | Resolves the top object (below). |
| `getSpellMatchingHost(card)` | The spell on the stack that comes from this card (used when a card is the target of a counterspell). |

`resolveStack()` in order: freeze the stack; take the top object; check whether it has
**fizzled** (`hasFizzled`: it targets, and every target is now illegal or gone); if not, run the
effect (`AbilityUtils.resolve(sa)`, which calls the API's `*Effect` class); fire the
`GameEventSpellResolved` event (with `hasFizzled`); move the card to its next zone (graveyard
for an instant, battlefield for a permanent); remove the entry; unfreeze.

**One step of our resolver** is therefore three Forge calls, in this order (`StepRunner`):

1. `game.getStack().resolveStack()`
2. `game.getAction().checkStateEffects(true)`: state-based actions (section 8)
3. `game.getStack().addAllTriggeredAbilitiesToStack()`: triggers caused by 1 and 2 go on the stack

## 7. Triggers, replacement effects, static abilities

All three are parts of cards (or of effects) that react to the game rather than being cast.

**Triggers** (`forge.game.trigger`). `TriggerHandler` receives every game event as
`runTrigger(TriggerType, parameters, ...)`. A trigger whose `Mode$` matches the event and whose
conditions hold (`ValidCard$`, `TriggerZones$`, ...) is queued: `runWaitingTriggers` turns the
waiting `Trigger`s into `WrappedAbility`s in `MagicStack`'s waiting list. Nothing is on the stack
yet; `addAllTriggeredAbilitiesToStack` (section 6) does that. This split is what lets the engine
collect all triggers caused by one event and ask the players to order them.

`TriggerHandler.setSuppressAllTriggers(true)` makes the handler ignore every event. `PutPlayer`
uses it around the calls that move cards for stack mode, because "what this would have
triggered" has already happened in the situation the user describes.

**Replacement effects** (`forge.game.replacement`). "If X would happen, instead Y": Academy
Manufactor turning one Treasure into three tokens. `ReplacementHandler` is consulted before an
event happens (token creation, zone change, draw, damage), and may change or cancel it. When
several apply to the same event, the affected player chooses the order
(`PlayerController.chooseSingleReplacementEffect`). We never call this directly; it happens inside
Forge's actions.

**Static abilities and layers** (`forge.game.staticability`). Continuous effects: anthems, "can't
attack", cost changes. `game.getAction().checkStaticAbilities()` recomputes all of them; it runs
as part of ordinary actions and our code calls it once after adding a placeholder permanent, so
that the new card's types and abilities are current when we ask whether it is a legal target.

## 8. State-based actions

`game.getAction().checkStateEffects(true)` applies the state-based actions of rule 704
repeatedly until nothing changes: a creature with lethal damage or toughness 0 dies, a player at
0 life loses, the legend rule, auras falling off, +1/+1 and -1/-1 counters annihilating, and so
on. Deaths may queue triggers, so it is run both before and after the triggers are moved to the
stack (`StepRunner.settle`).

## 9. Targets and choices

Targets are `GameObject`s: a `Player`, a `Card` (a permanent, or a card in a graveyard), or a
`SpellAbility` (a spell or ability on the stack). `Card` and `Player` are `GameEntity`s.
`SpellAbility.canTarget(object)` applies the script's `ValidTgts$` restrictions and the game
rules (hexproof, protection, correct zone).

Scenario references are turned into these objects by `RefResolver`; a card that is on the stack
and used as a target means "the spell it represents", which is a `SpellAbility`
(`MagicStack.getSpellMatchingHost`).

## 10. Player controllers

Every decision a player makes while the game runs (choose targets, pay costs, order triggers,
"do you want to?", which card to discard, which number, which colour, which of several
replacement effects first) is a method call on that player's **`PlayerController`**
(`forge.game.player.PlayerController`), an abstract class with over a hundred abstract methods, one
per kind of decision. The engine asks and waits for the answer.

- In the desktop app, a human controller shows a dialog.
- **`PlayerControllerAi`** (`forge-ai`) implements all of them with the computer player's logic,
  helped by `AiController` and a `*Ai` class per API.
- Our **`RecordingController`** extends `PlayerControllerAi`. For each decision that can matter
  to a person it asks the AI for its choice first, and then lets `DecisionLog.decide` use the
  scenario's answer, raise a question, or keep the AI's choice. Everything else stays the AI's
  (for example, which lands pay for a cost; the scenario does not model mana).

This is the seam where the app takes over from Forge. Because the answer is just a return value,
the app never has to pause Forge in the middle of a decision: it stops the run with an exception,
asks the user, and runs the scenario again from the start with the answer added.

## 11. Game events and the log

Forge reports everything that happens as `GameEvent` objects (about 60 kinds: `GameEventCardChangeZone`,
`GameEventPlayerLivesChanged`, `GameEventSpellResolved`, `GameEventSpellRemovedFromStack`,
`GameEventTokenCreated`, ...) sent through a Guava `EventBus`.
`game.subscribeToEvents(listener)` registers any object that has a `@Subscribe` method for
`GameEvent`; our `EventRecorder` is such an object. The events give us the "what changed"
information (a card moved from the stack to a graveyard, life changed) and how a spell left the
stack:

| Case | Events |
|---|---|
| Resolves normally | `SpellResolved(hasFizzled=false)`, `CardChangeZone Stack to Graveyard`, `SpellRemovedFromStack` |
| Countered on resolution (all targets illegal) | `SpellResolved(hasFizzled=true)`, then as above |
| Countered by a spell (Counterspell) | `SpellRemovedFromStack`, `CardChangeZone Stack to Graveyard`, **no** `SpellResolved` for it |

(From `docs/forge-api-notes.md`, section 8.) That is how `StepRunner.resolveNext` tells "fizzled" apart from
"countered by something else" without any rule knowledge of our own.

There is also a text log: `game.getGameLog().getLogEntries(null)` (newest first), the lines
shown in the result's `log`.

## 12. How `ForgeBootstrap` starts Forge without a GUI

Forge cannot create a game until its static data is loaded: card scripts, card types, languages,
token scripts, edition data and AI profiles. Normally `FModel.initialize` (in `forge-gui`) does
this together with a great deal that the engine does not need (preferences, themes, quest data,
deck generation). `ForgeBootstrap.initialize(resDir, loadCardsLazily, workDir)` repeats only the
necessary part, in this order (`docs/forge-api-notes.md`, section 1, lists the matching `FModel`
lines):

| Step | Forge call | Why |
|---|---|---|
| Language | `Lang.createInstance("en-US")`, `Localizer.getInstance().initialize(...)` | the engine formats some log and prompt texts through them |
| Card types | `FileSection.parseSections(TypeLists.txt)`, `CardType.Helper.parseTypes(...)`, `CardType.Constant.LOADED.set()` | types ("Creature", "Shaman") are not hard coded; a script cannot be parsed without them |
| Non-stacking keywords | `CardUtil.NON_STACKING_LIST.add(...)` from `NonStackingKWList.txt` | the engine consults this list when granting keywords |
| Image folders | `ImageKeys.initializeDirs(...)` | never used (no images), but some card code reads them, so they must not be null |
| Card index | `CardStorageReader.setFileIndexCache(...)`, `new CardStorageReader(cardsfolder, null, lazy)` | reads card scripts; in lazy mode only a name index is read at startup and a script is parsed on first use (this is where our overlay patch applies) |
| Tokens | `new CardStorageReader(tokenscripts, null, false)` | token scripts, loaded eagerly (few) |
| Static data | `new StaticData(cardReader, tokenReader, ..., editions, blockdata, ...)` | the global database; the constructor registers itself as `StaticData.instance()` |
| AI | `AiProfileUtil.loadAllProfiles(res/ai)`, `AiCardLists.configure(...)` | the AI personality files `PlayerControllerAi` consults |

All of Forge's data layer is static (singletons), so one process has exactly one data set, and
`ForgeBootstrap.initialize` does nothing on a second call. The `resDir` is Forge's `res` folder
(`forge/forge-gui/res` on the PC; on Android, the app unpacks the zip it ships in `assets` into
its private storage the first time it runs, in `EngineHost.start`). `ForgeBootstrap.TIMINGS`
records how long each stage took, which the "poc" command and the app's engine check print.

The card database holds the name of every card. With lazy loading, a card is parsed the first
time it is asked for: `StaticData.attemptToLoadCard(name)`, which `CardLookup.find` calls before
giving up.

## 13. Where each of our classes touches Forge

| Our class | Forge classes and calls |
|---|---|
| `ForgeBootstrap` | `StaticData`, `CardStorageReader`, `Lang`, `Localizer`, `CardType`, `ImageKeys`, `AiProfileUtil`, `AiCardLists` |
| `CardLookup` | `StaticData.getCommonCards().getCard`, `attemptToLoadCard`, `CardStorageReader.getLookupKeys` (our overlay), `getAllTokens` |
| `SyntheticCards` | `CardRules.fromScript`, `PaperCard`, `CardFactory.getCard` |
| `ScenarioLoader` | `Game`, `Match`, `GameRules`, `RegisteredPlayer`, `PhaseHandler.devModeSet`, `Card.fromPaperCard`, `Zone.add`, counters, `attachToEntity`, `checkStateEffects` |
| `ScenarioLobbyPlayer` | `LobbyPlayerAi.createIngamePlayer`, `Player.setFirstController` |
| `ActionPlayer` | `SpellAbility` (`canPlay`, targets, costs), `GameAction.moveToStack`, `MagicStack.freezeStack` / `addAndUnfreeze`, `CostPayment`, `GameActionUtil` (kicker and alternative costs), `CharmEffect.chainAbilities` |
| `PutPlayer` | `MagicStack.add`, `TriggerHandler.setSuppressAllTriggers`, `AbilityFactory.getAbility`, `WrappedAbility`, `CardCopyService.getLKICopy`, `GameAction.moveToGraveyard` / `exile` / `moveToHand` |
| `CostPolicy` | `Cost.copyWithNoMana`, `CostPart` types, `AiCostDecision` (subclassed) |
| `RefResolver` | `Card`, `Player`, `SpellAbility` as `GameObject`; `MagicStack.getSpellMatchingHost` |
| `StepRunner` | `MagicStack.resolveStack`, `GameAction.checkStateEffects`, `MagicStack.addAllTriggeredAbilitiesToStack`, `GameEventSpellResolved` |
| `RecordingController` | `PlayerControllerAi` (subclassed): about twenty of its decision methods |
| `EventRecorder` | `Game.subscribeToEvents`, `GameEvent` |
| `CardCatalog`, `Abilities` | `CardRules`, `SpellAbility`, `Trigger`, `TargetRestrictions`, `GameActionUtil.getOptionalCostValues` |

## 14. Reading Forge's code

- Start from a card script and find its API class: `A:SP$ Counter` is `CounterEffect`;
  `DB$ Token` is `TokenEffect`. Most "why did the engine do that?" questions end in an
  `*Effect` class.
- For "when does X trigger?" read the trigger's script line (`Mode$ SpellCast`) and find the
  `Mode` in `forge/game/trigger/Trigger<Mode>.java` and where `runTrigger(TriggerType.<Mode>`
  is called.
- For "in what order?" read `MagicStack` (the stack, `resolveStack`, trigger ordering) and
  `GameAction` (zone changes and state-based actions).
- Forge has a lot of code for graphics, networking and game modes. In the three engine modules
  you can ignore anything with `View`, `Trackable`, `Gui` or `Network` in its name; those are
  about presenting the game, not about rules.
- Forge's behaviour is the specification. If it looks wrong, do not "fix" it in our code:
  note the card, the scenario and what you expected, and flag it (to be reported upstream
  later).
