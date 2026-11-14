# Magic Stack Resolver — Implementation Plan

*Version 2.6 — 13 November 2026 (Phase 0–3 done, stack mode, Phase 4 decisions done, Phase 5 app written and compiled, not yet run on a device; see section 11). Based on the idea document of 23 October 2026, now targeting **Android**, with a **public release on Google Play** as the goal.*

## 1. Goal (unchanged)

The user describes a small scenario (battlefield, players, the casts/activations that built the stack, targets, modes, X), the app reconstructs the stack including the triggers Forge generates, resolves it with the real Forge rules engine, and shows a step-by-step log plus a structured final result. It is not a game client: no deckbuilding, no AI opponent, no combat UI.

Rules correctness comes from the Forge engine, never from an LLM or from hand-written rules.

## 2. What changed with the Android target

The original document leaned towards a web frontend plus a Java backend. For Android the better choice is to **run the Forge engine on the device**:

- Forge already ships an Android app (`forge-gui-android`, min SDK 26, Java 17 bytecode, card scripts packed as `cardsfolder.zip` in the APK assets). `forge-core`, `forge-game` and `forge-ai` therefore already run on Android's runtime.
- On-device means offline use, no server costs, no latency, and no server-side GPL question.
- The engine stays a plain JVM library, so all engine work and tests happen on the desktop JVM first, which is fast to iterate on, and the Android app simply wraps the same module.

Consequence: the app must be distributed under **GPL-3.0** (it links Forge code). Plan for an open-source app from day one. See 2.1 for what a public store release adds.

## 2.1 Publishing on Google Play: what it changes

The architecture stays the same; what changes is licensing, branding, business model and release engineering. These must be decided early because some are irreversible.

**Business model: the app must be free.** Wizards' Fan Content Policy forbids charging for access to fan content (no paid app, no paywalled features, no subscriptions, no mandatory registration). Ads, sponsorships and donations (Patreon, Ko-fi) are allowed as long as they do not block access and the sponsor does not harm Wizards. Scryfall's terms also forbid paywalling its data.

**GPL-3.0 is fine on Google Play**, but the whole app (UI included) must be open source, with source available for every published version. No closed-source "pro" edition is possible. Apple's App Store is a different story: GPL and Apple's terms are widely considered incompatible, and the Java engine would need a separate iOS toolchain. iOS is out of scope.

**Branding (Fan Content Policy + Play IP policy):**
- No Wizards logos, mana symbols as logo, or official card frames in the icon or store graphics.
- The app name must not suggest an official product. Avoid "Magic", "MTG" or "Gatherer" in the name; mention "for Magic: The Gathering" only descriptively in the store description.
- Include the required Fan Content disclaimer (unofficial fan content, not approved or endorsed by Wizards, © Wizards of the Coast LLC) in the About screen and the store listing, using the policy's exact template.
- Wizards can revoke fan-content permission at any time. Optionally ask Wizards for written approval before launch.

**Card images and data:**
- Do not bundle card images. Fetch them from Scryfall on demand, cache them, never crop off the artist/copyright line, never alter or watermark them, and respect the rate limit (50–100 ms between requests).
- Forge's card scripts (already GPL, distributed by Forge for years) supply rules and names offline.

**Google Play requirements (checked 2 Nov 2026):**
- New apps and updates must target **API 36 (Android 16)** since 31 Aug 2026.
- New personal developer accounts need a **closed test with at least 12 testers opted in for 14 continuous days** before production access. Recruit testers early (MTG playgroup, local store, r/mtgrules).
- Android App Bundle (AAB), Play App Signing, a privacy policy URL, the Data safety form, and a content rating questionnaire.
- `applicationId` (package name) is **permanent** once published: choose it, and the app name, in Phase 0.

**Public users raise the quality bar:**
- A wrong ruling shown to thousands of players is a reputational risk. Every result screen shows "Result computed by the Forge rules engine; report a wrong result", and the report button exports the scenario JSON plus engine version.
- Detect and flag cards Forge does not support or scripts incompletely, instead of resolving them silently.
- New sets come out every few weeks to months: plan a release cadence that tracks Forge's card updates (pinned commit → golden tests → release).
- Privacy-friendly by default: no account, no analytics, crash reporting opt-in only. This keeps the Data safety form trivial.

## 3. What I verified in the Forge code (commit `07d4f918`, 2 Nov 2026)

| Finding | Where | Impact |
|---|---|---|
| A headless `Game` is created in tests with no GUI window: `FModel.initialize(...)`, `new Match(...)`, `new Game(players, rules, match)`, `phaseHandler.devModeSet(MAIN1, p)` | `forge-gui-desktop/src/test/java/forge/ai/AITest.java` | Answers question 1 of the original doc: yes, a Game can be built outside the UI. This is our PoC template. |
| Cards are put directly into zones (`addCardToZone`), tokens created, spells cast via `ComputerUtil.playStack(sa, ai, game)` or `game.getStack().addAndUnfreeze(sa)` | `AITest.java`, `MagicStackIllegalTargetTest.java` | The real cast path is reachable from code, so on-cast triggers (Young Pyromancer) should fire naturally. |
| `GameState` parses `…precast` and `…putonstack` keys and applies them per player | `forge-game/.../GameState.java` (l. 598–600, 955–975) | Useful for quick setup, but grouped per player, so **not** suitable for interleaved A→B→A sequences. Use explicit action replay instead. |
| `MagicStack` exposes `addAndUnfreeze`, `resolveStack`, `peek`, `freezeStack`/`unfreezeStack`, `addAllTriggeredAbilitiesToStack`, iterators | `forge-game/.../zone/MagicStack.java` | Enough to build "resolve next" (resolve the top object, then let triggers go on the stack). |
| `PlayerController` has **113 abstract methods** (all player decisions) | `forge-game/.../player/PlayerController.java` | We will not implement it from scratch: subclass `PlayerControllerAi` and override the decision methods that matter. |
| ~60 `GameEvent*` classes plus `IGameEventVisitor` (zone change, token created, damage, life, counters, spell resolved/removed, coin flip…) | `forge-game/.../event/` | Source for the step-by-step log, much better than a final-state diff. |
| `GameSnapshot` and an `undo` package exist | `forge-game/.../GameSnapshot.java`, `undo/` | Candidate for "step back" and "what if?" without replaying from scratch. |
| Forge tests use **TestNG** (not JUnit) | `forge-gui-desktop/src/test` | Use TestNG for engine tests to reuse Forge's patterns. |
| ~34,000 card script files; preference `LOAD_CARD_SCRIPTS_LAZILY` exists | `forge-gui/res/cardsfolder`, `AITest.java` | Load lazily on Android to keep startup acceptable. |

Not yet verified (must be tested): whether `FModel.initialize` can run without `forge-gui` desktop classes, how heavy startup is on a phone, and whether `PlayerControllerAi` can be paused mid-decision cleanly.

## 4. Architecture

```
┌──────────────────────────────────────────────────────────────┐
│ Android app (Kotlin, Jetpack Compose)                        │
│  card search · battlefield editor · action timeline ·        │
│  stack view · Resolve next / Resolve all · choice dialogs ·  │
│  event log · final summary · save/share scenarios            │
└───────────────▲───────────────────────────┬──────────────────┘
                │ ResolverEvent / Snapshot  │ Scenario / Answer
                │ (Kotlin data classes)     ▼
┌──────────────────────────────────────────────────────────────┐
│ :engine-bridge (Kotlin, Android)                             │
│  owns the engine thread, exposes Flow<ResolverState>,        │
│  suspend fun answer(choice)                                  │
└───────────────▲───────────────────────────┬──────────────────┘
                │                           │
┌───────────────┴───────────────────────────▼──────────────────┐
│ :resolver-core (pure Java 17, no Android deps)               │
│  ScenarioLoader   — JSON → Forge Game (players, zones,       │
│                     counters, tapped, damage, phase)         │
│  ActionPlayer     — replays cast/activate in order, so       │
│                     Forge generates the triggers             │
│  ScriptedController — extends PlayerControllerAi; answers    │
│                     from the scenario or suspends with       │
│                     NEEDS_INPUT                              │
│  StepRunner       — passes priority, resolves one object,    │
│                     runs SBA, collects new triggers          │
│  EventRecorder    — IGameEventVisitor → normalized log       │
│  ResultBuilder    — snapshots + summary JSON                 │
└───────────────▲──────────────────────────────────────────────┘
                │ Maven artifacts (pinned commit)
┌───────────────┴──────────────────────────────────────────────┐
│ Forge: forge-core · forge-game · forge-ai (+ minimal shims)  │
└──────────────────────────────────────────────────────────────┘
```

Also a `:resolver-cli` (JVM) module: `resolve scenario.json > result.json`, used for development and golden tests.

### Key design decisions

1. **The stack is the input** *(revised 3 Nov 2026)*. The app is a stack, not a game board: the user puts spells, activated abilities and triggered abilities directly on the stack ("stack mode", `put`), all costs already paid, sources not necessarily on the board, triggers entered by hand. The board is optional, for seeing the full outcome (permanents that react during resolution). "Board mode" (`cast`/`activate`, replaying casts so Forge adds the triggers) stays available. Later: when a spell is added in stack mode with a board, the app *suggests* the triggers a real cast would cause, one tap to add (option 3, not built yet).
2. **Questions by replay, not by pausing** *(revised 3 Nov 2026)*. When a decision is not answered by the scenario, the run stops with `needs_input` and a question; the answer is appended to `choices` and the scenario runs again from the start. Runs are deterministic and take milliseconds, so no engine thread has to be paused and resumed. (The Android app still runs the engine off the UI thread.)
3. **Explicit choices only.** The AI is never allowed to make a meaningful choice silently. Allowed defaults: "pass priority", "no responses", "yes to may-abilities only if scenario says so". Everything else becomes `NEEDS_INPUT`, and every answer is recorded in the scenario so runs are reproducible.
4. **Deterministic RNG**: seed stored in the scenario and in the result.
5. **Stable instance IDs**: scenario IDs (`pyro1`) mapped to Forge card IDs, used in every event and snapshot.
6. **Pinned Forge version**: Forge as a git submodule at a fixed commit. **Decided 2 Nov 2026:** Gradle compiles `forge-core`, `forge-game` and `forge-ai` straight from the submodule sources (`:forge-engine` module); no Maven step, and `forge-gui` is not needed at all. Upgrades are deliberate and gated by the golden tests.

## 5. Repository layout (proposed)

```
stack app/
├── plan.md
├── docs/idea-2026-10-23.md        (original idea document)
├── forge/                         (git submodule, pinned commit)
├── resolver-core/                 (Java 17 library + TestNG tests)
├── resolver-cli/                  (JVM command line runner)
├── scenarios/                     (golden scenarios: *.json + expected *.result.json)
├── android/
│   ├── app/                       (Compose UI)
│   └── engine-bridge/
├── build.gradle.kts / settings.gradle.kts
└── LICENSE                        (GPL-3.0)
```

## 6. Result statuses and data contract

Result status values: `resolved`, `needs_input`, `invalid_scenario`, `unsupported`, `incomplete_information`, `engine_error`.

The scenario JSON from section 7 of the idea document is kept as a starting point, with these additions: `forgeCommit`, `rngSeed`, `choices` (pre-recorded answers keyed by decision id), and per-card state (`tapped`, `counters`, `damage`, `summoningSick`, `attachedTo`, `faceDown`, `transformed`). The result contains `events[]` (from `EventRecorder`), `snapshots[]` (stack + zones after each step) and `summary`.

## 7. Phases

### Phase 0 — Setup and reconnaissance (≈ 2–3 days)
- [ ] Choose the app name and the permanent `applicationId`; check the name is free on Google Play and does not use Wizards trademarks. *(Deferred to before the first Play upload; code uses the placeholder package `stackresolver.*`.)*
- [x] Create a public GitHub repository (GPL-3.0) for the app: `ALive95/mtg-stack-developer`.
- [x] Init git repo in this folder; add Forge as a submodule at the pinned commit.
- [x] Build `forge-core`, `forge-game`, `forge-ai`: compiled from source (Gradle module, or `scripts/offline-build.sh` with plain `javac`); Maven not needed.
- [x] Confirm the headless test path works: our own Phase 1 tests cover it (Forge's test lives in `forge-gui-desktop`, which we don't build).
- [x] Find the minimal init: `FModel.initialize` is not needed; `ForgeBootstrap` loads language, types, `StaticData` and AI profiles directly. No `HeadlessGui` stub.
- [x] Read `MagicStack.resolveStack`, `PlayerControllerAi`, `PlayerControllerForTests`. *(Still to read: `PhaseHandler.mainLoopStep`, Puzzle mode loader, issue #11772.)*

**Deliverable:** `docs/forge-api-notes.md` listing the actual calls and dependencies. ✅

### Phase 1 — JVM proof of concept (≈ 1 week) — GO/NO-GO gate
- [x] TestNG test in `resolver-core`: A has Young Pyromancer; A casts Lightning Bolt at B; Pyromancer trigger goes on the stack automatically; B casts Counterspell on Bolt.
- [x] Assert stack order (Counterspell, trigger, Bolt), then resolve: Bolt countered, A gets a 1/1 red Elemental, B stays at 20, both instants in graveyards.
- [x] Capture the `GameEvent` stream and print it.
- [x] Run 20 times: identical output.
- [x] Add two more scenarios: a target becoming illegal (Bolt vs Unsummon), and a death trigger (Bolt on Doomed Traveler).

**Result (2 Nov 2026): GO.** All four tests pass with ~150 lines of glue. **Go if** this works with a modest amount of glue code. **No-go fallback:** drive Forge's Puzzle mode runner, or evaluate XMage's engine.

### Phase 2 — Android feasibility spike (≈ 3–5 days) — second gate
Done early because it is the second biggest risk.
- [x] Minimal Android app (no real UI) that bundles `resolver-core` + Forge jars + `cardsfolder.zip` and runs the Phase 1 scenario, showing the log as text.
- [x] Build it with `targetSdk = 36` from the start. *(AAB not built yet.)*
- [x] Measure: download size, cold start / card DB load time with lazy loading, memory, time per scenario (emulator, API 34). *(Still to do: a real mid-range phone and an API 26–28 device.)*
- [ ] Check desugaring / unsupported Java APIs on API 26–28 (`Stream.toList`, `List.copyOf` are used by Forge and by us).

**Targets:** card DB ready < 5 s, scenario resolved < 1 s, APK < 150 MB. If startup is too slow: load only the cards in the scenario, or pre-index.

### Phase 3 — Scenario format and CLI (≈ 1–2 weeks)

**Design principles (agreed 3 Nov 2026):**

- **The user describes the stack, not the mana.** The action list is the order in which things were put on the stack; Forge adds the triggers in between. Spells and abilities are cast through Forge's "without paying its mana cost" path (`SpellAbility.copyWithNoManaCost()`, the one cascade uses), which still counts as casting, so cast triggers (Young Pyromancer, magecraft) fire. No lands are needed unless they matter to the scenario.
- **Ask only what matters, always with a default.** Three kinds of input:

| When | Examples | Default |
|---|---|---|
| When a card is added, required | modes, X (asked as soon as a card with X in its cost is added) | none |
| When a card is added, usually given | targets | generic "target creature/permanent" or "target player" when the target does not matter (e.g. Brain Freeze when counting magecraft triggers) |
| When a card is added, optional | kicker and other optional costs, Sunburst/Converge/Adamant colours, the object paid for a non-mana cost | not kicked; cost paid with "something unspecified" |
| During resolution (Phase 4) | trigger order, may-abilities, "counter unless pays" (Mana Leak), choose card/colour | asked when it comes up, with a "use default" button |

- **Costs were paid before the described stack.** Non-mana costs default to paid, with nothing left behind (if the sacrifice had caused a death trigger, it would already be on the stack). The app asks only when the card's script refers to the paid object (`Sacrificed$`, `Discarded$`, `Exiled$`, …: Fling yes, Deadly Dispute no) or when the user wants to name it; a named object makes Forge generate its own triggers (e.g. a death trigger above Deadly Dispute).
- **Generic targets:** "target player" = the caster's opponent; "target creature/permanent" = a blank placeholder with no abilities, controlled by the opponent, added only to be targeted (always a legal target). If the placeholder ends up mattering (it dies and causes a trigger, something counts it), the result warns that it may depend on the real target.
- **Every answer is recorded as `given` or `defaulted`**, and the result lists the assumptions ("Assumed: the sacrificed permanent had no relevant abilities").

**Tasks:**

- [x] Versioned JSON format (`stack-scenario/1`): players, `turn`, `prelude`, `actions`, `choices`, `expect`. It is also the save, share and bug-report format, so it already carries Phase 4's `choices`. *(`choices` is accepted but not used yet. Reference: `docs/scenario-format.md`.)*
- [x] Hand-written validator over gson, errors with a JSON path (`actions[1].targets[0]: unknown instance "bolt2"`), in three layers: structure → meaning (ids unique, references resolve, cards exist) → engine legality (`invalid_scenario` with Forge's reason). Unknown fields get "did you mean". *(Still to do: `scenario.schema.json` for editors and the Kotlin side.)*
- [x] `ScenarioLoader`: players, life, zones, per-card state (tapped, counters, damage, summoningSick, attachedTo, faceDown, transformed, controller ≠ owner), phase/active player, tokens. Unknown library/hand slots filled with a blank "Unknown Card" (default library: 40 of them). One that reaches the battlefield or the stack → `incomplete_information`; one milled or discarded → an assumption.
- [x] Prelude: actions run and resolved before the scenario, log hidden, for history that is hard to model as state (storm count, "a creature died this turn", a pump spell that already resolved).
- [x] Card lookup: case- and accent-insensitive, "did you mean" suggestions from the card name index (overlay adds `getLookupKeys()`). One `face` field for all multi-face cards: a face name, or `front`/`back`/`adventure`/`left`/`right`. *(Set code not supported yet; printing only.)*
- [x] `ActionPlayer`: free cast/activate (a copy of the spell ability with the mana removed from its cost, cast through our own version of Forge's AI cast path); ability chosen by text fragment or index (errors list the abilities); targets as instance ids, card names, players, `@actionId`, `stack:pyro1` / `stack:1`, or generic `?`, `?player`, `?creature`, …; X, modes, kicker, alternative costs (`alt`); non-mana costs per `CostPolicy`; `{"resolve": n}` steps. *(Not yet: multikicker, damage divided among several targets, Sunburst/Converge/Adamant inputs, buyback/entwine as options. Answers are not yet marked given/defaulted one by one: defaults are listed in `assumptions`.)*
- [x] Thin logging subclass of `PlayerControllerAi` (`RecordingController`, plus the targets the AI picks for triggers and copies): every leftover AI decision goes to `result.aiDecisions[]`; `--strict` fails on them. Phase 4 turns each into `NEEDS_INPUT`.
- [x] `resolver-cli`: `resolve` (JSON, or `--text`), `validate`, `abilities "<card>"`, `search <text>`, `golden [--approve]`, `poc`.
- [x] 20 golden scenarios in `scenarios/` (all candidates below, plus Deadly Dispute, Fling with and without the sacrifice named, a misspelled card name and a sorcery cast with a spell on the stack), two tiers: an `expect` block of semantic assertions (must always pass) and an approved full snapshot `*.result.json` (differences shown on Forge upgrades, re-approved deliberately). Candidates: the three Phase 1 scenarios, Stifle on the Pyromancer trigger, kicked Burst Lightning, two-mode Kolaghan's Command, Banefire X=5, Bonecrusher Giant (Stomp, then Bolt the Giant), Fire // Ice, Mogg Fanatic, Bolt on a 2/2 with a +1/+1 counter and 1 damage, a stolen creature dying, Grapeshot after a two-spell prelude, Brain Freeze with a generic target + magecraft.

### Phase 4 — Step-by-step and choices (≈ 2 weeks)
- [x] `StepRunner.resolveNext()` / `resolveAll()` with snapshots between steps. *(Done in Phase 3: each step has `changes` and `stackAfter`, the base of "keep going".)*
- [x] Decisions become questions (`RecordingController` + `DecisionLog`): trigger order, may-abilities and optional triggers, choose cards/permanents/players, number, colour, type, modes of triggers, "unless pays", order of cards to library/graveyard, replacement-effect order, top/bottom, targets of triggers and copies. Unanswered → `needs_input` with a `question` (options, default = the AI's answer). `"decisions": "auto"` keeps the AI deciding. *(Not yet: a copied counterspell's target on the stack, dividing damage, X chosen during resolution.)*
- [x] Resume after an answer: answers go in `choices` (in order) and the scenario is replayed; `"default"` delegates one answer to the AI; leftover answers give a warning.
- [ ] Normalized event messages (human-readable English first, Italian later).
- [x] Distinguish "countered by a spell" from "countered on resolution (illegal targets)". *(Done in Phase 3: step `outcome` and `removedFromStack`.)*
- [ ] `incomplete_information` when an effect touches unknown hidden zones (library, hand).

### Phase 5 — Android UI (≈ 3–4 weeks)
*UI direction (4 Nov 2026, from the user): the main screen is a visual stack of real card images (Scryfall). A search bar at the bottom finds a card and lists everything from it that can go on the stack (the spell itself, each activated ability, each trigger; mana abilities shown but not addable). Tapping one puts the card on top of the stack, just above the search bar. Cards are dragged up and down to reorder. Mockup: the "Stack Resolver screens" design canvas.*

*Written 12–13 Nov 2026 (`docs/android-app.md`); compiled against the real AndroidX/Compose jars and the model tested on the JVM, but not yet run on a device.*

- [x] Card search over the local Forge card DB (offline, `CardCatalog.search`). Images via the Scryfall API, cached, never bundled. A found card can go on the stack as its spell (or a face, or an alternative cost such as flashback), any activated ability, or any triggered ability (`CardCatalog.info`).
- [x] Battlefield editor for players A/B: add cards, set tapped/counters/damage/controller, life, whose turn; known cards in hand, graveyard, exile. *(No libraries or unknown cards yet.)*
- [x] Target picker per targeting part: players, permanents on the board, cards in a graveyard/exile, stack objects below, "does not matter"; modes, X, kicker, paid objects the engine asks for; "Cast now" (cast for real, so the board triggers).
- [x] Visual stack (top at the bottom, long-press to drag), Resolve next (the step's changes on a card) / Resolve all, question sheets for `needs_input` (yes/no, order, pick one or several, engine default, take back an answer).
- [x] Final summary (life, created, moved, assumptions, warnings, engine decisions, game log); the engine's board after each step (`"boards": true`). *(Not yet: highlights of changed cards, temporary effects with duration.)*
- [x] Save scenarios locally (JSON files), export/import JSON, share via Android share sheet, open `.json` files; the current stack is kept between launches.
- [x] "Report a wrong result" (shares scenario + answers + steps + engine version), unsupported options shown disabled with the reason, About screen with the Fan Content Policy notice, GPL notice and Forge/Scryfall attribution, engine check page.
- [ ] Accessibility basics: TalkBack labels on the stack cards and search done; font scaling and a light theme not checked. Dark theme only.
- [ ] Run on a device: layout, gestures, Scryfall downloads, API 26–28. *(Emulator, API 34, done 14 Nov 2026; a real phone and API 26–28 not yet.)*

**Deliverable:** installable APK with the golden scenarios as built-in examples.

### Phase 6 — Robustness (ongoing)
- [ ] Grow golden scenarios: copies, storm, replacement effects, layers, protection, ward, board wipes with death triggers, simultaneous triggers, split second.
- [ ] Cross-check against judge rulings and the Comprehensive Rules; file upstream Forge bugs when found.
- [ ] CI (GitHub Actions): build, TestNG + golden scenarios on every commit and on every Forge upgrade. *(Workflow written 14 Nov 2026, `.github/workflows/android.yml`: tests + a signed test APK on a rolling `testing` pre-release; not run yet, needs a push and the signing secrets.)*

### Phase 7 — Release on Google Play
- [ ] Register a Google Play developer account early (identity verification takes time).
- [ ] Original icon and store graphics, store listing with descriptive "for Magic: The Gathering" wording and the Fan Content disclaimer.
- [ ] Privacy policy page (e.g. GitHub Pages), Data safety form, content rating.
- [ ] Closed test: at least 12 testers for 14 consecutive days; fix what they report.
- [ ] GPL-3.0 compliance: tag the source for every published version, license and Forge attribution in the app.
- [ ] Optional: contact Wizards for written approval; optional donations link (never gating features).
- [ ] Also publish on GitHub Releases and, if feasible, F-Droid (it suits a GPL app and builds from source).
- [ ] Release process: Forge upgrade → golden tests → closed track → production.

## 8. Main risks

| Risk | Mitigation |
|---|---|
| Forge init depends on GUI/desktop classes | Stub `IGuiBase`; copy how `forge-gui-android` initializes. |
| Pausing the AI controller mid-decision is fragile | Engine on its own thread, blocking queue; start with few overridden methods and expand. |
| Slow startup / high memory on phones | Lazy card loading, load only needed cards, measure in Phase 2. |
| Forge API changes on upgrade | Pinned submodule, golden tests gate upgrades. |
| Engine bugs on edge cases | Show "engine result" clearly, link to Forge issue, never fake a result. |
| Hidden information makes results non-unique | `incomplete_information` / `needs_input` instead of guessing. |
| Takedown by Wizards or Google (trademark/IP complaint) | Free app, original name and icon, disclaimer, no bundled images; source on GitHub so users can still build it. |
| Wrong rulings damage trust and ratings | Clear engine attribution, report button, golden tests, flag unsupported cards. |
| Play's 12-tester closed test delays launch | Recruit testers during Phase 5. |

## 9. Beyond the MVP

"Explain why" (link events to the trigger/rule that caused them), "What if?" with reordered stacks (via `GameSnapshot`), library of teaching scenarios, Comprehensive Rules references, natural-language → scenario draft (user confirms before running), multiplayer/Commander.

## 10. Immediate next steps

1. Build and run the Phase 5 app in Android Studio (`docs/android-app.md`, "State of this version"); fix what breaks on the device.
2. Then: trigger suggestions when a spell is added with a board (option 3), libraries in the board editor.
3. Pick the app name and `applicationId` before the closed test (Phase 7).

## 11. Progress log

**2 Nov 2026 — Phase 0 and Phase 1 done (GO).**
- Repo: `github.com/ALive95/mtg-stack-developer` (GPL-3.0), local checkout in `C:\dev\stack app`. Forge submodule pinned at `07d4f918`.
- Engine needs only `forge-core` + `forge-game` + `forge-ai` and 15 small libraries; no `forge-gui`. Good news for APK size.
- Lazy card DB load ~5 s (35k cards) on a 2-core VM; each scenario runs in milliseconds.
- Phase 1 tests pass: Pyromancer/Bolt/Counterspell (stack order, result, 20 identical runs), fizzle (Unsummon), death trigger (Doomed Traveler). The event stream distinguishes "countered by a spell" from "fizzled".
- Build environment: Claude's cloud workspace cannot reach Maven Central/Google Maven/Gradle, so it builds with `scripts/offline-build.sh` and jars from `libs-offline/` (downloaded once, SHA-1 checked). The Gradle build is untested until it runs on a normal PC / Android Studio.
- Open decisions: app name + `applicationId` (deferred); `ScriptedController` base (start from `PlayerControllerAi`, override every meaningful choice; `PlayerControllerForTests` as reference).
- Next: Phase 2 Android spike (needs Android Studio on the PC), or Phase 3 scenario format + CLI, which can continue in the cloud.

**2 Nov 2026 (evening) — Phase 2 code written, not yet built.**
- `android/app`: one-screen Compose app that unpacks the trimmed Forge resources (~23 MB asset) and runs the three Phase 1 scenarios, reporting APK size, load time, run times, heap, determinism; "Copy report" button.
- Scenario code moved to `resolver-core` (`poc/PocScenarios`), shared by tests, CLI and app.
- JVM check with the same trimmed resources: lazy load 3.0 s / 111 MB, eager 5.4 s / 318 MB, all scenarios pass.
- Versions: Gradle 8.14.3 (wrapper), AGP 8.12.0, Kotlin 2.2.10, Compose BOM 2025.08.00, compileSdk/targetSdk 36, minSdk 26.
- Next: first build in Android Studio on the emulator (`docs/android-spike.md`).

**3 Nov 2026 — Phase 2 done: GO.** (details in `docs/android-spike.md`)
- First Android build on the emulator (Pixel 3a, API 34). All three scenarios pass and are deterministic. APK 26 MB (release), heap < 75 MB.
- Card database load: 239 s at first (Forge's "lazy" mode parsed all 34k scripts) → fixed with a prebuilt card name index (small Forge patch kept as an overlay, `forge-engine/OVERLAY.md`, to be proposed upstream). Release + AOT-compiled: 5.8 s total, 85% of it Forge's editions. Scenarios 0.05–0.3 s.
- Mitigations for startup, for Phase 5: load in the background at app start, ship a Baseline Profile, precompute editions only if still needed.
- Lessons: debug builds are ~15× slower than release for this code; Windows Git checks out CRLF (overlay check ignores line endings); `git status` over the desktop link is slow because of the Forge submodule (`submodule.forge.ignore=all` set locally).
- Still to check: API 26–28 emulator, a real phone.

**3 Nov 2026 — Phase 3 design agreed** (section 7, Phase 3): no mana in the format (free casting via `copyWithNoManaCost`), X asked when the card is added, non-mana costs default to paid and are asked only when the script uses the paid object, generic default targets, every answer recorded as given/defaulted and shown as an assumption.

**3 Nov 2026 — Phase 3 implemented** (details in `docs/scenario-format.md`).
- `resolver-core`: `scenario/` (format, parser, validator), `engine/` (`ScenarioLoader`, `ActionPlayer`, `CostPolicy`, `RefResolver`, `StepRunner`, `RecordingController`, `SyntheticCards` for unknown cards and placeholder targets), `Resolver` (scenario JSON → result JSON `stack-result/1`), `ExpectChecker`, `Golden`, `Abilities`.
- Results: status, problems with JSON paths, assumptions, warnings, AI decisions, stack after each action, stack before resolving, each resolution step, final board, changes, game log and events with scenario ids.
- 20 golden scenarios with `expect` blocks and approved snapshots (`*.result.json`); TestNG: 30 tests pass (offline build). Each scenario runs in milliseconds.
- Costs that involve no choice are paid (Mogg Fanatic sacrifices itself, life payments); choice costs are skipped unless named; "the effect uses the paid object" is detected from the card script (Fling yes, Deadly Dispute no).
- The Gradle build and the Android app were not run in this session: run `gradlew :resolver-core:test` once on the PC. `resolver-core` now depends on gson (`api`).
- Next: Phase 4 (`NEEDS_INPUT` questions instead of AI decisions, resuming with answers), or the Phase 2 leftovers (API 26–28 emulator, real phone).

**3 Nov 2026 (later) — stack mode.** Decided with the user: the app is a stack, not a board. New `put` action: a spell, an activated ability (`"ability"`) or a triggered ability (`"trigger"`) goes straight on the stack, as already cast/activated: no costs paid, no triggers fired while putting it (Forge's triggers are switched off for that moment), source outside the game unless it is on the board. Board mode (`cast`/`activate`) stays. Triggers that refer to what triggered them ("that spell's controller") are refused in stack mode for now (`unsupported`). Each resolution step now reports its own `changes` (tokens, life, zone moves, draws as "2 unknown cards: library → hand"). 25 golden scenarios (new: stack-mode Bolt + Pyromancer trigger, Mogg Fanatic ability, Counterspell + Stifle on a trigger, and the Deadly Dispute / Academy Manufactor / Reckless Fireweaver example in both modes); 36 tests pass. Forge overview for contributors: `docs/forge-overview.md`.

**3 Nov 2026 (evening, autonomous session) — Phase 4: decisions become questions.** Every real choice during resolution goes through `DecisionLog.decide`: the next answer in `choices`, or a question (`needs_input`, with options and the AI's default), or the AI (`"decisions": "auto"`). Choices with one possible outcome are not asked (identical triggers, identical or unknown cards). Targets of triggers and copies are asked too, and a different answer re-targets the object on the stack. Found and fixed: Forge's AI modifies the lists it is given (discard, trigger ordering), so the options are copied before asking it. 32 golden scenarios (new: trigger order asked / answered, Mana Leak paid / not paid, discard choice, `"default"`, `auto` mode; Grapeshot copies and Brain Freeze now answered), 43 tests pass. Not done: faster PC startup (prebuilt name index for the plain cardsfolder); a re-targeted copy's stack text is generic ("deals 1 damage to any target").

**12–13 Nov 2026 (autonomous session) — Phase 5: the app.** The spike screen is replaced by the app of the design canvas (details and a test checklist in `docs/android-app.md`).
- Engine API for the app: `CardCatalog.search` (ranked name search) and `CardCatalog.info` (characteristics and every stack option with target specs, modes and their targets, X, kicker; mana abilities and unsupported triggers flagged); CLI `search` and `card`. `"options": {"boards": true}` adds the board before resolving and after each step. Stack mode: graveyard alternative costs (flashback, escape, ...) start in the graveyard, so the card is exiled (golden 33). 50 engine tests pass.
- App: visual stack with drag to reorder, search with all options per card, item sheet (controller, "Already cast"/"Cast now", abilities activated from the board, modes, X, kicker, targets incl. graveyard cards, paid objects), board editor (battlefield, hand, graveyard, exile), step-by-step resolution with the step's changes, Resolve all, question sheets, summary, examples (golden scenarios as assets), save/open/share/import, report, About with the Fan Content notice, Scryfall images with a drawn fallback.
- The model is plain Kotlin (`model/`) and tested on the JVM against the real engine (16 TestNG tests, `gradlew :app:testDebugUnitTest`), including every golden scenario read into the editor and back.
- Verification: the cloud workspace has no Gradle/Android SDK access, so the app's Kotlin was compiled with Kotlin 2.2.10 + the Compose compiler against the AndroidX/Compose jars from the PC's Gradle cache (connected for this session). Not run on a device yet.
- Delivery: the commits are in `build/transfer/stack-update.bundle` on the PC and the files are already in the working tree (see the session summary for the two git commands).

**14 Nov 2026 (Claude Code on the PC, autonomous session) — device loop, life counter, table animation, photo import, code guide.** (work plan: `docs/workplan-2026-11-14.md`)
- Device loop: `scripts/device.sh` works in Git Bash (build, install, `ui`, `tap`, `drag`, `shot`, `burst`, `record`, `log`); fixed: Android Studio now bundles Java 25, too new for Gradle 8.14, so the script uses the JDK Android Studio runs Gradle with (JBR 21); `uninstall` and a hint when the signing key differs; quieter `log`. Phone testing: `docs/testing-on-phone.md` (USB, Wi-Fi, APK file, GitHub builds, Obtainium).
- Test builds: a testing signing key outside the repository (release builds use it when `STACK_KEYSTORE` and passwords are set); versionName `0.2.0-dev+<commit>` (About shows it); GitHub Actions workflow builds and tests on every push to `main` and publishes the APK on a rolling `testing` pre-release. Not run yet: needs the four secrets and a push.
- App: swipe a card off the stack to remove it, with Undo (targets restored). Life counter as the home screen (2–6 players, panels turned toward their players, ±1 / hold ±10, running total then history, new game, players and starting life, dice and coin, screen kept on), linked to the resolver (two seats as A and B, life totals in, "Apply to life counter" out). Resolution as an animation on a table (glow, fly to graveyard/battlefield, slash for countered on resolution, explode, shatter, dissolve, bounce, token pop, counting life; Resolve all plays in sequence; skip; speed normal/fast/off), driven by `model/StepAnimation.kt` (JVM-tested on golden scenarios). Photo import v1 (ML Kit OCR behind `TextReader`, `CardCatalog.matchTitle`, grouping in `model/PhotoCards.kt`, review screen; permanents to a battlefield, spells to the stack).
- Engine: comments only, plus a fix of a user-visible question text ("order cards0 going to …"); `CardCatalog.matchTitle`, `isTypeLineFragment`, `isPermanent` for the photo import.
- Code guide `docs/guide/00–07` and comments throughout `resolver-core`, `resolver-cli` and the app (comment-only commits checked by comparing the code with comments stripped).
- Verified on the emulator (Pixel 3a, API 34, release build) with screenshots and recordings in `build/device/`. Tests: 61 engine, 55 app, all passing. What is left: `docs/remaining-work.md`.
- Open: ML Kit vs. Tesseract (licence); push + GitHub secrets; a real phone; the photo import on real photos (and speed: tens of seconds on the emulator); more than two players in the engine (work plan, item 4 stretch).
