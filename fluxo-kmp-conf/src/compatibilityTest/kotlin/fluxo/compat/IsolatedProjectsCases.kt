package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * A build with Isolated Projects on runs fluxo's whole `check` over nested modules.
 *
 * Three modules, because with one there is no other project to touch, and one nested in another,
 * because its settings come from its parent's. `check` runs for real instead of `--dry-run`, so
 * the root's reports can be shown to hold what the modules wrote.
 *
 * The second build plants a violation inside `runCatching` and must fail. Without the
 * diagnostics property Gradle throws at the offending call, a caught exception hides it and the
 * build passes; if Gradle renames that property, only this build notices.
 *
 * The last two run without the settings plugin: modules then need it, and fluxo must say so
 * instead of leaving Gradle's message about `subprojects`; a lone project works without it.
 */
internal fun runIsolatedProjectsCase(row: Map<String, String>, tempDir: Path) {
    val dir = tempDir.resolve(row.getValue("id") + "-isolated-projects")
    val output = isolatedBuild(row, tempDir, dir, listOf("dependencyGuardBaseline")).output
    check(INHERITED in output) { ":lib:deep did not inherit :lib's and the root's:\n$output" }

    isolatedBuild(row, tempDir, dir, listOf("check", "resolveDependencies", "allDeps"))
    val tests = dir.resolve("build/tests-report-merged.xml")
    val reported = if (tests.exists()) tests.readText() else ""
    for (test in listOf("LibTest", "DeepTest", "AppTest")) {
        check(test in reported) { "The root's test report misses $test:\n$reported" }
    }
    val detekt = dir.resolve("build/detekt-merged.sarif")
    check(detekt.exists() && "\"results\"" in detekt.readText()) { "No merged Detekt report" }

    isolatedBuild(
        row,
        tempDir,
        dir,
        listOf("help"),
        arguments = listOf("-PplantViolation=true"),
        expectFailure = listOf(
            "cannot access 'Project.extensions' functionality on another project",
        ),
    )

    isolatedBuild(
        row,
        tempDir,
        dir,
        listOf("help"),
        expectFailure = listOf("id(\"${pluginId()}.settings\") version \"${pluginVersion()}\""),
        settingsPlugin = false,
    )
    isolatedBuild(row, tempDir, dir, listOf("help"), modules = "", settingsPlugin = false)
}

private fun isolatedBuild(
    row: Map<String, String>,
    tempDir: Path,
    projectDir: Path,
    tasks: List<String>,
    arguments: List<String> = emptyList(),
    expectFailure: List<String> = emptyList(),
    modules: String = "include(\":lib\", \":lib:deep\", \":app\")",
    settingsPlugin: Boolean = true,
) = runConsumerCase(
    row,
    tempDir,
    rootProjectName = "compat-isolated-projects",
    projectDir = projectDir,
    tasks = tasks,
    arguments = listOf(
        "--isolated-projects",
        "-Dorg.gradle.isolated-projects.diagnostics=true",
    ) + arguments,
    forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
    expectFailure = expectFailure,
    assertTasksSucceed = false,
    seedBaseline = false,
    createsBaseline = true,
) { dir ->
    dir.resolve("settings.gradle.kts").writeText(
        markerSettingsScript("compat-isolated-projects", settingsPlugin) + "\n$modules\n",
    )
    dir.resolve(".editorconfig")
        .writeText("root = true\n\n[*.{kt,kts}]\nktlint_standard = disabled\n")
    dir.resolve("build.gradle.kts").writeText(
        """
        plugins {
            id("org.jetbrains.kotlin.jvm") version "${row.getValue("kgpVersion")}" apply false
            id("${pluginId()}") version "${pluginVersion()}"
        }

        group = "compat"
        version = "1.0.0"

        fkcSetupRaw {
            setupCoroutines = false
            jvmTarget = "17"
            setupVerification = true
            enableSpotless = true
        }
        """.trimIndent(),
    )
    writeIsolatedModule(dir.resolve("lib"), "Lib", "enablePublication = true\n    explicitApi()")
    writeIsolatedModule(dir.resolve("app"), "App", "", "implementation(project(\":lib\"))")
    writeIsolatedModule(
        dir.resolve("lib/deep"),
        "Deep",
        "projectName = \"deep\"\n    explicitApi()",
        extra = """
        fluxoConfiguration {
            println("deep publishes=${'$'}enablePublication jvmTarget=${'$'}jvmTarget")
        }
        if (providers.gradleProperty("plantViolation").isPresent) {
            runCatching { rootProject.extensions.findByName("planted") }
        }
        """.trimIndent(),
    )
}

private const val INHERITED = "deep publishes=true jvmTarget=17"

private fun writeIsolatedModule(
    dir: Path,
    name: String,
    setup: String,
    dependency: String = "",
    extra: String = "",
) {
    // Explicit API mode wants the modifier; elsewhere it is redundant, a warning and so an error.
    val visibility = if ("explicitApi" in setup) "public " else ""
    val main = Files.createDirectories(dir.resolve("src/main/kotlin/compat"))
    val test = Files.createDirectories(dir.resolve("src/test/kotlin/compat"))
    dir.resolve("build.gradle.kts").writeText(
        """
plugins { id("org.jetbrains.kotlin.jvm") }

fkcSetupKotlin {
    $setup
}

dependencies {
    $dependency
    testImplementation(kotlin("test-junit5"))
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }

$extra
        """.trim() + "\n",
    )
    main.resolve("$name.kt").writeText(
        "package compat\n\n${visibility}class $name(${visibility}val title: String)\n",
    )
    test.resolve("${name}Test.kt").writeText(
        """
        package compat

        import kotlin.test.Test
        import kotlin.test.assertEquals

        internal class ${name}Test {
            @Test
            fun named() = assertEquals("$name", $name("$name").title)
        }
        """.trimIndent() + "\n",
    )
}
