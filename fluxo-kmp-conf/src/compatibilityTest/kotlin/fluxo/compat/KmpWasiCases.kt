package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.gradle.testkit.runner.TaskOutcome

/**
 * A library with fluxo's default WASI setup must assemble, and its tests must really run: from
 * Kotlin 2.5.20 the Node.js runner calls a test entry point that WASI binaries no longer export,
 * so it runs nothing, and Kotlin turns each executable into a component, which fails for a
 * library because it has no `_start`. The report is read because only it names the tests run.
 */
internal fun runKmpWasiLibraryCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-wasi-${row.getValue("kgpVersion")}")
    val result = runKmpWasiConsumer(row, tempDir, projectDir, listOf("assemble", "wasmWasiTest"))
    val reports = projectDir.resolve("build/test-results").toFile().walk()
        .filter { it.isFile && it.name.endsWith(".xml") }
    check(reports.any { "adds" in it.readText() }) {
        "Kotlin ${row["kgpVersion"]}: no WASI test ran\n${result.output}"
    }
}

/**
 * An application must still get its WASI component without declaring the executable itself, also
 * when it sets `isApplication` below the setup call: read there, the value is not final yet, and
 * the component would be missing from a green build.
 */
internal fun runKmpWasiApplicationCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-wasi-app")
    val result = runKmpWasiConsumer(row, tempDir, projectDir, listOf("assemble"), app = true)
    val task = ":compileProductionExecutableKotlinWasmWasiComponentize"
    check(result.task(task)?.outcome == TaskOutcome.SUCCESS) {
        "$task was ${result.task(task)?.outcome}\n${result.output}"
    }
}

private fun runKmpWasiConsumer(
    row: Map<String, String>,
    tempDir: Path,
    projectDir: Path,
    tasks: List<String>,
    app: Boolean = false,
) = runConsumerCase(
    row,
    tempDir,
    rootProjectName = "compat-kmp-wasi",
    projectDir = projectDir,
    tasks = tasks,
    assertTasksSucceed = false,
) {
    // The test runtime is downloaded from a repository KGP adds to the project.
    val settings = it.resolve("settings.gradle.kts")
    settings.writeText(settings.readText().replace("FAIL_ON_PROJECT_REPOS", "PREFER_PROJECT"))
    it.resolve("build.gradle.kts").writeText(
        """
        plugins {
            id("org.jetbrains.kotlin.multiplatform") version "${row.getValue("kgpVersion")}"
            id("${pluginId()}") version "${pluginVersion()}"
        }

        fkcSetupMultiplatform(
            config = {
                setupVerification = false
                enablePublication = false
                enableGradleDoctor = false
                setupCoroutines = false
            },
            kmp = { wasmWasi() },
            kotlin = { sourceSets.commonTest.dependencies { implementation(kotlin("test")) } },
        )
        fluxoConfiguration { isApplication = $app }
        """.trimIndent(),
    )
    val main = if (app) "fun main() = println(\"wasi\")" else "fun wasi(): Int = 1"
    it.resolve("src/commonMain/kotlin").createDirectories().resolve("Wasi.kt")
        .writeText("package compat\n\n$main\n")
    it.resolve("src/commonTest/kotlin").createDirectories().resolve("WasiTest.kt").writeText(
        "package compat\n\nimport kotlin.test.Test\nimport kotlin.test.assertEquals\n\n" +
            "class WasiTest {\n    @Test\n    fun adds() = assertEquals(2, 1 + 1)\n}\n",
    )
}
