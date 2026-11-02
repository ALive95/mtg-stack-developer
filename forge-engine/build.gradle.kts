// Compiles Forge's engine modules from the pinned submodule. The dependency list mirrors
// forge-core/pom.xml, forge-game/pom.xml and forge-ai/pom.xml at the pinned commit:
// re-check it whenever the submodule is moved.
//
// Files in overlay/java replace Forge's file with the same package path (our small patches,
// see OVERLAY.md). overlay/upstream.sha256 records the hash of each original we patched; the
// build stops if Forge's original changed, so an upgrade can't silently drop or break a patch.
import java.security.MessageDigest

plugins {
    `java-library`
}

val forgeDir = rootProject.file("forge")
val overlayDir = file("overlay/java")
val forgeSourceRoots = listOf("forge-core", "forge-game", "forge-ai").map { forgeDir.resolve("$it/src/main/java") }

// Package paths (e.g. "forge/CardStorageReader.java") that the overlay replaces.
val overlaid: Set<String> = overlayDir.walkTopDown().filter { it.isFile && it.name.endsWith(".java") }
    .map { it.relativeTo(overlayDir).invariantSeparatorsPath }.toSet()

sourceSets {
    main {
        java {
            setSrcDirs(forgeSourceRoots + overlayDir)
            exclude { el -> !el.isDirectory && el.relativePath.pathString in overlaid && !el.file.startsWith(overlayDir) }
        }
        resources { setSrcDirs(emptyList<File>()) }
    }
    test {
        java { setSrcDirs(emptyList<File>()) }
    }
}

val checkOverlayUpstream by tasks.registering {
    val shaFile = file("overlay/upstream.sha256")
    inputs.file(shaFile)
    doLast {
        shaFile.readLines().filter { it.isNotBlank() }.forEach { line ->
            val (expected, path) = line.trim().split(Regex("\\s+"), limit = 2)
            // Line endings are ignored: Git on Windows checks files out with CRLF.
            val bytes = forgeDir.resolve(path).readBytes().filter { it != '\r'.code.toByte() }.toByteArray()
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            check(actual == expected) {
                "Forge's $path changed since the overlay was made: re-apply the patch (forge-engine/OVERLAY.md)"
            }
        }
    }
}
tasks.named("compileJava") { dependsOn(checkOverlayUpstream) }

dependencies {
    // forge-core
    api("com.google.guava:guava:33.3.1-android")
    api("org.apache.commons:commons-lang3:3.18.0")
    api("org.apache.commons:commons-text:1.12.0") {
        exclude(group = "org.apache.commons", module = "commons-lang3")
    }
    implementation("com.apptasticsoftware:rssreader:3.8.2")
    implementation("org.slf4j:slf4j-api:2.0.16")
    implementation("org.tinylog:slf4j-tinylog:2.7.0")
    implementation("org.tinylog:tinylog-impl:2.7.0")
    // forge-game
    implementation("io.sentry:sentry:8.21.1")
    api("org.jgrapht:jgrapht-core:1.5.2")
    // forge-ai
    implementation("org.apache.commons:commons-math3:3.6.1")
}

tasks.withType<JavaCompile>().configureEach {
    // Forge's own code: we don't fix its warnings.
    options.isWarnings = false
    options.compilerArgs.addAll(listOf("-Xlint:none", "-nowarn"))
}
