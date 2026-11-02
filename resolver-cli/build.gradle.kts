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
    systemProperty("forge.res", rootProject.file("forge/forge-gui/res").absolutePath)
}
