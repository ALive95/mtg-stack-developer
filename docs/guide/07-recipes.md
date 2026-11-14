# 07. Recipes

Step-by-step procedures for the jobs that come up again and again, with the real files and
commands. They assume the earlier chapters: the layers (chapter 03 for the engine, 05 for the app),
the build (chapter 01) and Compose (chapter 04). Run all commands from `C:\dev\stack app` in Git
Bash. If `./gradlew` says `JAVA_HOME` is not set:

```
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"
```

(`scripts/device.sh` finds a suitable JDK by itself; see `CLAUDE.md`.) And remember the rule that
shapes every recipe: **rulings come from Forge, never from our code.** If a result looks wrong,
the fix is never a Magic rule written in the app or in `resolver-core`; flag it (and file it with
Forge later).

Contents:

1. Add a golden scenario
2. Add a sheet to the app
3. Add a field to the scenario format, end to end
4. Upgrade Forge
5. Make a release build or a test APK
6. Test on the emulator or a phone with `scripts/device.sh`

## 1. Add a golden scenario

A golden scenario freezes the engine's answer for a situation, so that a change in our code or a
new Forge version cannot alter it unnoticed (chapter 01 section 6; chapter 03 section 11). It is
also an example in the app (Menu, Examples) and an input of the app's editor round-trip test.

1. **Pick the situation and the cards.** Check the exact card names and what a card can put on the
   stack:

   ```
   ./gradlew :resolver-cli:run --args="search shock"
   ./gradlew :resolver-cli:run --args="card \"Shock\""
   ```

   (`card` prints what the app sees: each spell face, ability and trigger with its targets.)

2. **Write `scenarios/NN-name.json`**, with the next free number (`ls scenarios`: the last is
   33, so 34). Stack mode (`put`) states the stack as it is; board mode (`cast`, `activate`) casts
   for real so that triggers happen. The format is in `docs/scenario-format.md`. Example:

   ```json
   {
     "format": "stack-scenario/1",
     "name": "Shock kills Grizzly Bears",
     "description": "A has Shock on the stack, aimed at B's Grizzly Bears.",
     "players": [
       { "id": "A" },
       { "id": "B", "battlefield": [ { "id": "bears", "card": "Grizzly Bears" } ] }
     ],
     "actions": [
       { "id": "shock", "player": "A", "put": "Shock", "targets": ["bears"] }
     ],
     "expect": {
       "status": "resolved",
       "stack": ["Shock"],
       "graveyard": { "A": ["Shock"], "B": ["Grizzly Bears"] }
     }
   }
   ```

   The `expect` block holds the checks that must always pass, even after a Forge upgrade (status,
   life, cards per zone, the stack before resolving, `fizzled`, `countered`, the kind of
   question). Write them from what Magic's rules say, not from what the engine returns.

3. **Check its shape** (no card data needed, fast):

   ```
   ./gradlew :resolver-cli:run --args="validate scenarios/34-shock-bears.json"
   ```

4. **Run it and read the whole result:**

   ```
   ./gradlew :resolver-cli:run --args="resolve scenarios/34-shock-bears.json --text"
   ```

   The last block, "Expectations", must say `all passed`. More important: *read the steps.* Is it
   what the rules say? If not, you have found an engine problem: do not approve it. Note it, and
   keep the scenario out of `scenarios/` (or give it an `expect` that states the correct outcome,
   which then fails, until the problem is resolved upstream).

5. **Approve the result.** `golden --approve` writes `NN-name.result.json` for **every** scenario,
   not only the new one:

   ```
   ./gradlew :resolver-cli:run --args="golden --approve"
   git status scenarios/
   ```

   Only your two new files should appear (`34-shock-bears.json` and `34-shock-bears.result.json`).
   If an older `.result.json` shows as modified, something else changed the engine's answers:
   read `git diff scenarios/` and find out why before going on (never approve to make a red test
   green without understanding it).

6. **Run both test tasks.** `GoldenScenariosTest` makes one test per file in `scenarios/`, so the
   new scenario is picked up by itself: its `expect` block must pass, its result must equal the
   approved file, and two runs must be identical.

   ```
   ./gradlew :resolver-core:test
   ./gradlew :app:testDebugUnitTest
   ```

   The app's `ModelEngineTest.goldenScenariosSurviveTheEditor` reads the scenario into the editor
   and back, and checks it runs to the same status and exports to the same situation. If your
   scenario uses something the editor cannot show (a prelude, hands, ...) it is read-only in the app
   and this test accepts that.

7. **The app picks it up as an example** at the next build: `android/app/build.gradle.kts` copies
   `scenarios/*.json` (not the results) into the app's assets (`exampleAssets`), and
   `AppViewModel.examples()` lists them.

8. Commit the scenario and its result together: `Engine: golden scenario 34, Shock kills Grizzly
   Bears`.

To use a scenario in an app test, find it by its number prefix, as `StepAnimationTest.golden("01-")`
does.

## 2. Add a sheet to the app

A *sheet* is a panel that slides up over the main screen (chapter 05 section 5). Adding one means
adding state to open it, a composable that draws it, and a branch in the list of sheets. As an
example, a sheet that shows the engine's game log while resolving.

1. **State** in `AppViewModel.kt` (next to `showSummary`):

   ```kotlin
   /** The game-log sheet is open. */
   var showLog by mutableStateOf(false)
   ```

   Anything that must survive a rotation lives here, not in `remember` (chapter 04). If the sheet
   edits something, add the `fun setThing(...) = edit { ... }` functions next to the others, and
   if it needs a rule or a calculation put that in `model/` with a test, so the composable stays
   thin.

2. **The sheet** in `ui/Sheets.kt`, built on `Sheet(title, onClose) { ... }`:

   ```kotlin
   @Composable
   private fun LogSheet(vm: AppViewModel) {
       val r = vm.resolution ?: return
       Sheet("Game log", onClose = { vm.showLog = false }) {      // content is a Column
           r.result.log.forEach { Text(cleanEngineText(it), fontSize = 12.sp, color = Palette.Muted) }
           AccentButton("Close", Modifier.fillMaxWidth()) { vm.showLog = false }
       }
   }
   ```

   Colours come from `Palette`, buttons from `AccentButton`/`DangerButton`, selectable chips from
   `Chip`, two or three exclusive options from `Segment`, numbers from `Stepper`.

3. **The branch** in `Sheets(vm)` (same file, `ui/Sheets.kt:61`): the `when` picks the first
   condition that is true, so the position is the priority. A question must stay above everything:

   ```kotlin
   vm.showLog && r != null -> LogSheet(vm)
   ```

4. **Something to open it**: a menu entry in `MainScreen`'s `Header` (`item("Game log", { vm.showLog = true })`),
   or a link in an existing sheet.

5. **Reset it** where the state should end: `AppViewModel.backToEditing()` clears `showSummary`; do
   the same for yours so a stale sheet cannot open on the next run.

6. **Check it** on the emulator (recipe 6): open it, take a screenshot, rotate the screen
   (turn auto-rotate off with `adb shell settings put system accelerometer_rotation 0`, then
   `adb shell settings put system user_rotation 1`; or simply switch dark mode), check it is still open and `scripts/device.sh log` shows no crash.
   Give new controls a `contentDescription` (`Modifier.semantics { contentDescription = "..." }`)
   so `scripts/device.sh ui` and TalkBack can see them.

7. Update `docs/android-app.md` (the user-facing description) and, at the end of the session,
   the progress log in `docs/plan.md` section 11.

## 3. Add a field to the scenario format, end to end

The scenario JSON is the contract between the app and the engine (`docs/scenario-format.md`). A
new field touches both sides, and the safest way to do it is in the order the data flows. The worked
example is `kicker` ("how many times the kicker is paid"), which went through all of these places;
open them side by side.

**Engine side** (chapter 03, section 16):

1. **Document it**: `docs/scenario-format.md`, in the table of action fields, and in the
   "Actions" examples.
2. **The record**: `Scenario.Play` in `resolver-core/.../scenario/Scenario.java` (the component
   `int kicker` and its `@param` line). A new field is a new component; every `new Play(...)`
   (in `ScenarioParser`, and in tests) must be given a value.
3. **The parser**: `ScenarioParser.action` in `.../scenario/ScenarioParser.java`:
   - add the name to the set of known keys (`PLAY_KEYS`, line ~459), or the field is rejected as
     unknown with a "did you mean" hint;
   - validate it and read it (`kicker`: lines ~530 and ~562: type, range, where it is allowed);
   - pass it to the record's constructor (line ~585).
   Problems are recorded with a JSON path (`actions[1].kicker`), never thrown at the first one.
4. **Use it** where the action is played: `ActionPlayer.kickerAndX` (board mode) is also called
   by `PutPlayer` (stack mode). Whatever the field does to the game, it is done by calling Forge
   (chapter 02), not by deciding anything ourselves.
5. **If the app should offer it**, tell the app when it applies: `CardCatalog.StackOption`
   gets a component (`kicker()`, filled in the private `CardCatalog.option(...)`: the list of kicker
   costs of the card), so the sheet only shows a choice for cards that have one. Add to `CardCatalogTest`.
6. **Tests**: `ScenarioParserTest` (accepted and rejected values; no Forge data needed), and a
   golden scenario that uses the field (recipe 1; `05-burst-lightning-kicked.json` for kicker).

**App side** (chapter 05):

7. **Model**: a field with a default on `StackItem` (`model/Model.kt`: `val kicker: Int = 0`).
   The default matters: every `copy(...)`, test and saved stack that does not know the field
   keeps working.
8. **Write it**: `ScenarioJson.put` (`model/ScenarioJson.kt`: `if (item.kicker > 0) addProperty("kicker", ...)`).
   Write the field only when it differs from the default, so saved files stay short and old
   engines would still read them.
9. **Read it**: `ScenarioJson.parse` (`kicker = a.get("kicker")...`). If you forget this, the field
   is silently lost the first time a saved file is read back and written again. If the field is
   something the editor *cannot* edit yet, make `parse` set `editable = false` when it is present
   (the scenario then runs as written, read-only), as it does for `from` and `count`.
10. **Edit it**: a function in `AppViewModel` (`setKicker(uid, kicker) = edit { ... }`), and a
    section in `ItemSheet` (`ui/Sheets.kt`, "Optional costs paid"), shown only if the option offers
    it. A short note on the card helps: `MainScreen.StackArea` builds `VisualItem.note` ("Kicked").
11. **Tests**: `EditingTest` / `ModelEngineTest` (a situation with the field, run through the real
    engine, assert the effect) and the round trip: `ScenarioJson.parse(ScenarioJson.pretty(ScenarioJson.export(s)))`
    must equal `s`. `goldenScenariosSurviveTheEditor` checks the round trip for every golden
    scenario that uses the field and is editable.

If the new field is in the **result** instead (something the engine reports): add it where
`Resolver` builds the result (`Resolver.java`, chapter 03 section 3), document it, read it in
`model/RunResult.kt` with a default (`o.str("x") ?: ""`, so older results still parse), and show it. Every
`*.result.json` that now contains the new field differs, so review and re-approve with `golden
--approve` (recipe 1, step 5).

Run both test tasks before committing; a format change is two commits at most:
`Engine: ...` for the parser and engine, `App: ...` for the model and screens.

## 4. Upgrade Forge

`forge/` is a git submodule pinned to `07d4f918`. Upgrading means moving the pin and then letting
the tests tell us what changed. Do this on a branch (or at least with a clean working tree), at a
calm moment: it can take an afternoon.

1. **Choose the commit** to move to. Look at what changed in the parts we use (`forge-core`,
   `forge-game`, `forge-ai`) between the two commits:

   ```
   git -C forge fetch --depth 1 origin <new-sha>
   git -C forge diff 07d4f918 <new-sha> --stat -- forge-game forge-core forge-ai | tail
   ```

   (The submodule is shallow, hence the explicit fetch of one commit.)

2. **Move the pin** (never edit files inside `forge/`):

   ```
   git -C forge checkout <new-sha>
   ```

   `git status` in the main repository now shows `modified: forge (new commits)`.

3. **Update the version string** in code and notes: `Resolver.FORGE_COMMIT` in
   `resolver-core/.../Resolver.java` (it appears in every result as `"engine": "forge@..."` and in
   the cache key of `ForgeBootstrap`), the pin in `CLAUDE.md`, and the notes
   (`docs/forge-overview.md`, `docs/forge-api-notes.md`) when you have re-checked them.

4. **Build and let the overlay check speak.** `forge-engine` runs `checkOverlayUpstream` before
   compiling: if Forge changed a file that we patched (`overlay/java/.../CardStorageReader.java`),
   the build stops with a message naming the file. Then follow `forge-engine/OVERLAY.md`: see what
   changed (`git -C forge diff <old> <new> -- <path>`), copy the new original over the overlay file
   and re-apply our change (each patch is marked `[stack-resolver patch]`), or drop the overlay if
   Forge now does it; put the new original's SHA-256 in `overlay/upstream.sha256`
   (`tr -d '\r' < forge/<path> | sha256sum`; line endings are ignored).

   ```
   ./gradlew :forge-engine:compileJava
   ```

   Compile errors in `resolver-core` mean Forge's API changed under one of our calls: chapter 02
   section 13 lists where each of our classes touches Forge.

5. **Run the engine tests:** `./gradlew :resolver-core:test`. Expect a lot of red the first time,
   because every approved `*.result.json` contains `forge@07d4f918`. Look at the *kind* of failure:
   - the `expect` block of a scenario fails: Forge now gives a different **ruling** (or our
     understanding of the API was wrong). Investigate each one: read the new result, and decide
     whether Forge fixed a bug or introduced one. If it is a regression, it is a Forge bug to report
     upstream; do not work around it in our code unless there is no choice, and say so in the log.
   - only the snapshot fails: the wording or the order of the log changed. Read the diff.

6. **Re-approve deliberately:** `./gradlew :resolver-cli:run --args="golden --approve"`, then read
   `git diff scenarios/` in full. Approving without reading defeats the whole mechanism. Each
   result should differ only in the `engine` line unless you understood a change above.

7. **Run the app's tests** (`./gradlew :app:testDebugUnitTest`), which read every golden scenario
   through the editor, and the card-search tests (`CardCatalogTest`). Then build the release, install
   it on the emulator and run a few stacks by hand (recipe 6). The card scripts are packed into the
   APK (`forge-res.zip`), so a new Forge also means new card data, and the first launch unpacks again
   (it is keyed on the install time).

8. **Record it:** commit the pin, the overlay changes, the new snapshots and the version strings (one
   or two commits: `Engine: Forge <sha>`), add the date and the notable rulings that changed to the
   progress log in `docs/plan.md` section 11. Push (after asking) and let CI run the same tests
   from a fresh checkout.

## 5. Make a release build or a test APK

There are two different things here. A **test APK** is what the owner and testers install to try
the app. It is signed with a *testing* key and not meant for the store. A **Play release** (an app
bundle signed for Google Play) is planned for Phase 7 and does not exist yet: it needs its own upload
key and the store listing, and will be described when it is made.

### On this PC

```
scripts/device.sh apk
```

builds the release variant (`./gradlew :app:assembleRelease`) and prints the path:
`android/app/build/outputs/apk/release/app-release.apk`. Copy it to a phone and open it (the phone
asks once to allow installing from that app). `scripts/device.sh install` builds, installs over adb
and starts it. Use release, not debug, for anything you want to judge: the engine is about fifteen
times slower in a debug build.

What decides how the APK is signed and numbered (`android/app/build.gradle.kts`):

| Thing | Here | On GitHub Actions |
|---|---|---|
| Signing key | the testing key `C:\Users\loryl\.android\stack-testing.jks`, found through the Gradle properties `STACK_KEYSTORE`, `STACK_KEYSTORE_PASSWORD`, `STACK_KEY_ALIAS`, `STACK_KEY_PASSWORD` in `C:\Users\loryl\.gradle\gradle.properties`; without them, the local debug key | the same key, from four repository secrets (`STACK_KEYSTORE_BASE64`, ...) |
| `versionCode` | 2 | 100 + the run number |
| `versionName` | `0.2.0-dev+<commit>` (shown in About) | the same |

Android installs an update only if the signing key is the same and the `versionCode` is not lower.
That is why a PC build cannot be installed over a GitHub build (lower code) without
`scripts/device.sh uninstall` first, which deletes the app's saved stacks. The simple habit: the
phone follows GitHub builds, the emulator gets PC builds. Details and the key backup warning:
`docs/testing-on-phone.md`.

### On GitHub

`.github/workflows/android.yml` runs on every push to `main` (and on demand). It checks out the
repository with the Forge submodule, installs JDK 17 and Gradle, sets `versionCode` and writes the
keystore from the secrets, then runs

```
./gradlew :resolver-core:test :app:testDebugUnitTest :app:assembleRelease
```

so **the tests gate the APK**: a red test means no new build. It uploads the APK as a workflow
artifact (90 days) and moves the tag `testing` to the built commit and replaces the file
`stack-resolver-testing.apk` on the pre-release called "testing", so a phone can install it from
the browser or follow it with Obtainium. The first time, the four secrets must be added in
the repository settings (steps in `docs/testing-on-phone.md`), and the workflow has not been run
yet (it needs a push). If tests fail in CI, the reports are uploaded as an artifact
(`test-reports-<n>`).

**Before pushing:** run both test tasks locally, and ask the owner (`CLAUDE.md`: commit on `main`,
ask before pushing).

## 6. Test on the emulator or a phone with `scripts/device.sh`

`scripts/device.sh` wraps `adb` (Android's command-line bridge to a device) for Git Bash. The loop
for every change to the screens, as in `CLAUDE.md`:

```
scripts/device.sh emu                 # start the emulator (the first one defined in Android Studio)
scripts/device.sh install             # build release, install, start the app
scripts/device.sh ui                  # list the texts on screen with their centre coordinates
scripts/device.sh tap 540 2210        # act: tap / longpress / swipe / drag / text / key back
scripts/device.sh shot after-tap      # screenshot -> build/device/after-tap.png
scripts/device.sh log                 # the app's log and the crash buffer
```

Steps and habits that save time:

1. **Start a device.** `scripts/device.sh devices` lists what is connected. A phone is plugged in
   with USB debugging on, or connected over Wi-Fi (`wifi-pair`, `wifi-connect`; steps in
   `docs/testing-on-phone.md`). With the emulator and a phone both connected, prefix every command
   with `ANDROID_SERIAL=<serial>`.
2. **Install and wait.** After a new build the first launch unpacks the Forge resources and loads
   the card database in the background (a banner under the header, about six seconds on the emulator
   in release): wait for it before searching.
3. **Look before you tap.** `ui` prints each clickable or described element with its coordinates
   (`*` marks the clickable ones). Compose exposes texts and `contentDescription`s to it; an element
   with neither is invisible, which is why important controls get a `contentDescription` (it helps
   TalkBack users too).
4. **Act, then take a screenshot and look at it** (open the PNG; do not assume a tap worked).
   `drag` is a long-press drag: use it, not `swipe`, to reorder the stack. `swipe` is for scrolling
   and for swiping a card off the stack. `burst 8 name` takes screenshots in a row (animations);
   `record 8` saves a video.
5. **Check the log after every run:** `scripts/device.sh log` shows the app's messages (tag
   `StackResolver`) and then the crash buffer. A message "Something went wrong" in the app, or
   "Engine error", is a caught background failure; the log has the stack trace.
6. **Do not change the device's animation scales:** Compose animations follow them, so you would
   be testing something the user does not see.
7. **Types of check worth doing for a UI change:** the change itself; rotate the screen or switch
   dark mode (the activity is recreated; is the state still there?); the back button; a stack with
   an unusual card (a modal spell, a counterspell, an ability from the board).
8. When something breaks, `scripts/device.sh crash` prints the last crash; `uninstall` (needed
   when the signing key changed) and `clear` (wipe the app's data) reset the app.

For a performance question use the release build and compare with the numbers in the "Engine
check" page (Menu, About).
