plugins {
    idea
    id("com.android.application") version "8.12.0" apply false
    id("org.jetbrains.kotlin.android") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}

// Plain JVM modules (forge-engine, resolver-core, resolver-cli): Java 17 bytecode, which is what
// Forge targets and what Android's D8 accepts. No toolchain is pinned, so any JDK 17+ works
// (Android Studio's bundled JDK included).
subprojects {
    plugins.withType<JavaPlugin> {
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(17)
        }
    }
}

// Android Studio / IntelliJ: don't index the parts of the Forge submodule we don't compile (desktop,
// mobile and iOS GUIs, ~34k card scripts in forge-gui/res, tools). Gradle still reads the card
// scripts when it packs them; this only keeps the IDE fast.
idea {
    module {
        excludeDirs.addAll(
            listOf(
                ".github", ".mvn", "adventure-editor", "docs", "forge-gui", "forge-gui-android",
                "forge-gui-desktop", "forge-gui-ios", "forge-gui-mobile", "forge-gui-mobile-dev",
                "forge-installer", "forge-lda",
            ).map { file("forge/$it") }
        )
    }
}
