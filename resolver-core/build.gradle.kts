plugins {
    `java-library`
}

dependencies {
    api(project(":forge-engine"))
    testImplementation("org.testng:testng:7.10.2")
}

tasks.test {
    useTestNG()
    // Forge's resource folder (card scripts, editions, token scripts, type lists, AI profiles).
    systemProperty("forge.res", rootProject.file("forge/forge-gui/res").absolutePath)
    maxHeapSize = "2g"
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
