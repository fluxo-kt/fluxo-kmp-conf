package fluxo.compat

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import org.gradle.testkit.runner.BuildResult

/**
 * Tripwires applied to every fixture run, so each row fails on what a strict consumer would hit:
 * - Gradle deprecations caused by the plugin under test, checked by [assertNoOwnDeprecations].
 *   Not `--warning-mode=fail`: that also fails on deprecations inside AGP, Compose or Detekt,
 *   which no change here can clear and which would keep every Android row red.
 * - `--configuration-cache` + `problems=fail`: a configuration-cache violation (this repo's own
 *   builds use `problems=warn`, which lets such violations pass silently).
 * - `android.debug.obsoleteApi`: AGP prints the caller of every obsolete API; the output check
 *   in [FORBIDDEN_OUTPUT_SIGNATURES] turns that print into a failure.
 * - The init script turns on the plugin's own `allWarningsAsErrors`. The plugin applies it only
 *   on CI or release builds, hence [TRIPWIRE_ENVIRONMENT]. Going through the consumer switch keeps
 *   the plugin's deliberate exclusions (tests, metadata, JS), so a fixture fails exactly where a
 *   strict consumer would, e.g. on a compiler flag that the consumer's Kotlin no longer knows.
 * - A `help` build needs none of the tasks FKC sets up and no dependency
 *   ([assertNoNeedlessWork]), and writes nothing ([assertNothingWritten]).
 *
 * The same script applies the row's `kotlinLangVersion`/`kotlinApiVersion` columns through the
 * plugin's root DSL, which every module inherits; `-` keeps the consumer's KGP default. Set
 * centrally because each fixture writes its own build scripts, and a column a fixture forgets to
 * read would claim coverage that never ran.
 */
internal fun tripwireArguments(
    projectDir: Path,
    row: Map<String, String>,
    arguments: List<String>,
): List<String> {
    val workers = checkNotNull(System.getProperty("fluxo.compat.workersPerBuild")) {
        "Run :plugin:compatibilityTest so each nested Gradle build gets its share of --max-workers"
    }
    val initScript = projectDir.resolve("fluxo-compat-tripwires.init.gradle.kts")
    val versionSetters = listOf("kotlinLangVersion", "kotlinApiVersion")
        .filter { row.getValue(it) != "-" }
        .joinToString("\n                ") { column ->
            val setter = "set" + column.replaceFirstChar(Char::uppercaseChar)
            val value = row.getValue(column)
            """conf.javaClass.getMethod("$setter", String::class.java).invoke(conf, "$value")"""
        }
    // The plugin under test may come only from this tree's local repository. The working version
    // can equal a released one, and a fixture's own `buildscript { repositories }` resolves the
    // plugin's module from there, not from `pluginManagement`: the Kotlin/JVM fixture silently
    // ran the Plugin Portal's 0.15.1 that way. Every other repository excludes these coordinates,
    // so a missing local copy fails as "could not find" instead of resolving a release. Content
    // filters, not `exclusiveContent`: Gradle rejects that in `pluginManagement` as soon as a
    // project declares `buildscript` repositories, a consumer shape the fixtures must keep.
    initScript.writeText(
        """
        val fluxoLocalRepo = java.io.File("${localMavenRepoPath()}").toURI().toString().trimEnd('/')
        fun RepositoryHandler.fluxoOnlyFromLocal() = all {
            if (this is MavenArtifactRepository && url.toString().trimEnd('/') != fluxoLocalRepo) {
                content {
                    excludeModule("io.github.fluxo-kt", "fluxo-kmp-conf")
                    excludeGroup("${pluginId()}")
                }
            }
        }
        beforeSettings { pluginManagement.repositories.fluxoOnlyFromLocal() }
        // The hook Isolated Projects allow, so those cases run under the same tripwires. Gradle
        // isolates the action: it can use nothing of this script, not even a function.
        gradle.lifecycle.beforeProject {
            val local = java.io.File("${localMavenRepoPath()}").toURI().toString().trimEnd('/')
            buildscript.repositories {
                maven(local)
                all {
                    if (this is MavenArtifactRepository && url.toString().trimEnd('/') != local) {
                        content {
                            excludeModule("io.github.fluxo-kt", "fluxo-kmp-conf")
                            excludeGroup("${pluginId()}")
                        }
                    }
                }
            }
            if (path == ":") pluginManager.withPlugin("${pluginId()}") {
                val conf = extensions.getByName("fluxoConfiguration")
                conf.javaClass.getMethod("setAllWarningsAsErrors", java.lang.Boolean::class.java)
                    .invoke(conf, true)
                $versionSetters
            }
            ${PRINT_NEEDLESS_WORK.takeIf { HELP_TASK in arguments }.orEmpty()}
        }
        """.trimIndent(),
    )
    return listOf(
        "--max-workers=$workers",
        "--warning-mode=all",
        "-Dorg.gradle.deprecation.trace=true",
        "--configuration-cache",
        "--configuration-cache-problems=fail",
        "-Pandroid.debug.obsoleteApi=true",
        "--init-script",
        initScript.toString(),
    )
}

internal val TRIPWIRE_ENVIRONMENT = mapOf("CI" to "true")

internal const val HELP_TASK = "help"
private const val NEEDLESS_TASK = "NEEDLESS-TASK "
private const val NEEDLESS_RESOLUTION = "NEEDLESS-RESOLUTION "

/**
 * Prints each task created for no reason in a `help` build, judged by the stack that created it:
 * - FKC's own code asked for it (a loop over tasks, `getByName`);
 * - it was created while being registered, which only an eager rule causes (`withType<T> { }`,
 *   `all { }`). Whose rule it is the stack can't say, so every such task counts, except those of
 *   Compose Hot Reload, which does this to its own.
 *
 * Gradle's publishing creates a publication's artifacts at once for anybody, so those don't count.
 *
 * Also prints each configuration that FKC's own code resolves, with the code that asked.
 */
private val PRINT_NEEDLESS_WORK = """
    configurations.configureEach {
        val configuration = name
        incoming.beforeResolve {
            val asker = Throwable().stackTrace.firstOrNull { it.className.startsWith("fluxo.") }
            if (asker != null) {
                println("$NEEDLESS_RESOLUTION${'$'}configuration of ${'$'}path, asked for by ${'$'}asker")
            }
        }
    }
    tasks.configureEach {
        val stack = Throwable().stackTrace
        // Gradle, the language runtimes and this script only pass the request on.
        val asker = stack.firstOrNull { frame ->
            listOf("org.gradle.", "java.", "jdk.", "kotlin.", "Fluxo_compat")
                .none(frame.className::startsWith)
        }
        val by = asker?.className.orEmpty()
        val between = stack.takeWhile { it != asker }
        val eagerRule = between.any { it.methodName == "register" } &&
            !by.startsWith("org.jetbrains.compose.reload.")
        val publishing = between.any { it.className.startsWith("org.gradle.api.publish.") }
        if (eagerRule || by.startsWith("fluxo.") && !publishing) {
            println("$NEEDLESS_TASK${'$'}path (${'$'}{this::class.java.simpleName}), asked for by ${'$'}asker")
        }
    }
"""

/**
 * What a `help` build creates or resolves, every build of every consumer does too, and nothing
 * else shows it.
 */
internal fun BuildResult.assertNoNeedlessWork() {
    val created = output.lines().filter { it.startsWith(NEEDLESS_TASK) }
    val resolved = output.lines().filter { it.startsWith(NEEDLESS_RESOLUTION) }
    check(created.isEmpty() && resolved.isEmpty()) {
        "This build did work it does not need. Set tasks up in `configureEach`, look up only " +
            "names the task graph holds, and pass a configuration to a task input instead of " +
            "reading its files while configuring:\n" + (created + resolved).joinToString("\n")
    }
}

/** Everything inside the `build` folders of [projectDir], except the reports of Gradle itself. */
internal fun builtPaths(projectDir: Path): Set<String> = projectDir.toFile().walkTopDown()
    .onEnter { it.name !in GRADLE_OWN_DIRS }
    .map { it.relativeTo(projectDir.toFile()).invariantSeparatorsPath }
    .filter { "build" in it.split('/').dropLast(1) && !it.endsWith("build/reports") }
    .toSet()

private val GRADLE_OWN_DIRS =
    setOf(".gradle", ".kotlin", "problems", "configuration-cache", "dependency-verification")

/**
 * A `help` build runs no task that writes. Whatever appears was written while configuring, which a
 * configuration-cache hit skips: after `clean` such a file is missing and nothing says so.
 */
internal fun assertNothingWritten(paths: Set<String>) {
    check(paths.isEmpty()) {
        "This build wrote files while configuring. Write them in a task:\n" +
            paths.joinToString("\n")
    }
}

/**
 * Fails when a Gradle deprecation printed by the build was triggered by our code.
 *
 * With `org.gradle.deprecation.trace` each deprecation message is followed by its stack trace.
 * The caller that matters is the first frame outside Gradle and the language runtimes: it is
 * the code that used the deprecated API. Ours means the plugin (`fluxo.*`, the top-level `Fkc`
 * facade) or the fixture's own scripts. Deprecations owned by AGP, Compose, Detekt and other
 * third parties are printed for the record, never failed: the fix is theirs.
 */
internal fun BuildResult.assertNoOwnDeprecations() {
    val lines = output.lines()
    val deprecations = lines.withIndex()
        .filter { (_, line) -> line.isGradleDeprecation() }
        .mapNotNull { (i, line) -> lines.callerAfter(i)?.let { "${line.trim()}\n    caller: $it" } }
    val (own, foreign) = deprecations.partition { entry ->
        OWN_FRAME_PREFIXES.any { "caller: $it" in entry }
    }
    if (foreign.isNotEmpty()) {
        val report = foreign.toSortedSet().joinToString("\n")
        println("Third-party Gradle deprecations (not failing):\n$report")
    }
    check(own.isEmpty()) { "Gradle deprecations caused by our code:\n" + own.joinToString("\n") }
}

/** First stack frame after line [index] that is outside Gradle and the language runtimes. */
private fun List<String>.callerAfter(index: Int): String? = asSequence().drop(index + 1)
    .takeWhile { it.trimStart().startsWith("at ") }
    // `at app//fluxo.X.y(F.kt:1)` → `fluxo.X.y`: the loader prefix ends at the last slash.
    .map { it.trimStart().removePrefix("at ").substringBefore('(').substringAfterLast('/') }
    .firstOrNull { frame -> RUNTIME_FRAME_PREFIXES.none(frame::startsWith) }

private fun String.isGradleDeprecation(): Boolean =
    "has been deprecated" in this || "This is scheduled to be removed in Gradle" in this ||
        "This will fail with an error in Gradle" in this

private val RUNTIME_FRAME_PREFIXES = listOf(
    "org.gradle.", "worker.org.gradle.", "java.", "jdk.", "sun.", "com.sun.",
    "kotlin.", "groovy.", "org.codehaus.groovy.",
)

private val OWN_FRAME_PREFIXES = listOf("fluxo.", "Fkc", "Build_gradle", "Settings_gradle")

/**
 * The TestKit Gradle user home of this test thread, kept between runs. A case runs on one thread,
 * so all its builds use one home (configuration-cache entries are encrypted with the home's key);
 * `compatibility-workspace.gradle.kts` says how many threads share a home.
 *
 * A fresh home per row re-downloaded the whole toolchain (about half a gigabyte per row) and
 * started a cold daemon each time, which was most of the suite's wall time, and the temp dirs
 * were never deleted. The suite creates and locks the homes before launching the test JVM.
 * Gradle locks shared caches and each fixture has its own project. Consumers reuse daemons
 * too, so state leaking between builds in one daemon is a real defect to surface.
 */
internal val compatGradleUserHome: File get() = HOME_OF_THREAD.get()

private val HOMES = checkNotNull(System.getProperty("fluxo.compat.gradle.homes")) {
    "fluxo.compat.gradle.homes system property is missing"
}.split(File.pathSeparator).map(::File)

private val THREADS_SEEN = AtomicInteger()

private val HOME_OF_THREAD: ThreadLocal<File> =
    ThreadLocal.withInitial { HOMES[THREADS_SEEN.getAndIncrement() % HOMES.size] }

/**
 * Keep cases under the leased TestKit projects root. The task deletes it after a green run
 * or before the next suite using that home, once the previous test JVM has released its files.
 */
internal fun newCompatProjectsDir(): Path =
    Files.createTempDirectory(Files.createDirectories(compatProjectsRoot()), "case")

/**
 * The Android user home (`ANDROID_USER_HOME`: debug keystore, AGP analytics) every inner build
 * gets, fresh per run because it lives under the projects root the task deletes. Inherited, it is
 * the developer's `~/.android`, whose existing debug keystore made a fixture pass on every local
 * run and fail on a fresh CI runner (AGP creates that keystore only for the `debug` config).
 * Shared by the run's builds, not per build: an AGP daemon may cache the location after its first
 * build, so per-build values would not hold anyway; what matters is that no host state leaks in.
 */
internal val compatAndroidUserHome: Path by lazy {
    Files.createDirectories(compatProjectsRoot().resolve("android-user-home"))
}

private fun compatProjectsRoot(): Path = Path.of(
    checkNotNull(System.getProperty("fluxo.compat.projects.dir")) {
        "fluxo.compat.projects.dir system property is missing"
    },
)
