package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * A JitPack build publishes under the coordinates JitPack serves (`<GROUP>.<ARTIFACT>`,
 * `<VERSION>`), overriding the configured ones: any other group or version leaves Gradle module
 * metadata pointing at variants JitPack never serves. The env values are passed as Gradle
 * properties, which fluxo reads the same way (`envOrPropValue`). The case reads the project's
 * coordinates after fluxo set them, so it fails whether the override is missing or leaks into a
 * build without `JITPACK=true`.
 */
internal fun runJitpackCoordinatesCase(row: Map<String, String>, tempDir: Path) {
    val print = """
        tasks.register("printCoordinates") {
            val coordinates = "${'$'}{project.group}:${'$'}{project.version}"
            doLast { println("COORDINATES " + coordinates) }
        }
    """.trimIndent()
    fun coordinates(name: String, vararg args: String): String {
        val (_, output) = runKotlinJvmVariant(
            row,
            tempDir,
            name,
            "group = \"io.example\"",
            "version = \"1.0.0\"",
            script = print,
            tasks = listOf("printCoordinates"),
            arguments = args.toList(),
        )
        return output.lineSequence().first { it.startsWith("COORDINATES ") }
    }
    val jitpack = coordinates(
        "jitpack",
        "-PJITPACK=true",
        "-PGROUP=com.github.example",
        "-PARTIFACT=lib",
        "-PVERSION=dev-abc1234-1",
    )
    check(jitpack == "COORDINATES com.github.example.lib:dev-abc1234-1") {
        "a JitPack build kept coordinates JitPack does not serve: $jitpack"
    }
    val plain = coordinates("no-jitpack", "-PGROUP=com.github.example", "-PVERSION=x")
    check(plain == "COORDINATES io.example:1.0.0") {
        "JitPack coordinates leaked into a build without JITPACK=true: $plain"
    }
}

/**
 * A CI build with verification metadata fails unless it verifies strictly, and
 * `ALLOW_LENIENT_CI_VERIFICATION` lets one lane opt out. Lenient mode with a metadata file that
 * pins nothing only warns, so the fixture still configures without the guard.
 */
internal fun runCiStrictVerificationCase(row: Map<String, String>, tempDir: Path) {
    for (name in listOf("ci-lenient", "ci-lenient-allowed")) {
        val gradleDir = tempDir.resolve("${row.getValue("id")}-$name/gradle").createDirectories()
        gradleDir.resolve("verification-metadata.xml").writeText(EMPTY_VERIFICATION_METADATA)
    }
    val lenient = listOf("-PCI=true", "--dependency-verification=lenient")
    runKotlinJvmVariant(
        row,
        tempDir,
        "ci-lenient",
        tasks = listOf("help"),
        arguments = lenient,
        expectFailure = listOf("CI builds must verify dependencies strictly"),
    )
    runKotlinJvmVariant(
        row,
        tempDir,
        "ci-lenient-allowed",
        tasks = listOf("help"),
        arguments = lenient + "-PALLOW_LENIENT_CI_VERIFICATION=true",
    )
}

private const val EMPTY_VERIFICATION_METADATA = """<?xml version="1.0" encoding="UTF-8"?>
<verification-metadata xmlns="https://schema.gradle.org/dependency-verification" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="https://schema.gradle.org/dependency-verification https://schema.gradle.org/dependency-verification/dependency-verification-1.3.xsd">
   <configuration>
      <verify-metadata>false</verify-metadata>
      <verify-signatures>false</verify-signatures>
   </configuration>
   <components/>
</verification-metadata>
"""

/**
 * A build on Kover's aggregated settings plugin, which has no log report, still gets the
 * `koverLog` line from fluxo. Without fluxo's task the build fails with "task not found", so the
 * case fails whether the task is missing or prints nothing.
 */
internal fun runKoverLogCase(row: Map<String, String>, tempDir: Path) {
    val (projectDir, output) = runKotlinJvmVariant(
        row,
        tempDir,
        "kover-log",
        // Kover aggregates only compilations that ran in the same build.
        tasks = listOf("compileKotlin", "koverLog"),
        // Kover's settings plugin instruments and reports only when coverage is enabled.
        arguments = listOf("-Pkover"),
        settings = { text ->
            check("plugins { " in text) { "fixture settings changed shape:\n$text" }
            text.replaceFirst(
                "plugins { ",
                "plugins { id(\"org.jetbrains.kotlinx.kover.aggregation\") version \"0.9.11\"; ",
            )
        },
    )
    check(Regex("Kover coverage: lines [0-9.]+% \\(\\d+/\\d+\\)").containsMatchIn(output)) {
        val xml = projectDir.resolve("build/reports/kover/report.xml")
        "koverLog printed no coverage line. Report:\n" +
            (if (xml.toFile().exists()) xml.readText() else "(missing)") + "\n\n$output"
    }
}
