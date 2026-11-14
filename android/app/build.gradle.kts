// The Android app (Phase 5): a visual stack of cards, resolved step by step by the Forge engine on the device.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---- Version and signing for test builds (docs/testing-on-phone.md) ---------------------------------

// A setting from the environment (CI) or from ~/.gradle/gradle.properties (this PC); null if not set.
fun setting(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: (findProperty(name) as String?)?.takeIf { it.isNotBlank() }

// Short hash of the commit being built, shown in About so a tester's report says which build it was.
// CI sets GITHUB_SHA; locally ask git (and fall back to "unknown" if git is not available).
val gitCommit: String = System.getenv("GITHUB_SHA")?.take(7)
    ?: runCatching {
        providers.exec {
            commandLine("git", "rev-parse", "--short=7", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }
    ?: "unknown"

// The testing key: release builds signed with it can update each other on a phone whether they were
// built on this PC or by GitHub Actions. Without it (a fresh checkout) release builds use the debug key.
val testingKeystore: String? = setting("STACK_KEYSTORE")

android {
    // Placeholder ids: the permanent applicationId is chosen before the first Play upload (plan, 2.1).
    namespace = "stackresolver.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "stackresolver.app"
        minSdk = 26
        targetSdk = 36
        // CI passes VERSION_CODE (growing with every run) so each test build can update the previous one;
        // local builds keep a fixed, lower code (installing one over a CI build needs an uninstall first).
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 2
        versionName = "0.2.0-dev+$gitCommit"
        // Test builds carry the native libraries of two ABIs only: real phones are arm64-v8a, the emulator is
        // x86_64. ML Kit's text recognition ships ~11 MB of native code per ABI, so four ABIs added ~44 MB. A Play
        // App Bundle is split per ABI by Google Play anyway (each phone downloads one), so this is for test APKs.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        if (testingKeystore != null) {
            create("testing") {
                storeFile = file(testingKeystore)
                storePassword = setting("STACK_KEYSTORE_PASSWORD")
                keyAlias = setting("STACK_KEY_ALIAS")
                keyPassword = setting("STACK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Until Phase 7: release builds are for testing (debuggable builds run ~15x slower). They are
            // signed with the testing key when it is configured, otherwise with the local debug key.
            // The real upload key and Play App Signing come with the Play release.
            signingConfig = signingConfigs.findByName("testing") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Forge uses some Java 9–17 library APIs; desugaring backports many of them to old Android versions.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            // duplicate metadata files from the Forge libraries (licenses, module-info, service files)
            excludes += setOf(
                "META-INF/{AL2.0,LGPL2.1}",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/DEPENDENCIES",
                "META-INF/versions/9/module-info.class",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/INDEX.LIST",
                "module-info.class",
            )
        }
    }

    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/forgeAssets"))
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/exampleAssets"))
}

// Unit tests (src/test): the app's model on the JVM against the real engine, with TestNG like resolver-core.
tasks.withType<Test>().configureEach {
    useTestNG()
    systemProperty("forge.res", rootProject.file("forge/forge-gui/res").absolutePath)
    maxHeapSize = "2g"
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":resolver-core"))

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // On-device text recognition for "From a photo" (bundled model, works offline). Closed source: see the
    // licence note in docs/workplan-2026-11-14.md, item 5. It sits behind photo/TextReader, so it can be swapped.
    implementation("com.google.mlkit:text-recognition:16.0.1")

    testImplementation("org.testng:testng:7.10.2")
}

// Built-in examples: the golden scenarios (without their approved results), as assets/examples/*.json.
val exampleAssets by tasks.registering(Copy::class) {
    from(rootProject.file("scenarios")) {
        include("*.json")
        exclude("*.result.json")
    }
    into(layout.buildDirectory.dir("generated/exampleAssets/examples"))
}

// ---------------------------------------------------------------------------------------------
// Forge resources shipped in the APK as one asset, assets/forge-res.zip, unpacked on first launch.
// Card and token scripts go in as nested cardsfolder.zip files, which Forge's CardStorageReader reads
// directly (that is how Forge's own Android app ships them). Only English and only the lists the
// engine reads are included (see docs/forge-api-notes.md, section 1).
// ---------------------------------------------------------------------------------------------
val forgeRes = rootProject.file("forge/forge-gui/res")

val zipCardScripts by tasks.registering(Zip::class) {
    from(forgeRes.resolve("cardsfolder")) { include("**/*.txt") }
    archiveFileName.set("cardsfolder.zip")
    destinationDirectory.set(layout.buildDirectory.dir("tmp/forgeZips/cards"))
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
}

val zipTokenScripts by tasks.registering(Zip::class) {
    from(forgeRes.resolve("tokenscripts")) { include("**/*.txt") }
    archiveFileName.set("cardsfolder.zip")
    destinationDirectory.set(layout.buildDirectory.dir("tmp/forgeZips/tokens"))
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
}

// Build-time card name index for the zip above (see forge-engine/OVERLAY.md): the app's card database
// then starts by reading this list instead of parsing every script.
val indexTool by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
    }
}
dependencies { indexTool(project(":resolver-core")) }

val cardNameIndex by tasks.registering(JavaExec::class) {
    val zip = zipCardScripts.flatMap { it.archiveFile }
    val out = layout.buildDirectory.file("tmp/forgeZips/index/cardsfolder.idx")
    inputs.file(zip)
    outputs.file(out)
    classpath(indexTool)
    mainClass.set("stackresolver.core.tools.CardNameIndexTool")
    maxHeapSize = "2g"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(forgeRes.absolutePath, zip.get().asFile.absolutePath, out.get().asFile.absolutePath)
    })
}

val forgeResAsset by tasks.registering(Zip::class) {
    archiveFileName.set("forge-res.zip")
    destinationDirectory.set(layout.buildDirectory.dir("generated/forgeAssets"))
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
    into("cardsfolder") { from(zipCardScripts); from(cardNameIndex) }
    into("tokenscripts") { from(zipTokenScripts) }
    into("editions") { from(forgeRes.resolve("editions")) }
    into("blockdata") { from(forgeRes.resolve("blockdata")) }
    into("ai") { from(forgeRes.resolve("ai")) }
    into("languages") { from(forgeRes.resolve("languages")) { include("en-US.properties") } }
    into("lists") {
        from(forgeRes.resolve("lists")) {
            include(
                "TypeLists.txt",
                "NonStackingKWList.txt",
                "ai-card-roles.txt",
                "commander-bracket-combos.txt",
                "ai-commander-combos.txt",
            )
        }
    }
    doFirst {
        check(forgeRes.resolve("cardsfolder").isDirectory) {
            "Forge submodule missing: run `git submodule update --init` in the repository root"
        }
    }
}

tasks.named("preBuild") { dependsOn(forgeResAsset, exampleAssets) }
