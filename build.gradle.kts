// Shared settings for all JVM modules. Forge targets Java 17 bytecode, which is also what
// Android's D8 desugaring handles, so everything here compiles with --release 17.
subprojects {
    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
        }
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(17)
        }
    }
}
