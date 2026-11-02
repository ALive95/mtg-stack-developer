// Phase 2 engine spike: runs the Phase 1 scenarios on the device and shows timings and results.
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
        applicationId = "stackresolver.app.spike"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-spike"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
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

val forgeResAsset by tasks.registering(Zip::class) {
    archiveFileName.set("forge-res.zip")
    destinationDirectory.set(layout.buildDirectory.dir("generated/forgeAssets"))
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
    into("cardsfolder") { from(zipCardScripts) }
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

tasks.named("preBuild") { dependsOn(forgeResAsset) }
