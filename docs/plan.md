# Magic Stack Resolver — Implementation Plan

*Version 2.1 — 2 November 2026 (Phase 0–1 done, see section 11). Based on the idea document of 23 October 2026, now targeting **Android**, with a **public release on Google Play** as the goal.*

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

1. **Action sequence is the internal model** (mode B of the original doc). The UI may offer a "stack editor", but it is translated into an ordered list of casts/activations. Triggers are never created by hand.
2. **The engine thread blocks, the UI never does.** Forge's loop runs on a dedicated thread; when `ScriptedController` needs a decision not provided by the scenario, it publishes a `NeedsInput(choiceSpec)` and waits on a queue; the UI answers through `answer()`.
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
- [ ] Minimal Android app (no real UI) that bundles `resolver-core` + Forge jars + `cardsfolder.zip` and runs the Phase 1 scenario, showing the log as text.
- [ ] Build it as an AAB with `targetSdk = 36` from the start.
- [ ] Measure: download size, cold start / card DB load time with lazy loading, memory, time per scenario on a mid-range phone (and on an older API 26–28 device).
- [ ] Check desugaring / unsupported Java APIs (Forge's own Android build is the reference: look at how `forge-gui-android` initializes `FModel` and its GUI interface).

**Targets:** card DB ready < 5 s, scenario resolved < 1 s, APK < 150 MB. If startup is too slow: load only the cards in the scenario, or pre-index.

### Phase 3 — Scenario format and CLI (≈ 1–2 weeks)
- [ ] JSON schema (versioned) + validator with clear error messages.
- [ ] `ScenarioLoader`: players, life, zones, per-card state, phase/active player, tokens.
- [ ] Card lookup: name + optional set code; handle split/MDFC/adventure faces.
- [ ] `ActionPlayer`: `cast`, `activate` (by ability index or description), targets referencing instances, players, or earlier actions; modes, X, kicker/alternative costs.
- [ ] `resolver-cli` and a first set of ~10 golden scenarios in `scenarios/`.

### Phase 4 — Step-by-step and choices (≈ 2 weeks)
- [ ] `StepRunner.resolveNext()` / `resolveAll()` with snapshots between steps.
- [ ] `ScriptedController`: override target, mode, order-of-triggers (APNAP/same controller), may-abilities, choose card/number/color, replacement-effect ordering. Unknown decisions → `NEEDS_INPUT`.
- [ ] Resume after an answer; record the answer into the scenario.
- [ ] Normalized event messages (human-readable English first, Italian later).
- [ ] Distinguish "countered by a spell" from "countered on resolution (illegal targets)".
- [ ] `incomplete_information` when an effect touches unknown hidden zones (library, hand).

### Phase 5 — Android UI (≈ 3–4 weeks)
- [ ] Card search over the local Forge card DB (offline). Images optional via the Scryfall API, cached, never bundled.
- [ ] Battlefield editor for players A/B: add cards, set tapped/counters/damage.
- [ ] Action timeline: "A casts X targeting Y", with a target picker by tapping cards/players/stack items.
- [ ] Stack view (top to bottom), Resolve next / Resolve all, choice bottom-sheets for `NEEDS_INPUT`.
- [ ] Event log with highlights of changed cards; final summary card (tokens, life, zone changes, counters, temporary effects with duration).
- [ ] Save scenarios locally (Room or JSON files), export/import JSON, share via Android share sheet.
- [ ] "Report a wrong result" (exports scenario + engine version, opens a GitHub issue or e-mail), unsupported-card warnings, About screen with Fan Content disclaimer, GPL notice and Forge/Scryfall attribution.
- [ ] Accessibility basics (TalkBack labels, font scaling) and dark theme; Play reviewers and users notice.

**Deliverable:** installable APK with the golden scenarios as built-in examples.

### Phase 6 — Robustness (ongoing)
- [ ] Grow golden scenarios: copies, storm, replacement effects, layers, protection, ward, board wipes with death triggers, simultaneous triggers, split second.
- [ ] Cross-check against judge rulings and the Comprehensive Rules; file upstream Forge bugs when found.
- [ ] CI (GitHub Actions): build, TestNG + golden scenarios on every commit and on every Forge upgrade.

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

1. Pick the app name and `applicationId`; set up the public repo and Forge submodule (Phase 0).
2. Write the Young Pyromancer TestNG test modeled on `AITest` (Phase 1).
3. Only after it passes, run the Android spike (Phase 2).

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
