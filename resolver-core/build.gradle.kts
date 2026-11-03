plugins {
    `java-library`
}

dependencies {
    api(project(":forge-engine"))
    // scenario and result JSON
    api("com.google.code.gson:gson:2.11.0")
    testImplementation("org.testng:testng:7.10.2")
}

tasks.test {
    useTestNG()
    // Forge's resource folder (card scripts, editions, token scripts, type lists, AI profiles).
    systemProperty("forge.res", rootProject.file("forge/forge-gui/res").absolutePath)
    // golden scenarios (scenario JSON + approved result snapshots)
    systemProperty("stackresolver.scenarios", rootProject.file("scenarios").absolutePath)
    maxHeapSize = "2g"
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
