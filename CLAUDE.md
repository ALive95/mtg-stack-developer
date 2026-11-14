# Stack Resolver — notes for Claude Code

An Android app that builds a Magic: The Gathering stack and resolves it step by step with the
[Forge](https://github.com/Card-Forge/forge) rules engine, running on the phone. Owner: Lorenzo
(applied mathematician, hobby project, GPL-3.0, aiming for a free public release on Google Play).
He is learning the codebase: explain what you do and why, in plain words.

Read first: `docs/plan.md` (sections 4, 7 and the progress log in 11), `docs/android-app.md` (the
app), `docs/scenario-format.md` (the JSON the app sends to the engine). Current work items:
`docs/workplan-2026-11-14.md`.

## The one rule

**Rulings come from Forge, never from our code.** The app builds a scenario (JSON), the engine
resolves it and reports what happened. Never hand-code a Magic rule in the app or in
`resolver-core` to "fix" a result; if Forge is wrong, flag it (and file it upstream later).

## Layout

| Path | What |
|---|---|
| `forge/` | Forge, git submodule pinned at `07d4f918`. **Never edit it.** Patches go in `forge-engine/overlay` (see `forge-engine/OVERLAY.md`). |
| `forge-engine/` | Gradle module compiling Forge's `forge-core`, `forge-game`, `forge-ai` from the submodule, plus our overlay |
| `resolver-core/` | Pure Java 17, no Android: scenario JSON → Forge game → result JSON. TestNG tests. |
| `resolver-cli/` | Command line runner (`resolve`, `validate`, `abilities`, `card`, `search`, `golden`) |
| `scenarios/` | Golden scenarios (`NN-name.json`) and their approved results (`*.result.json`), also the app's built-in examples |
| `android/app/` | The app (Kotlin, Jetpack Compose). `model/` is plain Kotlin (no Android classes) and is unit-tested on the JVM against the real engine |
| `scripts/device.sh` | Build, install and drive the app on an emulator or phone with adb (see below) |
| `scripts/offline-build.sh` | Plain-`javac` build used in Claude's cloud sessions (no network there); not needed here |
| `build/transfer/` | Leftovers of the cloud sessions (bundles, jars); ignore |
| `plan.md` (repo root, untracked) | Lorenzo's copy of `docs/plan.md`; don't commit it. Edit `docs/plan.md` |

## Environment (Lorenzo's Windows PC)

- Shell: Git Bash. Android SDK: `C:\Users\loryl\AppData\Local\Android\Sdk` (from `local.properties`).
- JDK for Gradle: Gradle 8.14 runs on Java 17–24. Android Studio's bundled JDK is now Java 25 (too new);
  Android Studio itself runs Gradle with JBR 21 (`.gradle/config.properties`). In a shell:
  `export JAVA_HOME="/c/Users/loryl/.jdks/jbr-21.0.11"` (`scripts/device.sh` finds it by itself).
- `git status` is slow because of the Forge submodule; `submodule.forge.ignore=all` is set locally.
- Files are checked out with CRLF line endings; tools that compare hashes ignore line endings.

## Build and test

```
./gradlew :resolver-core:test                 # engine: ~50 TestNG tests incl. the golden scenarios
./gradlew :app:testDebugUnitTest              # app model against the real engine: ~16 TestNG tests
./gradlew :resolver-cli:run --args="resolve scenarios/01-pyromancer-bolt-counterspell.json --text"
./gradlew :resolver-cli:run --args="card \"Young Pyromancer\""     # what the app sees of a card
./gradlew :resolver-cli:run --args="golden"                        # check all golden scenarios
```

Run both test tasks before every commit. A golden scenario's approved result is only re-approved
(`golden --approve`) deliberately, after reading the diff.

**Release builds for testing.** The engine is ~15× slower in debug builds. The release build type
is signed with the local debug key (`android/app/build.gradle.kts`), so `installRelease` works on
the emulator and on phones. Use debug only when you need the debugger.

## Testing on a device (emulator or phone)

`scripts/device.sh` wraps adb for Git Bash (it sets `MSYS_NO_PATHCONV=1`, otherwise Git Bash
mangles `/sdcard/...` paths). The loop for every UI change:

```
scripts/device.sh emu                 # start the emulator (or plug in the phone / wifi-connect)
scripts/device.sh install             # build release, install, start
scripts/device.sh ui                  # list on-screen texts with their centre coordinates
scripts/device.sh tap 540 2210        # act: tap / longpress / swipe / drag / text / key back
scripts/device.sh shot after-tap      # screenshot -> build/device/after-tap.png, then Read it
scripts/device.sh log                 # app log + crash buffer: check after every run
```

- Look at the screenshot after each meaningful action; don't assume a tap worked.
- Coordinates are screen pixels; `ui` gives them (Compose exposes texts and `contentDescription`s
  to uiautomator; elements without either are invisible to it, so give important controls a
  `contentDescription` / `semantics { }`, which also helps TalkBack).
- Animations: `burst 8 name` takes screenshots in a row; `record 8` saves a video for Lorenzo.
- The first launch of a new build unpacks the Forge resources and loads the card database in the
  background (a banner under the header); wait for it (~6 s release on the emulator) before searching.
- Drag to reorder the stack is a long-press drag: use `drag`, not `swipe`.
- With the emulator and a phone both connected, prefix commands with `ANDROID_SERIAL=<serial>`.
- Do not change the device's animation scales: Compose animations follow them.

## Conventions

- Kotlin in the app, Java 17 in `resolver-core`/`resolver-cli`. Keep Android classes out of `model/`
  so it stays testable on the JVM; put new logic there (with tests in `android/app/src/test`) and
  keep composables thin.
- Comments: every file starts with a short header saying what it is for; every class and public
  function has a KDoc/Javadoc; non-obvious lines get a comment explaining *why*. Write for a reader
  who knows programming and Magic but not Android, Compose or Forge.
- Docs are plain English, specific, no marketing. Update `docs/android-app.md` when the app changes
  and add an entry to the progress log in `docs/plan.md` (section 11) at the end of a work session.
- Commits: small, one topic each, message style of the history: `App: ...`, `Engine: ...`,
  `Docs: ...`, `Build: ...`. Commit on `main`; **ask Lorenzo before pushing**.
- New dependencies: prefer none. Card images come from Scryfall at runtime (never bundled, never
  altered, rate-limited; see `images/CardImages.kt`). No analytics, no accounts.
- Branding: no Wizards logos/mana symbols as icons, no "Magic"/"MTG" in the app name (plan 2.1).
