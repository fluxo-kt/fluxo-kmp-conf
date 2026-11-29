package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A Kotlin/JVM module's `buildConfigField` declarations reach whichever generator it applies:
 * app code must compile against the generated class, which fails if fluxo's reflective call no
 * longer matches the plugin's API, if a `String` reaches gmazzo as a code expression instead of
 * a literal (the quote would break the source), or if a lazy `Long` loses its type. BuildKonfig
 * also needs the `packageName` fluxo defaults from the namespace. Without a generator, the
 * build must warn that nothing generates them. A field declared after `fkcSetup*()` must
 * still reach gmazzo (fed lazily) and be reported under BuildKonfig (which merges first).
 * BuildKonfig 0.24 pins KGP 2.4.20 and Gradle 8.14+, so it runs on the newest-Kotlin rows only.
 */
internal fun runGeneratedBuildConfigCase(row: Map<String, String>, tempDir: Path) {
    val generators = buildList {
        add(Generator.GMAZZO)
        if (row.kgpMinor() >= NEWEST_TESTED_KOTLIN) add(Generator.BUILDKONFIG)
        add(Generator.NONE)
    }
    for (generator in generators) {
        val name = "build-config-" + generator.name.lowercase()
        val output = runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-$name",
            projectDir = tempDir.resolve("${row.getValue("id")}-$name"),
            tasks = listOf(if (generator == Generator.NONE) "help" else "compileKotlin"),
            forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        ) {
            var script = markerKotlinJvmBuildScript(row).replace(
                "enablePublication = false",
                "enablePublication = false\n" +
                    "    buildConfigField(\"QUOTED\", \"a\\\"b\")\n" +
                    "    buildConfigField(\"BIG\", Long::class, " +
                    "providers.provider { 4_000_000_000L })",
            )
            generator.plugin?.let { plugin ->
                script = script.replace("plugins {", "plugins {\n    $plugin")
            }
            // After `fkcSetup*()`: gmazzo must still get it, BuildKonfig must report it.
            script += "\nextensions.configure<fluxo.conf.dsl.FluxoConfigurationExtension> " +
                "{ buildConfigField(\"LATE\", 7) }\n"
            it.resolve("build.gradle.kts").writeText(script)
            writeKotlinJvmSources(it)
            generator.use?.let { use ->
                it.resolve("src/main/kotlin/compat").createDirectories().resolve("Fields.kt")
                    .writeText("package compat\n\n$use\n")
            }
        }.output
        if (generator == Generator.BUILDKONFIG) {
            check("[LATE] after" in output) { "Late declaration not reported:\n$output" }
        }
        if (generator == Generator.NONE) {
            check("nothing generates them" in output) { "No warning without a generator:\n$output" }
        }
    }
}

/** Each generator's plugin line (the release fluxo's own build uses, or the latest) and use. */
private enum class Generator(val plugin: String?, val use: String?) {
    GMAZZO(
        "id(\"com.github.gmazzo.buildconfig\") version \"6.1.2\"",
        // gmazzo's own package convention: `<group>.<project name>`.
        "import compat.compat_build_config_gmazzo.BuildConfig\n\n" +
            // LATE, declared after `fkcSetup*()`, still reaches gmazzo: its route is lazy.
            "val fields = listOf(BuildConfig.QUOTED, BuildConfig.BIG, BuildConfig.LATE)",
    ),
    BUILDKONFIG(
        "id(\"com.codingfeline.buildkonfig\") version \"0.24.1\"",
        // fluxo's packageName convention: the namespace, here the group.
        "val fields = listOf(BuildKonfig.QUOTED, BuildKonfig.BIG)",
    ),
    NONE(null, null),
}
