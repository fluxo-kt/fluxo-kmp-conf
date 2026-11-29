package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.gradle.testkit.runner.TaskOutcome

/**
 * Publication enabled but fluxo's setup can't run because the project has no version. A
 * publishing build must fail with that cause, not run on with an error line and stop later at a
 * missing task; a build that doesn't publish keeps passing, as it did before, with a warning that
 * names the cause and its fix.
 */
internal fun runPublicationSetupFailureCase(row: Map<String, String>, tempDir: Path) {
    val cause = "Publication of ':' has no version"
    fun case(tasks: List<String>, expectFailure: List<String>) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kotlin-jvm-publication",
        projectDir = tempDir.resolve(row.getValue("id") + "-publication-no-version"),
        tasks = tasks,
        expectFailure = expectFailure,
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        assertTasksSucceed = expectFailure.isEmpty(),
    ) { projectDir ->
        projectDir.resolve("build.gradle.kts").writeText(publicationBuildScript(row))
        writeKotlinJvmSources(projectDir)
    }.output

    val output = case(listOf("publishToMavenLocal"), expectFailure = listOf(cause))
    val whatWentWrong = output.substringAfter("* What went wrong:").substringBefore("* Try:")
    check(cause in whatWentWrong) { "The build must fail with:\n$output" }
    // Not publishing: one warning with the cause and its fix, no error line.
    val help = case(listOf("help"), expectFailure = emptyList())
    check(help.lines().any { it.startsWith("w: ") && cause in it }) {
        "Expected a warning with '$cause':\n$help"
    }
    check(help.lines().none { it.startsWith("e: ") }) { "Error line:\n$help" }
    // The same warning reaches Gradle's Problems API, so the problems report lists it.
    val report = tempDir.resolve(row.getValue("id") + "-publication-no-version")
        .resolve("build/reports/problems/problems-report.html").toFile()
    check(report.isFile && "setup-step-skipped" in report.readText()) {
        "No 'setup-step-skipped' in $report"
    }
}

/** Gradle's own publishing and no project version. */
private fun publicationBuildScript(row: Map<String, String>) =
    """
    plugins {
        id("org.jetbrains.kotlin.jvm") version "${row.getValue("kgpVersion")}"
        id("${pluginId()}") version "${pluginVersion()}"
    }

    group = "compat"

    fkcSetupKotlin {
        setupVerification = false
        enablePublication = true
        useVanniktechPublish = false
        enableGradleDoctor = false
        setupCoroutines = false
        publicationConfig()
    }
    """.trimIndent()

/**
 * Subprojects inherit `projectName`, the artifactId, from the root, so `:a` and `:b` both
 * publish `compat:lib` and the second upload overwrites the first; Gradle only logs that while
 * uploading. A publishing build must fail before any upload, naming both modules; a build that
 * publishes nothing warns. `:c` sets its own `projectName`, so it must not be reported. Each
 * module sets its own `version` while the root sets none, so the case also needs the module's
 * version to win over the root's `unspecified` (without that the build fails "has no version").
 */
internal fun runDuplicateCoordinatesCase(row: Map<String, String>, tempDir: Path) {
    val message = "both publish compat:lib"
    fun case(tasks: List<String>, expectFailure: List<String>) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-duplicate-coordinates",
        projectDir = tempDir.resolve(row.getValue("id") + "-duplicate-coordinates"),
        tasks = tasks,
        expectFailure = expectFailure,
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        assertTasksSucceed = expectFailure.isEmpty(),
    ) { root ->
        root.resolve("settings.gradle.kts").appendText("\ninclude(\":a\", \":b\", \":c\")\n")
        root.resolve("build.gradle.kts").writeText(
            "plugins {\n" +
                "    id(\"org.jetbrains.kotlin.jvm\") version \"${row.getValue("kgpVersion")}\"" +
                " apply false\n" +
                "    id(\"${pluginId()}\") version \"${pluginVersion()}\"\n}\n" +
                "fluxoConfiguration { projectName = \"lib\" }\n",
        )
        for (module in listOf("a", "b", "c")) {
            val dir = root.resolve(module).createDirectories()
            val own = if (module == "c") "        projectName = \"c\"\n" else ""
            dir.resolve("build.gradle.kts").writeText(
                "plugins { id(\"org.jetbrains.kotlin.jvm\") }\n" +
                    "group = \"compat\"\nversion = \"1.0.0\"\n" +
                    "fkcSetupKotlin {\n" +
                    "    setupVerification = false\n    enablePublication = true\n" +
                    "    useVanniktechPublish = false\n    enableGradleDoctor = false\n" +
                    "    setupCoroutines = false\n" + own + "}\n",
            )
            writeKotlinJvmSources(dir)
        }
    }.output

    val failed = case(listOf("publishToMavenLocal"), expectFailure = listOf(message))
    val whatWentWrong = failed.substringAfter("* What went wrong:").substringBefore("* Try:")
    check(":a" in whatWentWrong && ":b" in whatWentWrong && ":c " !in whatWentWrong) {
        "The build must fail naming :a and :b, never :c:\n$failed"
    }
    val help = case(listOf("help"), expectFailure = emptyList())
    check(help.lines().count { it.startsWith("w: ") && message in it } == 1) {
        "Expected one warning with '$message':\n$help"
    }
}

/**
 * Sigstore (`dev.sigstore.sign`) signs every publication in its publish chain and needs an OIDC
 * identity, so a release `publishToMavenLocal` must skip the sign task, under the configuration
 * cache, instead of asking for one. The GitHub OIDC variables point at a closed local port: a sign
 * task that runs fails at once instead of opening a browser.
 */
internal fun runSigstoreGateCase(row: Map<String, String>, tempDir: Path) {
    val result = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-sigstore-gate",
        projectDir = tempDir.resolve(row.getValue("id") + "-sigstore-gate"),
        tasks = listOf("publishToMavenLocal"),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
        environment = mapOf(
            "ACTIONS_ID_TOKEN_REQUEST_URL" to "http://127.0.0.1:9/token",
            "ACTIONS_ID_TOKEN_REQUEST_TOKEN" to "compat",
        ),
    ) { projectDir ->
        val script = publicationBuildScript(row)
            .replace("plugins {", "plugins {\n    id(\"dev.sigstore.sign\") version \"2.3.0\"")
            .replace("group = \"compat\"", "group = \"compat\"\nversion = \"1.0.0\"")
        projectDir.resolve("build.gradle.kts").writeText(script)
        writeKotlinJvmSources(projectDir)
    }
    val sign = result.tasks.filter { it.path.startsWith(":sigstoreSign") }
    check(sign.isNotEmpty() && sign.all { it.outcome == TaskOutcome.SKIPPED }) {
        "Sigstore sign tasks must be skipped on a local publish: $sign\n${result.output}"
    }
}
