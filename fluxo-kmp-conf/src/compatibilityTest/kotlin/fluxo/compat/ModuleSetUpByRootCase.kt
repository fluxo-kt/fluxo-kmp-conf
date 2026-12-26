package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * `subprojects { fkcSetup*() }` in the root script sets each module up before the module's own
 * `plugins {}` block runs. A module that declares Vanniktech's publishing plugin there must publish
 * through it, next to modules that don't. One that declares the other Detekt line fails, and
 * the build has to say why.
 *
 * Modules without the plugin are set up only after their script, when Kotlin and Gradle have
 * already named their publications: each multiplatform target and the plugin marker must keep
 * an id of its own. `multi-own` sets itself up, for the same names in the ordinary style.
 *
 * With Vanniktech's plugin only in the module, fluxo can't use it and must say where to add it.
 */
internal fun runModuleSetUpByRootCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve(row.getValue("id") + "-set-up-by-root")
    val repo = projectDir.resolve("m2")
    val output = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-set-up-by-root",
        projectDir = projectDir,
        tasks = PUBLISHED_IDS.keys.map { "$it:publishToMavenLocal" },
        arguments = listOf("-Dmaven.repo.local=$repo", "-PFLUXO_EXPLAIN=true"),
    ) { dir ->
        writeModules(row, dir, rootPlugin = "$VANNIKTECH apply false")
    }.output
    for ((module, ids) in PUBLISHED_IDS) {
        for (id in ids) {
            val (group, artifact) = id.split(':')
            val published = repo.resolve("${group.replace('.', '/')}/$artifact/1.0")
                .resolve("$artifact-1.0.pom")
            check(published.exists()) { "No $published:\n$output" }
            // Only fluxo writes the description, whichever plugin publishes.
            val pom = published.readText()
            check("<description>From fluxo</description>" in pom) { "$published:\n$pom" }
        }
        check(module == "central" || "[:$module] publication = Gradle maven-publish" in output) {
            output
        }
    }
    // No id beyond these: a target left with its module's name would add `multi-jvm`.
    val found = repo.toFile().walk().count { it.extension == "pom" }
    check(found == PUBLISHED_IDS.values.flatten().size) { "$found POMs in $repo:\n$output" }
    check("[:central] publication = Gradle maven-publish" !in output) { output }

    fun fail(name: String, task: String, rootPlugin: String, message: String) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-set-up-by-root",
        projectDir = tempDir.resolve(row.getValue("id") + "-set-up-by-root-" + name),
        tasks = listOf(task),
        arguments = listOf("-Dmaven.repo.local=$repo"),
        expectFailure = listOf(message),
    ) { dir -> writeModules(row, dir, rootPlugin, detekt = name == "detekt") }
    val publish = "central:publishToMavenLocal"
    fail("hidden", publish, "", "fluxo can't set up the publication of ':central'")
    fail("detekt", "help", "$VANNIKTECH apply false", "Remove io.gitlab.arturbosch.detekt from")
}

/** What each module publishes; the multiplatform ones have two targets. */
private val PUBLISHED_IDS = mapOf(
    "central" to listOf("compat:x-central"),
    "plain" to listOf("compat:x-plain"),
    "plugin" to listOf("compat:x-plugin", "compat.demo:compat.demo.gradle.plugin"),
    "multi" to listOf("compat:x-multi", "compat:x-multi-jvm", "compat:x-multi-js"),
    "multi-own" to
        listOf("compat:x-multi-own", "compat:x-multi-own-jvm", "compat:x-multi-own-js"),
)

private fun writeModules(
    row: Map<String, String>,
    dir: Path,
    rootPlugin: String,
    detekt: Boolean = false,
) {
    val modules = PUBLISHED_IDS.keys + if (detekt) setOf("detekt1") else emptySet()
    dir.resolve("settings.gradle.kts").writeText(
        markerSettingsScript("compat-set-up-by-root") + "\n" +
            modules.joinToString("\n") { "include(\":$it\")" } + "\n",
    )
    dir.resolve("build.gradle.kts").writeText(
        """
        plugins {
            id("org.jetbrains.kotlin.jvm") version "${row["kgpVersion"]}" apply false
            $rootPlugin
            id("${pluginId()}") version "${pluginVersion()}"
        }

        subprojects {
            group = "compat"
            version = "1.0"
            description = "From fluxo"
            when (name) {
                "multi-own" -> {}
                "multi" -> $MULTIPLATFORM_SETUP
                "plugin" -> {
                    pluginManager.apply("java-gradle-plugin")
                    fkcSetupGradlePlugin(
                        pluginName = "demo",
                        pluginClass = "compat.P",
                        config = { $PUBLISHED },
                    )
                }
                else -> fkcSetupKotlin(
                    config = {
                        $PUBLISHED
                        setupVerification = name == "detekt1"
                        enablePublication = name != "detekt1"
                    },
                )
            }
        }
        """.trimIndent(),
    )
    val plugins = mapOf(
        "central" to VANNIKTECH,
        "detekt1" to "id(\"io.gitlab.arturbosch.detekt\")",
        "multi-own" to "id(\"org.jetbrains.kotlin.multiplatform\")",
    )
    for (module in modules) {
        val lib = dir.resolve(module).createDirectories()
        val setup = if (module == "multi-own") MULTIPLATFORM_SETUP else ""
        lib.resolve("build.gradle.kts")
            .writeText("plugins { ${plugins[module].orEmpty()} }\n$setup\n")
        if (module != "plugin") writeKotlinJvmSources(lib)
    }
}

/** The artifactId differs from the module's name, so a target's id has to be rewritten. */
private const val PUBLISHED =
    "setupVerification = false; enablePublication = true; projectName = \"x-\" + name"

private const val MULTIPLATFORM_SETUP =
    "fkcSetupMultiplatform(config = { $PUBLISHED }, kmp = { jvm(); js() })"

private const val VANNIKTECH = "id(\"com.vanniktech.maven.publish\") version \"0.37.0\""
