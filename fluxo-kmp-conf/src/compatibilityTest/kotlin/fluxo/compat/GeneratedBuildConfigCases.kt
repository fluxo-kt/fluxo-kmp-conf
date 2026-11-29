package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A Kotlin/JVM module's `buildConfigField` declarations reach the generator it applies: with
 * gmazzo's plugin, app code must compile against the generated class, which fails if fluxo's
 * reflective call no longer matches the plugin's API, if a `String` is passed as a code
 * expression instead of a literal (the quote would break the generated source), or if a lazy
 * `Long` loses its type. Without a generator, the build must warn that nothing generates them.
 */
internal fun runGeneratedBuildConfigCase(row: Map<String, String>, tempDir: Path) {
    for (withGenerator in listOf(true, false)) {
        val name = "build-config" + if (withGenerator) "-gmazzo" else "-none"
        val output = runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-$name",
            projectDir = tempDir.resolve("${row.getValue("id")}-$name"),
            tasks = listOf(if (withGenerator) "compileKotlin" else "help"),
            forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        ) {
            var script = markerKotlinJvmBuildScript(row).replace(
                "enablePublication = false",
                "enablePublication = false\n" +
                    "    buildConfigField(\"QUOTED\", \"a\\\"b\")\n" +
                    "    buildConfigField(\"BIG\", Long::class, " +
                    "providers.provider { 4_000_000_000L })",
            )
            if (withGenerator) {
                script = script.replace(
                    "plugins {",
                    "plugins {\n    id(\"com.github.gmazzo.buildconfig\") version \"$GMAZZO\"",
                )
            }
            it.resolve("build.gradle.kts").writeText(script)
            writeKotlinJvmSources(it)
            if (withGenerator) {
                // gmazzo's own package convention: `<group>.<project name>`.
                val import = "import compat.compat_build_config_gmazzo.BuildConfig"
                val fields = "val fields = listOf(BuildConfig.QUOTED, BuildConfig.BIG)"
                it.resolve("src/main/kotlin/compat").createDirectories().resolve("Fields.kt")
                    .writeText("package compat\n\n$import\n\n$fields\n")
            }
        }.output
        if (!withGenerator) {
            check("nothing generates them" in output) { "No warning without a generator:\n$output" }
        }
    }
}

/** The release fluxo's own build uses (catalog `build-config`). */
private const val GMAZZO = "6.1.2"
