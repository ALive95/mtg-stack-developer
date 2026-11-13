# Scenario format (`stack-scenario/1`)

A scenario describes what is on the stack, and optionally the board around it. The engine resolves
the stack one object at a time and reports what each step did. The same JSON is the CLI input, the
golden test, and later the app's save, share and bug-report format.

## Two ways to enter the stack

**Stack mode (`put`), the main one.** You enter the stack as it is now. Every object was already
cast or activated, so all costs are paid, and nothing is triggered by putting it there: if
something triggered, you put that trigger on the stack too. The source does not have to be on the
board, and the board can be empty.

```json
{
  "format": "stack-scenario/1",
  "players": [ { "id": "A" }, { "id": "B" } ],
  "actions": [
    { "put": "Lightning Bolt", "player": "A", "targets": ["B"] },
    { "put": "Young Pyromancer", "player": "A", "trigger": true }
  ]
}
```

**Board mode (`cast`, `activate`).** You build the board, then cast spells and activate abilities
for real, in order. The engine adds the triggers they cause (Young Pyromancer, Bonecrusher Giant
becoming a target, a creature sacrificed as a cost dying). This takes more steps, but nothing can
be forgotten.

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
  ]
}
```

Both can be mixed in one scenario, and a board can be given in stack mode too: its permanents
react to what happens during resolution (Academy Manufactor, Reckless Fireweaver in
`scenarios/25-...`).

Run a scenario with `resolver-cli resolve scenario.json --text`, or without `--text` for the JSON
result.

## Top level

| Field | Meaning |
|---|---|
| `format` | always `"stack-scenario/1"` |
| `name`, `description` | free text |
| `players` | exactly two for now |
| `turn` | `{ "active": "A", "phase": "MAIN1" }` (default: first player, main phase 1; also `MAIN2`, `UPKEEP`, `END_OF_TURN`, ...) |
| `prelude` | actions that happened earlier this turn; each is resolved completely and kept out of the log (storm count, "a creature died this turn") |
| `actions` | what was put on the stack, in order, plus optional `{ "resolve": 1 }` / `{ "resolve": "all" }` steps |
| `options` | `decisions`: `"ask"` (default: choices during resolution become questions) or `"auto"` (the engine's AI decides and the result lists its choices); `checkTiming` (default `true`: a sorcery cannot be cast with a spell on the stack); `strict` (default `false`: any choice left to the AI makes the status `needs_input`); `boards` (default `false`: the result also gives the board before resolving and after each step, as the app's board view uses) |
| `choices` | answers to the questions asked during resolution, in order (see "Decisions") |
| `rngSeed` | for anything random; default 0 |
| `expect` | checks on the result (see below) |

## Players and cards

```json
{ "id": "B", "life": 12,
  "battlefield": [ "Island",
                   { "id": "bears", "card": "Grizzly Bears", "counters": { "+1/+1": 1 }, "damage": 1, "tapped": true },
                   { "card": "Mountain", "count": 3 },
                   { "token": "r_1_1_elemental" },
                   { "id": "stolen", "card": "Doomed Traveler", "controller": "A" } ],
  "hand": [ "Counterspell", { "unknown": 3 } ],
  "graveyard": [], "exile": [],
  "library": [ "Island", { "unknown": 30 } ] }
```

- A plain string is a card name. Case and accents don't matter, a face name finds the whole card,
  and misspelled names get "did you mean" suggestions.
- `id` is optional: unnamed cards get readable ids (`mountain`, `mountain2`).
- Battlefield-only state: `tapped`, `counters`, `damage`, `summoningSick` (default false),
  `attachedTo`, `faceDown`, `transformed`, `controller` (if not the owner). Planeswalkers start with
  their printed loyalty.
- `{ "unknown": n }`: hidden cards (hand, library). The library is listed top first; if it is not
  given, it is 40 unknown cards. If an unknown card is put onto the battlefield or the stack, the
  status is `incomplete_information`. If one goes to a graveyard or exile (mill, discard), the run
  lists that as an assumption.

## Actions

```json
{ "put": "Lightning Bolt", "player": "A", "targets": ["B"] }
{ "put": "Mogg Fanatic", "player": "A", "ability": true, "targets": ["B"] }
{ "put": "Doomed Traveler", "player": "B", "trigger": "dies" }
{ "put": "Fling", "player": "A", "targets": ["B"], "costs": { "sacrifice": ["bears"] } }

{ "id": "a1", "player": "A", "cast": "Kolaghan's Command", "modes": ["discards", "2 damage"], "targets": [["B"], ["bears"]] }
{ "player": "A", "cast": "Bonecrusher Giant", "face": "Stomp", "targets": ["B"] }
{ "player": "A", "cast": "Banefire", "x": 5, "targets": ["B"] }
{ "player": "A", "cast": "Burst Lightning", "kicker": true, "targets": ["?"] }
{ "player": "A", "cast": "Think Twice", "from": "graveyard", "alt": "Flashback" }
{ "activate": "fanatic", "targets": ["B"] }
{ "activate": "Mogg Fanatic", "ability": "Sacrifice" }
{ "resolve": 1 }
```

- `put`: a card name or an instance id. With nothing else it is the spell. `"ability"` makes it an
  activated ability, and `"trigger"` a triggered ability. Both take `true` (the card's only one), a
  number (1-based, as `abilities` lists them) or a text fragment. A card named in `put` is not on
  the board: Mogg Fanatic's ability resolves with Fanatic already gone. Triggers that need to know
  what triggered them ("that spell's controller", "that creature") are not supported in stack mode
  yet: use board mode for those. `player` is required when the card is named.
- `cast`: an instance id, or a card name. A card name means the card in the caster's hand, or a
  new card there if there is none (use `from` for graveyard, exile, library). `player` is required
  when casting by name.
- `activate`: an instance id, or the name of a card on the battlefield. Pick the ability with
  `ability` (a text fragment, or its number); it is not needed when the card has only one.
- `face`: a face name, or `front`, `back`, `adventure`, `left`, `right`. Split cards need it.
- `alt`: an alternative cost (Flashback, Overload, Evoke, ...). In stack mode a cost that casts from a
  graveyard (Flashback, Escape, Disturb, Harmonize) puts the card in its owner's graveyard first, so
  it is exiled on resolution as the rules say.
- `modes`: mode numbers (1-based) or text fragments. The run lists the modes when they are missing.
- `x`: required as soon as the cost has X.
- `kicker`: `true`/`1`, or `2` for cards with two kickers.
- `targets`: one list per targeting part of the spell. A flat list is fine for a single target,
  or for one target each.
- `resolve`: resolve that many objects (or `"all"`) before the next action.

### Costs

In stack mode every cost is already paid. The only exception is when the effect uses what was paid
(Fling: "the sacrificed creature's power"): then `costs` must name it, the status is `needs_input`
until it does, and the named card is moved to where paying put it (graveyard, exile, hand, tapped).

In board mode mana is never paid either: the scenario describes the stack, not how it was paid for.
Other costs:

- Costs that involve no choice are paid: sacrificing or tapping the source itself, paying life,
  removing counters from the source.
- Costs that choose among objects ("sacrifice an artifact or creature") were paid before this
  stack. By default they are skipped, with nothing left behind, and the run lists the assumption.
  Name the objects in `costs` (`sacrifice`, `discard`, `exile`, `tap`, `return`) and they are
  paid for real, so their triggers (a death trigger) happen too.
- If the effect uses what was paid (Fling: "the sacrificed creature's power"), the status is
  `needs_input` until `costs` names it.

### References

| Reference | Means |
|---|---|
| `"B"` | a player |
| `"bears"` | an instance id; a card name works when only one card has it |
| `"@a1"` | the spell or ability that action `a1` put on the stack |
| `"stack:1"` | the stack object at that position (top = 1) |
| `"stack:pyro"` | the topmost stack object coming from that card, e.g. its trigger |
| `"?"`, `"?player"`, `"?creature"`, `"?artifact"`, `"?enchantment"`, `"?land"`, `"?planeswalker"`, `"?permanent"` | an unspecified target, when it doesn't matter: the opponent, or a blank placeholder permanent ("Unspecified Creature"). The run lists the assumption, and warns if the placeholder leaves the battlefield |

A spell card used as a target means the spell on the stack (`"targets": ["bolt"]` counters it).

## Decisions during resolution

Some choices only come up while the stack resolves:
- the order of a player's simultaneous triggers;
- "you may" (optional triggers, optional effects);
- choosing cards, permanents or players for an effect (what to discard, what to sacrifice, ...);
- a number, a colour, a creature type;
- the modes of a modal trigger;
- "unless its controller pays" (Mana Leak);
- the order of cards going to a library or graveyard;
- which replacement effect applies first;
- the targets of triggers and of copies (storm copies of Grapeshot).

By default each such choice stops the run with status `needs_input` and a `question`:

```json
"question": {
  "index": 0, "player": "A", "kind": "order triggers",
  "prompt": "Order your triggers: the first goes on the stack first, the last ends on top (resolves first)",
  "options": [ { "value": "1", "label": "trigger of Young Pyromancer [pyro]: ..." },
               { "value": "2", "label": "trigger of Guttersnipe [gutter]: ..." } ],
  "order": true, "default": ["2", "1"]
}
```

Answer it by adding to `choices` and running again. Runs are deterministic and take milliseconds,
so the scenario is simply replayed with the answers so far until the next question.

```json
"choices": [ ["pyro", "gutter"], "yes", "island", "default" ]
```

- An answer is an option `value`, a label (if unique), or the id in brackets in a label (`"pyro"`).
  `true`/`false` mean `"yes"`/`"no"`. Several values: a list. For `order` questions, all options
  in order.
- `"default"` lets the engine's AI answer that one (listed in `answers` with `"default": true`).
- "unless pays": mana is not modelled, so `"yes"` simply means it was paid.
- Choices with only one possible outcome are never asked: identical triggers (three Fireweaver
  triggers), discarding from a hand of identical or unknown cards, ...
- With `"options": { "decisions": "auto" }` nothing is asked: the AI decides, and the result lists
  its choices in `aiDecisions`.
- During the `prelude` the AI decides silently.

The result lists the answers it used in `answers`. Answers left over at the end produce a warning.

## Result (`stack-result/1`)

| Field | Meaning |
|---|---|
| `status` | `resolved`, `needs_input` (something must be chosen: X, modes, targets, a paid object, or a `question` during resolution), `invalid_scenario`, `unsupported`, `incomplete_information`, `engine_error` |
| `question`, `stackNow` | when stopped at a decision: the question (see "Decisions") and the stack at that moment |
| `answers` | the answers from `choices` that were used |
| `problems` | `{ path, message }`, the path points into the scenario (`actions[1].targets[0]`) |
| `assumptions` | defaults the run applied (unspecified targets, skipped costs, unknown cards moved) |
| `warnings` | e.g. the game ended, a placeholder target left the battlefield |
| `aiDecisions` | choices the engine's AI made (mode `auto`, or the few not asked yet, such as a copied counterspell's target on the stack) |
| `timeline` | the stack after each action |
| `stackBeforeResolving` | top first: `source`, `name`, `kind` (spell, ability, trigger, copy), `controller`, `text`, `targets` |
| `steps` | each resolution: what resolved, `outcome` (resolved, or countered on resolution because all targets were illegal), `removedFromStack` (countered by a spell, ...), `changes` (what this step did to the board) and `stackAfter`; with `"boards": true` also `board` (as in `final`). This is the app's "keep going": one step at a time |
| `boardBeforeResolving` | with `"boards": true`: the board once everything is on the stack (as in `final`) |
| `final` | life, battlefield (with power/toughness, counters, damage, tapped), hand, graveyard, exile, library size |
| `changes` | over the whole resolution: life deltas, cards created, cards that changed zone (unknown cards counted together, e.g. "2 unknown cards: A's library → A's hand" for a draw) |
| `log`, `events` | Forge's game log and event stream, with scenario ids |
| `expect` | `passed` and one entry per check |

### `expect`

`status`, `life` (`{"B": 17}`), `battlefield` / `hand` / `graveyard` / `exile` (`{"A": [names]}`, in
any order, without unknown cards), `stack` (source names before resolving, top first), `fizzled`,
`countered` (names), counts for `assumptions`, `warnings`, `aiDecisions`, `answers`, and
`question` (the kind of question the run stopped at, e.g. `"order triggers"`).

## Golden scenarios

`scenarios/*.json` are run by `GoldenScenariosTest` and `resolver-cli golden`. Each one must pass its
`expect` block and give the same result twice. If `<name>.result.json` exists, the result must also
match it exactly. After a deliberate change (a Forge upgrade), review the differences and re-approve
with `resolver-cli golden --approve`.

## CLI

```
resolve <scenario.json | -> [--text]   run a scenario
validate <scenario.json>               structure and references only (no card data)
abilities "<card name>"                ways to cast it, its activated and triggered abilities, in scenario terms
search <text>                          card names for a search box (exact, prefix, word, substring; typos)
card "<card name>"                     what the app knows about a card: characteristics and stack options
golden [folder] [--approve]            run the golden scenarios
poc                                    the Phase 1 scenarios with timings
options: --res <forge res folder> (or -Dforge.res=...), --eager
```

With Gradle: `gradlew :resolver-cli:run --args="resolve scenarios/01-pyromancer-bolt-counterspell.json --text"`.
Without Gradle: `scripts/offline-build.sh`, then `java -cp ... stackresolver.cli.Main ...` (see the script).
