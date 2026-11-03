plugins {
    application
}

dependencies {
    implementation(project(":resolver-core"))
}

application {
    mainClass.set("stackresolver.cli.Main")
    applicationDefaultJvmArgs = listOf("-Xmx2g")
}

tasks.named<JavaExec>("run") {
    // paths in --args (scenarios/...) are relative to the repository root
    workingDir = rootProject.projectDir
    // exit code 1 means "not resolved" (e.g. a question): a normal outcome, not a build failure
    isIgnoreExitValue = true
    systemProperty("forge.res", rootProject.file("forge/forge-gui/res").absolutePath)
}
