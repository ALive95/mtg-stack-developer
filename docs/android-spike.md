# Phase 2: Android engine spike

A minimal app (no real UI yet) that runs the three Phase 1 scenarios with the Forge engine on
the device and reports what Phase 2 has to measure (plan, section 7):

| Measured | Target |
|---|---|
| APK size | < 150 MB |
| Card database load (lazy) | < 5 s |
| Scenario run time (warm) | < 1 s |
| Memory | fits the default/large heap |
| Same results as on the JVM, 20 identical runs | yes |

## What is in it

- `android/app`: Kotlin + Jetpack Compose, one screen. `minSdk 26`, `targetSdk 36`.
- Forge's resources are packed by Gradle into one asset, `forge-res.zip` (~23 MB: card and token
  scripts as nested `cardsfolder.zip`, editions, block data, AI profiles, English strings, five
  list files). The app unpacks it into its private files folder on first launch.
- The engine runs on its own thread with a 64 MB stack; the UI stays responsive.
- The scenarios are the same code as the JVM tests (`resolver-core/.../poc/PocScenarios.java`).

Measured on the JVM with exactly that trimmed resource set (cloud VM, 2 cores): lazy load 3.0 s /
111 MB heap, eager load 5.4 s / 318 MB heap, warm scenarios 20–130 ms.

## How to run it (Android Studio, emulator)

1. In `C:\dev\stack app`: `git submodule update --init` (downloads Forge, needed for the card scripts).
2. Android Studio → **Open** → select the folder `C:\dev\stack app` (the folder, not a file).
3. Wait for **Gradle sync** (first time: several minutes, it downloads Gradle 8.14.3, the Android
   plugin and libraries). If it fails, copy the error from the *Build* window.
4. Top toolbar: run configuration **app**, device = your emulator (e.g. Pixel 8, API 36) → ▶ Run.
5. In the app: tap **Run**. When it finishes, tap **Copy report** and paste it to Claude.
   Optional: kill the app, switch *Lazy card loading* off, run again (eager timings).

If Android Studio offers to upgrade the Android Gradle Plugin, say no for now (we'll do it
deliberately).

## Known risks to watch

- Java library APIs missing on old Android versions (we test on API 36 first, where everything
  exists; API 26–28 later, with core library desugaring enabled).
- Duplicate `META-INF` files from the libraries at packaging time (excluded in `build.gradle.kts`;
  more may show up).

## Results

**Run 1 (2 Nov 2026, emulator Pixel 3a, Android 14 / API 34, x86_64, debug build)**

| Measured | Result | Target |
|---|---|---|
| APK size | 30 MB | < 150 MB ✅ |
| Unpack resources (first launch) | 11.4 s, 706 files, 20 MB | one-off |
| Card database load (lazy) | **238.8 s** | < 5 s ❌ |
| Heap used | 56 MB of 576 MB | ✅ |
| Scenarios | all pass, 20 runs identical; warm 0.5–1.8 s | < 1 s (borderline on emulator) |

Cause of the slow load: Forge's "lazy" mode still parses every card script once at startup, on
one thread, to build its name index. Fix: `forge-engine/overlay` patch + build-time
`cardsfolder.idx` (see `forge-engine/OVERLAY.md`). On the JVM the index step went from ~2–3 s to
~0.13 s; the remaining startup is mostly editions (~1 s on the JVM). The app now reports the
startup breakdown.

**Run 2 (3 Nov 2026, same emulator, debug build, with the prebuilt card name index)**

| Step | JVM (cloud VM) | Emulator | Ratio |
|---|---|---|---|
| Language + types | 136 ms | 1,497 ms | 11× |
| Card index (read prebuilt list) | 128 ms | 20,028 ms | 156× |
| Editions + tokens (StaticData) | 974 ms | 69,060 ms | 71× |
| AI profiles | 15 ms | 259 ms | 17× |
| **Total card database load** | 1.26 s | **90.8 s** | 72× |
| Pyromancer scenario, warm | 50 ms | 2,228 ms | 44× |

APK 46 MB (was 30 MB), unpack 13.5 s, heap 51 MB of 576 MB, all scenarios pass, 20 runs identical.

The emulator/JVM ratio is far larger for the string-heavy startup steps than for the rest, which
points at the debuggable build (ART runs debuggable apps with most optimizations off). Next: the
same measurement with a release build (`release` variant, signed with the debug key for local use).
