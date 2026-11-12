// The Android app (Phase 5): a visual stack of cards, resolved step by step by the Forge engine on the device.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    // Placeholder ids: the permanent applicationId is chosen before the first Play upload (plan, 2.1).
    namespace = "stackresolver.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "stackresolver.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0-dev"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Until Phase 7: sign release builds with the local debug key so they install on the
            // emulator and phones for testing (debuggable builds run ~15x slower). The real
            // upload key and Play App Signing come with the Play release.
            signingConfig = signingConfigs.getByName("debug")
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
