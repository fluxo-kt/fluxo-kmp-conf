package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * An `.editorconfig` edit must reach Spotless on the next build in the same Gradle daemon. ktlint
 * remembers the parsed file there, so formatting silently went on by the old rules. The second
 * build differs from the first only in that file and must report the violation.
 */
internal fun runSpotlessEditorConfigCase(row: Map<String, String>, tempDir: Path) {
    fun check(rules: String, violation: List<String>) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-spotless-editorconfig",
        projectDir = tempDir.resolve(row.getValue("id") + "-spotless-editorconfig"),
        tasks = listOf("spotlessKotlinCheck"),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        expectFailure = violation,
    ) { projectDir ->
        projectDir.resolve("build.gradle.kts").writeText(
            markerKotlinJvmBuildScript(row).replace("setupVerification = false", SPOTLESS_ON),
        )
        writeKotlinJvmSources(projectDir)
        projectDir.resolve("src/main/kotlin/compat/Semicolon.kt")
            .writeText("package compat\n\ninternal val semicolon = 1;\n")
        projectDir.resolve(".editorconfig").run {
            writeText("root = true\n\n[*.{kt,kts}]\nktlint_standard = disabled\n")
            appendText(rules)
        }
    }
    check(rules = "", violation = emptyList())
    check("ktlint_standard_no-semi = enabled\n", violation = listOf("Semicolon.kt"))
}

/**
 * Spotless and dependency-guard run in one build, as `check` runs them. dependency-guard declares
 * the project directory as its output, which Spotless reads, so without a declared order Gradle
 * fails the build. The root's Spotless also reads the module's directory, hence the module. The
 * module's guard also proves that its filter loads from the configuration cache without AGP.
 *
 * The root also configures the module through `subprojects`, before the settings plugin gave the
 * module fluxo; the module checks that this setup survives.
 *
 * A tool's dot-directory holds a file Spotless would reject, which must not fail the build, while
 * a CI workflow with the same defect must (the second build).
 */
internal fun runSpotlessWithDependencyGuardCase(row: Map<String, String>, tempDir: Path) {
    fun check(untidyWorkflow: Boolean) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-spotless-guard",
        projectDir = tempDir.resolve(row.getValue("id") + "-spotless-guard"),
        tasks = listOf("dependencyGuardBaseline", "spotlessCheck"),
        // Stored in parallel, the order Gradle stores the tasks of different modules in is open:
        // a formatter only the root had predeclared was then missing in a module.
        arguments = listOf("--continue", "-Dorg.gradle.configuration-cache.parallel=true"),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        assertTasksSucceed = false,
        createsBaseline = true,
        expectFailure = if (untidyWorkflow) listOf("ci.yml") else emptyList(),
    ) { projectDir ->
        projectDir.writeUntidyYaml(".some-tool/state/session.yml")
        if (untidyWorkflow) projectDir.writeUntidyYaml(".github/workflows/ci.yml")
        projectDir.resolve("settings.gradle.kts").appendText("\ninclude(\":lib\")\n")
        projectDir.resolve(".editorconfig")
            .writeText("root = true\n\n[*.{kt,kts}]\nktlint_standard = disabled\n")
        projectDir.resolve("build.gradle.kts").writeText(
            markerKotlinJvmBuildScript(row).replace("setupVerification = false", SPOTLESS_ON) +
                "\nsubprojects { fkcSetupRaw { projectName = \"from-root\" } }\n",
        )
        val lib = projectDir.resolve("lib")
        writeKotlinJvmSources(lib)
        lib.resolve("build.gradle.kts").writeText(
            """
            plugins { id("org.jetbrains.kotlin.jvm") }

            fkcSetupKotlin { check(projectName == "from-root") { "The root's setup is lost" } }
            """.trimIndent(),
        )
    }
    check(untidyWorkflow = false)
    check(untidyWorkflow = true)
}

private fun Path.writeUntidyYaml(path: String) = resolve(path).run {
    parent.createDirectories()
    writeText("name: untidy   \n")
}
