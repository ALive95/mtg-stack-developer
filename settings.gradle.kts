rootProject.name = "stack-resolver"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

// The Forge rules engine (forge-core, forge-game, forge-ai), compiled straight from the
// pinned git submodule in ./forge. No Maven step, one build for JVM and Android.
include(":forge-engine")
// Our headless resolver: scenario loading, action replay, step runner, event log.
include(":resolver-core")
// JVM command line runner: resolve scenario.json > result.json
include(":resolver-cli")
