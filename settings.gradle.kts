pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "stack-resolver"

// The Forge rules engine (forge-core, forge-game, forge-ai), compiled straight from the
// pinned git submodule in ./forge. No Maven step, one build for JVM and Android.
include(":forge-engine")
// Our headless resolver: scenario loading, action replay, step runner, event log.
include(":resolver-core")
// JVM command line runner.
include(":resolver-cli")
// Android app (Phase 2: engine spike; Phase 5: the real UI).
include(":app")
project(":app").projectDir = file("android/app")
