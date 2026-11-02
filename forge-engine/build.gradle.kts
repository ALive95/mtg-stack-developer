// Compiles Forge's engine modules from the pinned submodule. The dependency list mirrors
// forge-core/pom.xml, forge-game/pom.xml and forge-ai/pom.xml at the pinned commit:
// re-check it whenever the submodule is moved.
plugins {
    `java-library`
}

val forgeDir = rootProject.file("forge")

sourceSets {
    main {
        java {
            setSrcDirs(
                listOf(
                    forgeDir.resolve("forge-core/src/main/java"),
                    forgeDir.resolve("forge-game/src/main/java"),
                    forgeDir.resolve("forge-ai/src/main/java"),
                )
            )
        }
        resources { setSrcDirs(emptyList<File>()) }
    }
    test {
        java { setSrcDirs(emptyList<File>()) }
    }
}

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
