package fluxo.compat

import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val PLUGIN_ID = "compat.compat-plugin"
private const val PLUGIN_CLASS = "compat.CompatPlugin"

/**
 * A Gradle-plugin module set up with `fkcSetupGradlePlugin`. The jar's plugin descriptor is what
 * Gradle reads to apply a plugin by ID, so it must carry the requested ID, not the bare
 * declaration name (Gradle 9.4+ pre-fills a declaration's ID with its name).
 *
 * Returns the cases a Gradle-plugin row runs, by name. Each becomes its own dynamic test with
 * its own project directory, so the JUnit pool runs them side by side; run in sequence, the
 * newest row's five builds made it the suite's slowest test by far.
 */
internal fun gradlePluginCases(row: Map<String, String>): List<Pair<String, (Path) -> Unit>> {
    val cases = mutableListOf<Pair<String, (Path) -> Unit>>(
        "" to { dir -> buildAndCheckGradlePlugin(row, dir.resolve(row.getValue("id"))) },
    )
    // A Kotlin newer than the running Gradle's embedded one is the case that breaks loading: the
    // newest row's Gradle embeds a Kotlin as new as its KGP, so it runs once more on the oldest
    // supported Gradle. A row that pins the language version has nothing to derive.
    if (row.getValue("kotlinLangVersion") == "-") {
        val oldGradle = row + ("gradleVersion" to OLDEST_SUPPORTED_GRADLE)
        cases += "gradle-floor" to { dir ->
            buildAndCheckGradlePlugin(oldGradle, dir.resolve(row.getValue("id") + "-gradle-floor"))
        }
    }
    if (row.kgpMinor() >= KGP_ABI_VALIDATION) {
        cases += "kgp-abi" to { dir -> runKgpAbiCase(row, dir) }
    }
    if (row.kgpMinor() >= NEWEST_TESTED_KOTLIN) {
        cases += "publication" to { dir -> runPublicationWithoutVanniktechCase(row, dir) }
        cases += "no-central" to { dir -> runNoMavenCentralCase(row, dir) }
        cases += "snapshot" to { dir -> runSnapshotVersionCase(row, dir) }
        cases += "portal-metadata" to { dir -> runPortalMetadataCase(row, dir) }
    }
    return cases
}

/**
 * The Plugin Portal rejects a plugin without a namespaced id, display name, description,
 * implementation class, tags, website or VCS URL, and plugin-publish checks that only inside
 * `publishPlugins`, after the release tag. A published plugin module missing them must fail
 * `checkPluginPortalMetadata` naming every field at once, and pass once all are set (fluxo
 * derives the URLs from `githubProject`).
 */
private fun runPortalMetadataCase(row: Map<String, String>, tempDir: Path) {
    fun run(complete: Boolean) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-gradle-plugin-consumer",
        projectDir = tempDir.resolve(row.getValue("id") + "-portal-" + complete),
        tasks = listOf("checkPluginPortalMetadata"),
        // Without the cache Gradle resolves task inputs while the task runs, where reading a
        // project fails from Gradle 10: `assertNoOwnDeprecations` sees that only here.
        arguments = listOf("--no-configuration-cache"),
        expectFailure = if (complete) emptyList() else listOf("Plugin Portal would reject"),
        assertTasksSucceed = complete,
    ) {
        var script = gradlePluginBuildScript(row)
            .replace("enablePublication = false", "publicationConfig()")
        if (complete) {
            script = script.replace(
                "pluginClass = \"$PLUGIN_CLASS\")",
                "pluginClass = \"$PLUGIN_CLASS\", displayName = \"Compat\", " +
                    "tags = listOf(\"compat\"))",
            ).replace(
                "publicationConfig()",
                "githubProject = \"$GITHUB_PROJECT\"\n    description = \"Compat plugin\"\n" +
                    "    publicationConfig()",
            )
        }
        it.resolve("build.gradle.kts").writeText(script)
        writeCompatPluginSource(it)
    }.output
    run(complete = true)
    val output = run(complete = false)
    val expected = listOf(
        "gradlePlugin.website is not set",
        "gradlePlugin.vcsUrl is not set",
        "plugin 'compat-plugin': displayName is not set",
        "plugin 'compat-plugin': description is not set",
        "plugin 'compat-plugin': tags are empty",
    )
    val missing = expected.filter { it !in output }
    check(missing.isEmpty()) { "One failure must name every problem; missing $missing:\n$output" }
}

/**
 * A SNAPSHOT version is stamped with the current commit only when the build publishes. Reading
 * the commit runs git, and git's output is a configuration-cache input, so stamping it in every
 * build made each new commit discard the cache of ordinary builds.
 */
private fun runSnapshotVersionCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve(row.getValue("id") + "-snapshot")
    val repo = projectDir.resolve("m2")
    fun run(tasks: List<String>) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-gradle-plugin-consumer",
        projectDir = projectDir,
        tasks = tasks,
        arguments = listOf("-Dmaven.repo.local=$repo"),
    ) {
        val script = gradlePluginBuildScript(row)
            .replace("version = \"1.0.0\"\n", "")
            .replace(
                "enablePublication = false",
                "this.version = \"1.2-SNAPSHOT\"\n    publicationConfig()",
            )
        it.resolve("build.gradle.kts").writeText(script)
        writeCompatPluginSource(it)
    }

    // Its own repository, so the commits are the case's, not those of the checkout around it.
    fun git(vararg args: String): String {
        val config = listOf(
            "user.name=compat",
            "user.email=compat@invalid",
            "commit.gpgSign=false",
        )
        val command = listOf("git") + config.flatMap { listOf("-c", it) } + args
        val process = ProcessBuilder(command)
            .directory(projectDir.toFile())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $output" }
        return output
    }

    Files.createDirectories(projectDir)
    git("init", "-q")
    git("commit", "-q", "--allow-empty", "-m", "first")
    run(listOf("help"))
    git("commit", "-q", "--allow-empty", "-m", "second")
    val reused = run(listOf("help")).output
    check("Configuration cache entry reused" in reused) {
        "A new commit discarded the configuration cache of a non-publishing build:\n$reused"
    }

    run(listOf("publishToMavenLocal"))
    val stamped = "1.2-${git("rev-parse", "--short=7", "HEAD")}-SNAPSHOT"
    val published = Files.walk(repo).use { s -> s.filter(Files::isRegularFile).toList() }
    check(published.any { it.toString().endsWith("compat-plugin-$stamped.pom") }) {
        "No POM at the commit-stamped version $stamped; published: $published"
    }
}

/**
 * Gradle resolves plugins from the Plugin Portal, so a Gradle plugin module gets no Maven
 * Central tasks from fluxo even with the Vanniktech plugin applied. A build that wants Central
 * asks Vanniktech for it, which also proves the task listing shows those tasks when they exist.
 */
private fun runNoMavenCentralCase(row: Map<String, String>, tempDir: Path) {
    fun taskList(suffix: String, extra: String) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-gradle-plugin-consumer",
        projectDir = tempDir.resolve(row.getValue("id") + suffix),
        tasks = listOf("tasks"),
        arguments = listOf("--all"),
    ) {
        val script = gradlePluginBuildScript(row)
            .replace(
                "id(\"com.gradle.plugin-publish\")",
                "id(\"com.vanniktech.maven.publish\") version \"0.37.0\"\n    " +
                    "id(\"com.gradle.plugin-publish\")",
            )
            .replace("enablePublication = false", "publicationConfig()")
        it.resolve("build.gradle.kts").writeText(script + extra)
        writeCompatPluginSource(it)
    }.output

    val default = taskList("-no-central", "")
    check("publishPlugins" in default) { "No Plugin Portal task:\n$default" }
    check(CENTRAL_TASK !in default) { "Maven Central set up for a Gradle plugin:\n$default" }
    val asked = taskList("-asked", "\nmavenPublishing { publishToMavenCentral() }\n")
    check(CENTRAL_TASK in asked) { "The build asked for Maven Central, no task:\n$asked" }
}

private const val CENTRAL_TASK = "publishToMavenCentral"

/**
 * Publication on, the version given only to fluxo, and the Vanniktech plugin (fluxo's default
 * publisher) not applied: fluxo must fall back to its own maven-publish setup. It once only logged
 * the missing plugin, so the project version stayed unset and the plugin marker was published as
 * `unspecified`.
 */
private fun runPublicationWithoutVanniktechCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve(row.getValue("id") + "-publication")
    val repo = projectDir.resolve("m2")
    fun run(tasks: List<String>, expectFailure: List<String> = emptyList()) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-gradle-plugin-consumer",
        projectDir = projectDir,
        tasks = tasks,
        arguments = listOf("-Dmaven.repo.local=$repo"),
        expectFailure = expectFailure,
    ) {
        val script = gradlePluginBuildScript(row)
            .replace("version = \"1.0.0\"\n", "")
            .replace(
                "enablePublication = false",
                "this.version = \"1.2.3\"\n" +
                    "    githubProject = \"$GITHUB_PROJECT\"\n    publicationConfig()",
            )
        it.resolve("build.gradle.kts").writeText(script + "\n" + PUBLICATION_EXTRAS_SCRIPT)
        it.resolve("LICENSE.md").writeText("# MIT License\n\nCopyright (c) 2026 Compat\n")
        it.resolve("NOTICE").writeText("Compat notice\n")
        it.resolve("LICENSE-EXTRA").writeText("Extra license\n")
        writeCompatPluginSource(it)
    }
    // A release version without a signing key: an upload is refused before it starts, while a
    // `file:` repository (local checks) accepts it.
    run(listOf("publishAllPublicationsToRemoteRepository"), expectFailure = UNSIGNED_REFUSAL)
    val output =
        run(listOf("publishToMavenLocal", "publishAllPublicationsToChecksRepository", "packKlib"))
            .output
    val marker = repo.resolve(
        "compat/compat-plugin/$PLUGIN_ID.gradle.plugin/1.2.3/$PLUGIN_ID.gradle.plugin-1.2.3.pom",
    )
    val published = Files.walk(repo).use { s -> s.filter(Files::isRegularFile).toList() }
    check(Files.exists(marker)) { "No plugin marker at version 1.2.3; published: $published" }

    // The POM must be valid for Maven Central and point at the project. Project-level elements
    // precede `<licenses>`; `<scm>` has a `<url>` of its own. All problems are reported at once.
    val pom = published.single { it.toString().endsWith("1.2.3.pom") && it != marker }.readText()
    val sourcesJar = published.single { it.toString().endsWith("-sources.jar") }
    val sources = ZipFile(sourcesJar.toFile()).use { zip ->
        zip.entries().asSequence().map { it.name }.toList()
    }
    val problems = listOfNotNull(
        "POM url isn't the project's".takeUnless {
            "<url>https://github.com/$GITHUB_PROJECT</url>" in pom.substringBefore("<licenses>")
        },
        "POM license has a <distribution> (fluxo writes none)".takeUnless {
            "<distribution>" !in pom
        },
        "POM scm connection isn't https".takeUnless {
            "<connection>scm:git:https://github.com/$GITHUB_PROJECT.git</connection>" in pom
        },
        // Added to the source set after fluxo configured the module.
        "sources jar lacks the generated source".takeUnless { "compat/Generated.kt" in sources },
        "no warning about LICENSE-EXTRA, which no archive gets".takeUnless {
            output.lines().any { it.startsWith("w: ") && "LICENSE-EXTRA" in it }
        },
        "POM license isn't the one in LICENSE.md".takeUnless {
            Regex(
                "<name>MIT License</name>\\s*" +
                    "<url>https://github.com/$GITHUB_PROJECT/blob/v1.2.3/LICENSE.md</url>",
            ).containsMatchIn(pom)
        },
    ) + licenseEntryProblems(
        published.filter { it.toString().endsWith(".jar") } +
            // A list, because a `Path` is an iterable of its own folder names.
            listOf(projectDir.resolve("build/klib/compat.klib")),
    )
    check(problems.isEmpty()) { "$problems\n$pom\n$sourcesJar: $sources" }
}

/** Each archive must hold the license and the notice exactly once, the library's license too. */
private fun licenseEntryProblems(archives: List<Path>): List<String> = archives.flatMap { file ->
    val texts = ZipInputStream(Files.newInputStream(file)).use { zip ->
        generateSequence { zip.nextEntry }
            .map { it.name to zip.readBytes().decodeToString().substringBefore("\n") }
            .filter { (name) -> name == "META-INF/LICENSE" || name == "META-INF/NOTICE" }
            .toList()
    }
    val expected = listOfNotNull(
        "META-INF/LICENSE" to "# MIT License",
        ("META-INF/LICENSE" to "Library license").takeIf { file.toString().endsWith(".klib") },
        "META-INF/NOTICE" to "Compat notice",
    )
    val same = texts.sortedBy { "$it" } == expected.sortedBy { "$it" }
    listOfNotNull("$file: $texts".takeUnless { same })
}

private const val GITHUB_PROJECT = "fluxo-kt/compat"

/** A task-generated source directory (as code generators add) and two repositories. */
private val PUBLICATION_EXTRAS_SCRIPT = """
    val generateCompatSource = tasks.register("generateCompatSource") {
        val dir = layout.buildDirectory.dir("generated/compat")
        outputs.dir(dir)
        doLast {
            val file = dir.get().file("compat/Generated.kt").asFile
            file.parentFile.mkdirs()
            file.writeText("package compat\n\ninternal const val GENERATED = 1\n")
        }
    }
    kotlin.sourceSets.named("main") { kotlin.srcDir(generateCompatSource) }

    // The two ways a build packs its license files by hand; fluxo packs the same files.
    tasks.withType<org.gradle.jvm.tasks.Jar>().configureEach {
        metaInf { from("LICENSE.md") { rename { "LICENSE" } } }
        from("NOTICE") { into("META-INF") }
    }
    // Kotlin packs native klibs with a plain Zip task. This one also holds a library's license.
    val libraryLicense = tasks.register("libraryLicense") {
        val dir = layout.buildDirectory.dir("library")
        outputs.dir(dir)
        doLast { dir.get().file("LICENSE").asFile.writeText("Library license\n") }
    }
    tasks.register<Zip>("packKlib") {
        from(libraryLicense) { into("META-INF") }
        archiveFileName.set("compat.klib")
        archiveExtension.set("klib")
        destinationDirectory.set(layout.buildDirectory.dir("klib"))
    }

    publishing.repositories.maven {
        name = "checks"
        url = uri(layout.buildDirectory.dir("checks-repo"))
    }
    publishing.repositories.maven {
        name = "remote"
        url = uri("https://example.invalid/repo")
    }
""".trimIndent()

private val UNSIGNED_REFUSAL = listOf("Refusing to publish non-snapshot compat:compat-plugin:1.2.3")

/** The first Kotlin whose own ABI validation fluxo uses. */
private val KGP_ABI_VALIDATION = KotlinVersion(2, 2)

/**
 * On Kotlin 2.2+ ABI validation runs on the Kotlin Gradle plugin's engine, with no BCV declared:
 * BCV's `apiDump` writes the dump, `check` runs the KGP check, and `apiCheck` fails on an API
 * change the dump doesn't have.
 */
private fun runKgpAbiCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve(row.getValue("id") + "-kgp-abi")
    fun run(
        tasks: List<String>,
        extraSource: String = "",
        expectFailure: List<String> = emptyList(),
    ) = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-gradle-plugin-consumer",
        projectDir = projectDir,
        tasks = tasks,
        arguments = listOf("-PFLUXO_EXPLAIN=true"),
        expectFailure = expectFailure,
    ) {
        it.resolve("build.gradle.kts").writeText(
            gradlePluginBuildScript(row).replace("enableApiValidation = false", ""),
        )
        writeCompatPluginSource(it, extraSource)
    }

    val dumpOutput = run(listOf("apiDump")).output
    check("ABI validation engine = Kotlin Gradle plugin" in dumpOutput) { dumpOutput }
    val dump = projectDir.resolve("api/compat-gradle-plugin-consumer.api")
    check(Files.exists(dump) && "compat/CompatPlugin" in dump.toFile().readText()) {
        "apiDump wrote no dump with the plugin class at $dump\n$dumpOutput"
    }
    run(listOf("check")).assertTaskSuccess(":checkKotlinAbi")
    run(
        listOf("apiCheck"),
        extraSource = "\npublic fun compatAdded(): Int = 1\n",
        expectFailure = listOf("ABI has changed", "compatAdded"),
    )
}

private fun buildAndCheckGradlePlugin(row: Map<String, String>, projectDir: Path) {
    val output = runConsumerCase(
        row,
        projectDir.parent,
        rootProjectName = "compat-gradle-plugin-consumer",
        projectDir = projectDir,
    ) {
        it.resolve("build.gradle.kts").writeText(gradlePluginBuildScript(row))
        writeCompatPluginSource(it)
    }.output

    val jar = projectDir.resolve("build/libs").toFile().listFiles().orEmpty().single()
    val descriptor = ZipFile(jar).use { zip ->
        val names = zip.entries().asSequence().map { it.name }
            .filter { it.startsWith("META-INF/gradle-plugins/") && !it.endsWith("/") }.toList()
        check(names == listOf("META-INF/gradle-plugins/$PLUGIN_ID.properties")) {
            "Expected only the descriptor for '$PLUGIN_ID' in ${jar.name}, found $names"
        }
        Properties().apply { zip.getInputStream(zip.getEntry(names.single())).use(::load) }
    }
    check(descriptor.getProperty("implementation-class") == PLUGIN_CLASS) { "$descriptor" }

    // A Gradle plugin is loaded by the Gradle that runs it, whose embedded Kotlin reads metadata
    // only up to its own version, so the plugin must compile at that version or lower: the
    // embedded Kotlin of the building Gradle, capped by the consumer's Kotlin.
    val embedded = output.substringAfter(EMBEDDED_KOTLIN_MARKER).substringBefore('\n')
    val expected = listOf(embedded, row.getValue("kgpVersion"))
        .map { it.split('.').take(2).joinToString(".") }
        .minWith(compareBy({ it.substringBefore('.').toInt() }, { it.substringAfter('.').toInt() }))
    val metadata = ZipFile(jar).use { zip ->
        val entry = zip.entries().asSequence().single { it.name.endsWith(".kotlin_module") }
        // Header: the count of version ints, then the metadata version.
        DataInputStream(zip.getInputStream(entry)).use { data ->
            List(data.readInt()) { data.readInt() }.take(2).joinToString(".")
        }
    }
    check(metadata == expected) {
        "Gradle plugin compiled with Kotlin metadata $metadata; Gradle embeds Kotlin $embedded, " +
            "so it must be $expected or lower to load on the Gradle that built it.\n$output"
    }
}

private fun writeCompatPluginSource(projectDir: Path, extraSource: String = "") {
    val sources = projectDir.resolve("src/main/kotlin/compat")
    Files.createDirectories(sources)
    sources.resolve("CompatPlugin.kt").writeText(
        """
        package compat

        import org.gradle.api.Plugin
        import org.gradle.api.Project

        // `group` resolves only with sam-with-receiver: Gradle's Action has an implicit receiver.
        public class CompatPlugin : Plugin<Project> {
            override fun apply(target: Project) {
                target.tasks.register("compatHello") { group = "compat" }
            }
        }

        // A top-level declaration makes the compiler write META-INF/*.kotlin_module.
        internal fun compatGreeting(): String = "compat"
        """.trimIndent() + extraSource,
    )
}

private const val EMBEDDED_KOTLIN_MARKER = "FLUXO_COMPAT_EMBEDDED_KOTLIN="

/** The oldest Gradle the plugin supports (README "Targeted for"). */
private const val OLDEST_SUPPORTED_GRADLE = "9.0"

private fun gradlePluginBuildScript(row: Map<String, String>): String =
    """
    plugins {
        id("org.jetbrains.kotlin.jvm") version "${row.getValue("kgpVersion")}"
        id("com.gradle.plugin-publish") version "${row.getValue("pluginPublishVersion")}"
        id("${pluginId()}") version "${pluginVersion()}"
    }

    group = "compat"
    version = "1.0.0"

    // Build scripts run on Gradle's embedded Kotlin, so this is the version Gradle loads plugins with.
    println("$EMBEDDED_KOTLIN_MARKER" + KotlinVersion.CURRENT)

    fkcSetupGradlePlugin(pluginName = "compat-plugin", pluginClass = "$PLUGIN_CLASS") {
        setupVerification = false
        // On by default for Gradle plugins, and below Kotlin 2.2 it needs BCV declared by the
        // consumer; runKgpAbiCase covers it on 2.2+.
        enableApiValidation = false
        enablePublication = false
        enableGradleDoctor = false
        setupCoroutines = false
    }

    // fluxo applies sam-with-receiver to Gradle plugins. Its Gradle-side plugin runs against the
    // consumer's KGP API, so its jar must be that Kotlin version, never fluxo's own pin. (KGP
    // versions the compiler-side artifact itself, so the compiler classpath can't show this.)
    tasks.register("assertSamWithReceiverMatchesKotlin") {
        val kotlin = "${row.getValue("kgpVersion")}"
        val jar = plugins.single { it.javaClass.name.contains("SamWithReceiver") }
            .javaClass.protectionDomain.codeSource.location.path
        // Named `kotlin-sam-with-receiver-<version>[-gradle<N>].jar`, one variant per Gradle line.
        val jarVersion = jar.substringAfterLast('/').removeSuffix(".jar")
            .removePrefix("kotlin-sam-with-receiver-").substringBefore("-gradle")
        doLast {
            check(jarVersion == kotlin) {
                "sam-with-receiver Gradle plugin not on Kotlin " + kotlin + ": " + jar
            }
        }
    }
    """.trimIndent()
