package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.appendText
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
 */
internal fun runSpotlessWithDependencyGuardCase(row: Map<String, String>, tempDir: Path) {
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-spotless-guard",
        projectDir = tempDir.resolve(row.getValue("id") + "-spotless-guard"),
        tasks = listOf("dependencyGuardBaseline", "spotlessCheck"),
        arguments = listOf("--continue"),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        assertTasksSucceed = false,
        createsBaseline = true,
    ) { projectDir ->
        projectDir.resolve("settings.gradle.kts").appendText("\ninclude(\":lib\")\n")
        projectDir.resolve(".editorconfig")
            .writeText("root = true\n\n[*.{kt,kts}]\nktlint_standard = disabled\n")
        projectDir.resolve("build.gradle.kts").writeText(
            markerKotlinJvmBuildScript(row).replace("setupVerification = false", SPOTLESS_ON),
        )
        val lib = projectDir.resolve("lib")
        writeKotlinJvmSources(lib)
        lib.resolve("build.gradle.kts").writeText(
            """
            plugins { id("org.jetbrains.kotlin.jvm") }

            fkcSetupKotlin {}
            """.trimIndent(),
        )
    }
}
