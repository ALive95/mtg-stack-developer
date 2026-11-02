plugins {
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
