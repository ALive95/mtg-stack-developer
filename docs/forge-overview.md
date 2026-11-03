# How Forge works (the parts we use)

A short tour of the Forge rules engine (commit `07d4f918`), to find your way around the code
and the card scripts.

## Modules

| Module | What it is | Used by us |
|---|---|---|
| `forge-core` | Card database: reads card scripts (`CardRules`), editions, tokens (`StaticData`, `PaperCard`) | yes |
| `forge-game` | The rules engine: game, players, zones, stack, effects, costs, triggers, replacements, statics | yes |
| `forge-ai` | The computer player: one decision method per kind of choice | yes (we subclass it) |
| `forge-gui*` | Desktop and mobile GUI, game modes, preferences | no |

## Cards are scripts

All ~34,000 cards are text files in `forge-gui/res/cardsfolder/<letter>/<name>.txt`, e.g.
`young_pyromancer.txt`:

```
Name:Young Pyromancer
ManaCost:1 R
Types:Creature Human Shaman
PT:2/1
T:Mode$ SpellCast | ValidCard$ Instant,Sorcery | ValidActivatingPlayer$ You | TriggerZones$ Battlefield | Execute$ TrigToken | TriggerDescription$ ...
SVar:TrigToken:DB$ Token | TokenScript$ r_1_1_elemental | TokenOwner$ You
```

| Prefix | Meaning | Example |
|---|---|---|
| `A:` | ability: `SP$` spell, `AB$` activated | Lightning Bolt: `A:SP$ DealDamage \| ValidTgts$ Any \| NumDmg$ 3` |
| `T:` | trigger; `Mode$` is the event (~200: SpellCast, ChangesZone, BecomesTarget, Attacks, ...) | Doomed Traveler: `T:Mode$ ChangesZone \| Origin$ Battlefield \| Destination$ Graveyard \| ValidCard$ Card.Self \| Execute$ TrigToken` |
| `R:` | replacement effect ("instead") | Academy Manufactor: `R:Event$ CreateToken \| ValidToken$ Clue,Food,Treasure \| ReplaceWith$ TokenReplace` |
| `S:` | static ability (anthems, cost changes, "can't") | |
| `K:` | keyword | `K:Flying` |
| `SVar:` | a named piece referenced by the others (`Execute$ TrigToken`), sub-abilities (`DB$`), AI hints | |

The word after `SP$` / `AB$` / `DB$` is the **API** (`ApiType`): `DealDamage`, `Draw`, `Token`,
`Counter`, `ChangeZone`, `Pump`, `Charm` (modal), ... Each API is a class in
`forge-game/src/main/java/forge/game/ability/effects/` (about 200) that does the work at
resolution. `SubAbility$` chains effects ("draw two cards *and* create a Treasure"). Most rules
knowledge lives in these effect classes and in how the scripts combine them.

## The engine

| Class (`forge-game/.../forge/game/`) | Role |
|---|---|
| `Game` | players, zones, `MagicStack`, phase, game log, event bus |
| `zone/MagicStack` | `add` puts a spell or ability on the stack (and fires "cast" triggers); `resolveStack` resolves the top object: fizzle check (all targets illegal), `AbilityUtils.resolve` runs the effects, the card moves to its next zone |
| `GameAction` | moves cards between zones (`moveTo`, `moveToStack`, `moveToGraveyard`, ...); `checkStateEffects` = state-based actions (lethal damage, 0 life, legend rule); `checkStaticAbilities` recomputes continuous effects |
| `spellability/SpellAbility` | a spell or ability: its API, parameters, costs (`cost/Cost`), targets, sub-ability chain |
| `trigger/TriggerHandler` | every event calls `runTrigger(type, params)`; matching triggers wait, then `MagicStack.addAllTriggeredAbilitiesToStack` puts them on the stack in APNAP order, each controller ordering theirs. A trigger on the stack is a `WrappedAbility` |
| `replacement/ReplacementHandler` | applies "instead" effects before the event (Manufactor turning one Treasure into three tokens) |
| `staticability/StaticAbility` | continuous effects and the layer system |
| `cost/*` | one class per kind of cost (`CostPartMana`, `CostSacrifice`, `CostDiscard`, ...); `CostPayment` pays them through a `CostDecisionMakerBase` |
| `player/PlayerController` | ~113 abstract methods, one per decision: targets, trigger order, modes, "you may", "unless pays", choose a card, ... |
| `event/GameEvent*` | ~60 events (zone change, damage, life, token, spell resolved, ...), sent through Guava's `EventBus` |

`forge-ai`'s `PlayerControllerAi` implements every `PlayerController` decision, with help from
`AiController` and one `*Ai` class per API (`forge-ai/.../ability/`). That is the seam where the
app takes over: `RecordingController` logs the AI's choices today; Phase 4 makes it ask the user.

## Example: Deadly Dispute with Academy Manufactor and Reckless Fireweaver

1. Deadly Dispute is cast (`MagicStack.add`); its cost sacrifices Doomed Traveler (`CostSacrifice`).
   The zone change fires the Traveler's `ChangesZone` trigger, which goes on the stack above
   Dispute.
2. The trigger resolves: `TokenEffect` creates the Spirit.
3. Dispute resolves: `DrawEffect`, then `TokenEffect` for a Treasure. The `CreateToken` event hits
   Manufactor's replacement, which creates a Treasure, a Clue and a Food instead.
4. Three artifacts entered: Fireweaver's `ChangesZone` trigger fires three times. All three go on
   the stack and resolve one by one (`scenarios/24-...`, `25-...`).

## Where our code plugs in

| Our class (`resolver-core`) | Forge it uses |
|---|---|
| `ForgeBootstrap` | the part of `FModel.initialize` the engine needs (`StaticData`, types, AI profiles) |
| `ScenarioLoader` | `Game`, `Player`, `Card.fromPaperCard`, zones |
| `ActionPlayer` (board mode) | our version of `ComputerUtil.handlePlayingSpellAbility`: modes (`CharmEffect`), targets, `CostPayment`, `MagicStack.addAndUnfreeze` |
| `PutPlayer` (stack mode) | `MagicStack.add` with `TriggerHandler.setSuppressAllTriggers`; triggers built as `WrappedAbility` from the card's `Trigger` |
| `StepRunner` | `resolveStack`, `checkStateEffects`, `addAllTriggeredAbilitiesToStack` |
| `RecordingController` | `PlayerControllerAi` |
