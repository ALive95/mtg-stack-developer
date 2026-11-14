# Remaining work (after the 14 November 2026 session)

What is still to do, in rough order of importance, with enough detail to start each item cold. The
work plan of the session is `docs/workplan-2026-11-14.md` (decisions and questions there); the app is
described in `docs/android-app.md`; the code guide is `docs/guide/` (start at `00-index.md`).

Everything below is **not pushed**: the session's commits are on the local `main` only.

## 1. Needs Lorenzo (decisions and accounts)

- **Push** `main` to GitHub. Before the first push, add the four repository secrets the workflow
  `.github/workflows/android.yml` reads: `STACK_KEYSTORE_BASE64`, `STACK_KEYSTORE_PASSWORD`,
  `STACK_KEY_ALIAS`, `STACK_KEY_PASSWORD`. Their values are in
  `C:\Users\loryl\.android\stack-testing-github-secrets.txt` (outside the repository; steps in
  `docs/testing-on-phone.md`). Without them the workflow still builds, but signs with a throwaway
  debug key, so updates on the phone would need an uninstall each time.
- **Back up** `C:\Users\loryl\.android\stack-testing.jks` and `C:\Users\loryl\.gradle\gradle.properties`
  (the testing key and its passwords). Losing the key means every tester must uninstall once.
  Then delete the secrets text file.
- **OCR licence: ML Kit or Tesseract.** The photo import uses Google ML Kit text recognition (free,
  closed source, bundled model, offline). Shipping it inside a GPL-3.0 app on Google Play is a
  question for Lorenzo (F-Droid would refuse it). Swapping means writing one new class implementing
  `photo/TextReader.kt` (Tesseract via `tess-two`/`tesseract4android`, Apache-2.0) and removing the
  ML Kit line from `android/app/build.gradle.kts`. ML Kit adds ~26 MB to the APK.

## 2. Check that was cut short: the photo import's sideways-title fix

State: written and unit-tested (PhotoCardsTest 20, CardCatalogTest 17), built and installed on the
emulator, **but not yet looked at on the emulator** (the session ran out of credits).

What changed last: `photo/PhotoScanner.kt` now reads the photo once upright, then re-reads small crops
around lines that matched no card and look sideways or upside down (rotated ±90° or 180°), at most
24 crops; `MemoMatcher` matches each distinct text once; `CardCatalog.mayBeTitle` skips lines that
cannot be titles; regexes in `Names`/`CardCatalog` are compiled once.

To check (about 10 minutes):
1. `scripts/device.sh install`, then Stack → header button to Board → "From a photo" (player A) →
   Pick a photo → `photo1-spread.jpg` (in the emulator's Pictures; a synthetic spread of cards made
   in the session, one Counterspell lying sideways).
2. Expected: the review lists Counterspell (offered as tapped) along with the six cards found
   before (screenshot `build/device/28-photo-review-v2.png` shows the previous result).
3. `scripts/device.sh log | grep -E "photo timing|ocr crop"`: the timing line says where the time
   goes (`decode / ocr / crops / match`). Before this change a photo took ~50 s on the emulator;
   the goal is a few seconds on a phone.
4. If Counterspell is still missing, the `ocr crop line=... text=...` lines show what ML Kit read in
   the crops; next ideas: a larger margin, or upscaling small crops 2× before reading.

Then: try real photos on a real phone (light, glare, foil, sleeves, card sizes), and tune
`PhotoCards.recognise` thresholds against them. Real photos are the open risk of this feature.

## 3. Real phone

Nothing has run on a real phone yet. `docs/testing-on-phone.md` describes USB, Wi-Fi and the APK
from GitHub. Things to look at there: speed of the engine (release build), the life counter lying
flat on a table (panel orientation, readable from all seats), touch on the hold-to-repeat buttons,
the table animation's smoothness, the camera path of the photo import (only "pick a photo" was
tried on the emulator), Scryfall image downloads on mobile data, and Android 8–9 (API 26–28; only
API 34 was tried).

## 4. Small things found during the session (not fixed)

- `SpikeRunner.unpackResources` and `SpikeRunner.loadForge` are never called; `EngineHost` has its own
  copy. `SpikeRunner.kt` can probably go (check the About → engine check screen first).
- `AppViewModel.setLife` clamps life to −99..999 while `LifeGame` allows −999..9999: pick one range.
- In `MainScreen`, a `vm.message` is hidden while an Undo offer is on screen and appears after it.
- `golden --approve` rewrites every `.result.json`, not only a new scenario's (see recipe 1 in
  `docs/guide/07-recipes.md`); an `--only <file>` option would help.
- Photo import UI (`ui/PhotoImport.kt`) is the least commented file of the app; worth a pass of
  comments once its design settles.

## 5. Larger features not started

- **A stack involving more than two players** (to do; Lorenzo, 14 Nov 2026). In a multiplayer game
  (Commander, 3–6 players) a stack often has spells and abilities from three or more players, and
  targets on any of them: e.g. C bolts D's creature, A responds with a counterspell, B counters
  that. Today the life counter handles 2–6 players, but a stack involves only two linked seats
  ("Who is involved?" picks A and B), and the engine builds a two-player Forge game. Forge itself
  supports multiplayer games, so the ruling stays Forge's; the work is ours:
  - scenario format (`docs/scenario-format.md`): players beyond A and B (C, D, …), each with life,
    battlefield, graveyard, hand; turn order and whose turn it is (it matters for APNAP order of
    triggers and for "each opponent");
  - `resolver-core`: `ScenarioLoader` creates N players, `Resolver` reports per-player changes and
    boards for all of them; new golden scenarios for 3–4 players (e.g. "each opponent loses 1",
    triggers of several players ordered APNAP);
  - app model: `Model.kt`/`Editing.kt` with a list of players instead of A/B; the item sheet's
    controller and target pickers offer every player; `LifeGame`'s `StackLink` becomes "which seats
    take part" (or simply all seats), and "Apply to life counter" applies every player's change;
  - UI: the stack editor's controller badge and colours per player; the table view
    (`ui/table/TableView.kt`) uses the life counter's seat layout (`LifeGame.seatLayout`) instead of
    fixed A-bottom/B-top;
  - keep the two-player case exactly as it is now (existing scenarios and saved stacks must load).
- **Table view with more seats**: once the engine has N players, `ui/table/TableView.kt` needs the
  life counter's seat layout (`LifeGame.seatLayout`) instead of fixed A-bottom/B-top.
- Plan items still open in `docs/plan.md` (sections 7 and 11): Play Store listing, privacy text,
  Forge upgrade routine, and the CI run on Forge upgrades.

## 6. The code description (status)

- Comments: every Java file of `resolver-core` and `resolver-cli` and every Kotlin file of the app
  has a header, KDoc/Javadoc on classes and public functions, and comments on non-obvious lines
  (comment-only commits were checked by comparing the code with comments stripped).
- Guide `docs/guide/`: 00 index and glossary, 01 tools and languages, 02 Forge, 03 the engine
  (`resolver-core`), 04 Android and Compose, 05 the app, 06 the new features (life counter, table
  animation, swipe/Undo, photo import), 07 recipes (golden scenario, a sheet, a field end to end,
  Forge upgrade, release/test APK, device testing).
- Gaps: chapter 06's photo section describes the pipeline before the last change (crop re-reads,
  `MemoMatcher`, `mayBeTitle`); `ui/PhotoImport.kt` has few inline comments; path:line references in
  chapters 04–07 will drift as code changes (they name functions too, so search by name).
