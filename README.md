# Stack Resolver (working title)

An Android app that builds a Magic: The Gathering stack from a small scenario (battlefield,
casts, activations, targets) and resolves it step by step with the
[Forge](https://github.com/Card-Forge/forge) rules engine. Rulings come from the engine, never
from hand-written rules.

Unofficial fan content, not approved or endorsed by Wizards of the Coast. Magic: The Gathering
is © Wizards of the Coast LLC.

## Status

Phases 0–3 done (engine proof of concept, Android spike, scenario format and CLI), Phase 4 decisions done. Plan:
[`docs/plan.md`](docs/plan.md). Scenario format: [`docs/scenario-format.md`](docs/scenario-format.md).
Notes on Forge's API: [`docs/forge-api-notes.md`](docs/forge-api-notes.md).

## Layout

| Path | What |
|---|---|
| `forge/` | Forge, git submodule pinned to a fixed commit |
| `forge-engine/` | Gradle module compiling Forge's `forge-core`, `forge-game`, `forge-ai` from the submodule |
| `resolver-core/` | Headless resolver (Java 17, no Android dependencies) + TestNG tests |
| `resolver-cli/` | Command line runner: `resolve`, `validate`, `abilities`, `search`, `golden` |
| `scenarios/` | Golden scenarios (`*.json`) and their approved results (`*.result.json`) |
| `android/app/` | Android app (Phase 2: engine spike, see [`docs/android-spike.md`](docs/android-spike.md)) |
| `scripts/` | `offline-build.sh`: build and test with plain `javac` |
| `docs/` | Plan and notes on Forge's API |

## Build

```
git clone --recurse-submodules --shallow-submodules https://github.com/ALive95/mtg-stack-developer.git
cd mtg-stack-developer
./gradlew :resolver-core:test    # JDK 17+
```

Run a scenario:

```
./gradlew :resolver-cli:run --args="resolve scenarios/01-pyromancer-bolt-counterspell.json --text"
```

Android: open the folder in Android Studio and run the `app` configuration
(see [`docs/android-spike.md`](docs/android-spike.md)).

Without network access to Maven Central, put the jars listed in `libs-offline.txt` into
`libs-offline/` and run `scripts/offline-build.sh` (plain `javac` + TestNG, JDK 17+).

## License

GPL-3.0, like Forge. See [LICENSE](LICENSE).
