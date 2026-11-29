package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The settings plugin fills only what the consumer left undeclared. A build with no dependency
 * repositories gets Maven Central and Google (a Google-only artifact resolves) and type-safe
 * project accessors (`projects` compiles); a build that declares its own list keeps exactly that
 * list, so the same Google-only artifact is not found.
 */
internal fun runSettingsDefaultsCase(row: Map<String, String>, tempDir: Path) {
    fun run(name: String, repositories: String, expectFailure: List<String> = emptyList()) =
        runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-settings-defaults-$name",
            projectDir = tempDir.resolve("${row.getValue("id")}-settings-$name"),
            tasks = listOf("resolveGoogleOnly"),
            expectFailure = expectFailure,
        ) { dir ->
            val settings = dir.resolve("settings.gradle.kts")
            val text = settings.readText()
            val block = Regex(
                "(dependencyResolutionManagement \\{\\s*repositoriesMode[^\\n]*\\n)" +
                    "\\s*repositories \\{[^}]*}",
            )
            check(block.containsMatchIn(text)) { "fixture settings changed shape:\n$text" }
            settings.writeText(text.replace(block) { it.groupValues[1] + repositories })
            dir.resolve("build.gradle.kts").writeText(GOOGLE_ONLY_BUILD)
        }

    run("defaults", repositories = "")
    run(
        "declared",
        repositories = "    repositories { mavenCentral() }",
        expectFailure = listOf("Could not find androidx.annotation:annotation-jvm"),
    )
}

private val GOOGLE_ONLY_BUILD = """
    plugins { java }

    // Exists only with TYPESAFE_PROJECT_ACCESSORS.
    val accessors = projects

    dependencies { implementation("androidx.annotation:annotation-jvm:1.9.1") }

    tasks.register("resolveGoogleOnly") {
        val files = configurations.compileClasspath.get().incoming.files
        doLast { println("RESOLVED " + files.files.size) }
    }
""".trimIndent()
