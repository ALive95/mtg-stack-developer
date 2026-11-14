# Testing on a phone

Four ways to get the app on an Android phone (Android 8.0 or newer), from the most convenient for
day-to-day testing to the one that needs no PC at all. All of them install the **release** build:
the engine is about 15 times slower in a debug build.

## Once: developer options and USB debugging

1. Settings → About phone → tap **Build number** seven times ("You are now a developer"). On some
   phones it is under Settings → About phone → Software information.
2. Settings → System → **Developer options** → switch on **USB debugging**.

(Only needed for 1 and 2 below. Installing an APK file, 3 and 4, needs neither.)

## 1. With a USB cable

1. Plug the phone into the PC. The phone asks "Allow USB debugging?" with the PC's key
   fingerprint: tick "Always allow from this computer" and tap Allow.
2. In Git Bash, in `C:\dev\stack app`:

   ```
   scripts/device.sh devices
   ```

   The phone is listed with a serial number and `device` (if it says `unauthorized`, accept the
   prompt on the phone; if it is missing, try another cable or USB port, and set the phone's USB mode
   to "File transfer").
3. Build, install and start:

   ```
   scripts/device.sh install
   ```

   If the emulator is running too, say which device you mean:
   `ANDROID_SERIAL=<serial> scripts/device.sh install` (the same prefix works for every command:
   `shot`, `log`, ...).

**Android Studio** works too: pick the phone in the device dropdown next to the Run button, and
select the release variant once (View → Tool Windows → *Build Variants* → app → `release`).

## 2. Over Wi-Fi (Android 11 or newer, phone and PC on the same network)

1. On the phone: Developer options → **Wireless debugging** → switch on → **Pair device with
   pairing code**. It shows an IP address with a port and a six-digit code.
2. On the PC:

   ```
   scripts/device.sh wifi-pair 192.168.1.23:37199 123456
   ```

3. Back on the main *Wireless debugging* screen, the phone shows "IP address & port" with a
   **different port** than the pairing one. Connect to that:

   ```
   scripts/device.sh wifi-connect 192.168.1.23:41027
   scripts/device.sh install
   ```

Pairing is needed once; after a phone restart or a network change only `wifi-connect` (with the new
port) is needed.

## 3. Copy the APK to the phone (no debugging needed)

```
scripts/device.sh apk
```

builds the release APK and prints its path (`android/app/build/outputs/apk/release/app-release.apk`).
Copy it to the phone in any way (Google Drive, e-mail to yourself, USB file transfer), open it on
the phone and confirm. The first time, Android asks to allow "Install unknown apps" for the app that
opens it (Files, Drive, Gmail): allow it once.

## 4. Test builds from GitHub (no PC needed)

Every push to `main` makes GitHub Actions run all tests and build a release APK
(`.github/workflows/android.yml`). The newest one is always on the **testing** pre-release:

- Phone browser: `https://github.com/ALive95/mtg-stack-developer/releases/tag/testing` → Assets →
  `stack-resolver-testing.apk` → open it (same "unknown apps" prompt as above).
- Or install [Obtainium](https://github.com/ImranR98/Obtainium) (open source; from its GitHub
  releases or F-Droid), add the repository URL `https://github.com/ALive95/mtg-stack-developer`,
  and switch on "Include prereleases". It then shows when a new test build exists and installs it
  with one tap.
- Each run is also kept as an artifact for 90 days (Actions tab → the run → Artifacts; downloading
  needs a GitHub login, and it is a zip with the APK inside).

The version shown in the app (Menu → About) ends with the commit it was built from, e.g.
`0.2.0-dev+c6d5c4b`; mention it when reporting a problem.

## Why an install can fail: signing key and version code

Android only installs an update if it is signed with **the same key** as the installed app and its
`versionCode` is **not lower**. Otherwise the install fails ("App not installed", or
`INSTALL_FAILED_UPDATE_INCOMPATIBLE` / `INSTALL_FAILED_VERSION_DOWNGRADE` in Git Bash). The fix is
to uninstall first (this deletes the app's saved stacks):

```
scripts/device.sh uninstall
```

To avoid this, every build uses the same **testing key**:

- On this PC the key is `C:\Users\loryl\.android\stack-testing.jks`; its passwords are in
  `C:\Users\loryl\.gradle\gradle.properties` (`STACK_KEYSTORE`, `STACK_KEYSTORE_PASSWORD`,
  `STACK_KEY_ALIAS`, `STACK_KEY_PASSWORD`), which Gradle reads by itself. Neither file is in the
  repository; keep a backup of both. A checkout without them signs with the debug key instead.
- GitHub Actions gets the same key from four repository secrets (Settings → Secrets and variables
  → Actions): `STACK_KEYSTORE_BASE64` (the keystore file in base64), `STACK_KEYSTORE_PASSWORD`,
  `STACK_KEY_ALIAS`, `STACK_KEY_PASSWORD`. Without them the workflow still builds, with a warning,
  but every APK has a different random key.

The version code: GitHub builds use 100 + the run number, so each one updates the previous one.
Builds on this PC always use 2, so installing a PC build over a GitHub build is a downgrade and
needs an uninstall. Simplest habit: the phone follows the GitHub builds, the emulator gets the PC
builds.

This is a key for testing only. The key for Google Play (the upload key, with Play App Signing) is
created in Phase 7 and is a different one.

## What to look at on a real phone

- First launch: the card database loads in the background (a banner under the header); time it.
- Gestures with a finger: long-press drag on the stack, swipe a card off the stack, the sheets.
- Card images (needs internet; Menu → About → Scryfall switch).
- Speed of Resolve on long stacks.
- Problems: Menu → *Report a wrong result* shares the scenario and the steps; for a crash, connect
  the phone and run `scripts/device.sh log` (or `crash`) right after it happens.
