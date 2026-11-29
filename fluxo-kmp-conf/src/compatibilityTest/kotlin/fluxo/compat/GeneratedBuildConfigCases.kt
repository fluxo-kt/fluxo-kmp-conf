package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A Kotlin/JVM module's `buildConfigField` declarations reach whichever generator it applies:
 * app code must compile against the generated class, which fails if fluxo's reflective call no
 * longer matches the plugin's API, if a `String` reaches gmazzo as a code expression instead of
 * a literal (the quote would break the source), or if a lazy `Long` loses its type. BuildKonfig
 * also needs the `packageName` fluxo defaults from the namespace. Without a generator, the
 * build must warn that nothing generates them. A field declared after `fkcSetup*()` must
 * still reach gmazzo (fed lazily) and be reported under BuildKonfig (which merges first). A
 * field the root declares must reach the subproject's generated class.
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
            tasks = listOf(if (generator == Generator.NONE) "help" else "lib:compileKotlin"),
            forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        ) { root -> writeGeneratorSubproject(row, root, generator) }.output
        if (generator == Generator.BUILDKONFIG) {
            check("[LATE] after" in output) { "Late declaration not reported:\n$output" }
        }
        if (generator == Generator.NONE) {
            check("nothing generates them" in output) { "No warning without a generator:\n$output" }
        }
    }
}

/**
 * The generator goes into a `:lib` subproject that applies it with its own version, as real
 * builds do: such a plugin lives in that subproject's class loader, which fluxo's (the root's)
 * cannot see, the reason fluxo calls generators by reflection. A generator on the root's
 * loader would pass even with typed calls, so this layout is the case that can fail.
 */
private fun writeGeneratorSubproject(row: Map<String, String>, root: Path, generator: Generator) {
    root.resolve("settings.gradle.kts").appendText("\ninclude(\":lib\")\n")
    val kotlinPlugin = "id(\"org.jetbrains.kotlin.jvm\")"
    val fluxoPlugin = "id(\"${pluginId()}\") version \"${pluginVersion()}\""
    root.resolve("build.gradle.kts").writeText(
        "plugins {\n    $kotlinPlugin version \"${row.getValue("kgpVersion")}\" apply false\n" +
            "    $fluxoPlugin\n}\n" +
            // A parent's field reaches every module below it, BuildKonfig's early snapshot too.
            "fluxoConfiguration { buildConfigField(\"ROOT\", true) }\n",
    )
    var script = markerKotlinJvmBuildScript(row)
        .replace("$kotlinPlugin version \"${row.getValue("kgpVersion")}\"", kotlinPlugin)
        .replace(fluxoPlugin, generator.plugin.orEmpty())
        .replace(
            "enablePublication = false",
            "enablePublication = false\n" +
                "    buildConfigField(\"QUOTED\", \"a\\\"b\")\n" +
                "    buildConfigField(\"BIG\", Long::class, providers.provider { 4_000_000_000L })",
        )
    // After `fkcSetup*()`: gmazzo must still get it, BuildKonfig must report it.
    script += "\nextensions.configure<fluxo.conf.dsl.FluxoConfigurationExtension> " +
        "{ buildConfigField(\"LATE\", 7) }\n"
    val lib = root.resolve("lib").createDirectories()
    lib.resolve("build.gradle.kts").writeText(script)
    writeKotlinJvmSources(lib)
    generator.use?.let { use ->
        lib.resolve("src/main/kotlin/compat").createDirectories().resolve("Fields.kt")
            .writeText("package compat\n\n$use\n")
    }
}

/** Each generator's plugin line (the release fluxo's own build uses, or the latest) and use. */
private enum class Generator(val plugin: String?, val use: String?) {
    GMAZZO(
        "id(\"com.github.gmazzo.buildconfig\") version \"6.1.2\"",
        // gmazzo's own package convention: `<group>.<project name>`.
        "import compat.lib.BuildConfig\n\n" +
            // LATE, declared after `fkcSetup*()`, still reaches gmazzo: its route is lazy.
            "val fields = listOf(\n" +
            "    BuildConfig.QUOTED, BuildConfig.BIG, BuildConfig.LATE, BuildConfig.ROOT,\n)",
    ),
    BUILDKONFIG(
        "id(\"com.codingfeline.buildkonfig\") version \"0.24.1\"",
        // fluxo's packageName convention: the namespace, here the group.
        "val fields = listOf(BuildKonfig.QUOTED, BuildKonfig.BIG, BuildKonfig.ROOT)",
    ),
    NONE(null, null),
}
