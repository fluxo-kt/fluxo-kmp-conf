package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.writeText
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertFalse

/** [settingsPlugin] off: the setup with fluxo in the root build script only. */
internal fun markerSettingsScript(rootProjectName: String, settingsPlugin: Boolean = true): String {
    val localMavenRepo = localMavenRepoPath()
    val plugins = when {
        settingsPlugin ->
            "plugins { id(\"${pluginId()}.settings\") version \"${pluginVersion()}\" }"

        else -> ""
    }
    return """
        pluginManagement {
            repositories {
                maven("$localMavenRepo")
                google()
                gradlePluginPortal()
                mavenCentral()
            }
        }

        $plugins

        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
            repositories {
                google()
                mavenCentral()
                gradlePluginPortal()
            }
        }

        rootProject.name = "$rootProjectName"

        // Reported at settings-evaluation so every fixture (incl. buildAndFail rows, which fail
        // later during configuration) emits it; `assertInnerJdk` cross-checks it against the row's
        // declared `jdkVersion`, falsifying the inner-JDK pin end-to-end.
        println("$INNER_JDK_MARKER" + System.getProperty("java.specification.version"))
    """.trimIndent()
}

// `--no-watch-fs`: cases rewrite a build script and start the next build at once, and with file
// watching on, the change event could arrive after Gradle checked its configuration-cache inputs,
// so the build reused the previous case's configuration (seen as a flaky `--add-exports` case
// compiling with `--release`). Without watching, Gradle hashes the inputs on every build.
internal fun gradleArguments(requiredTasks: List<String>): List<String> =
    requiredTasks + "--stacktrace" + "--no-watch-fs"

internal const val INNER_JDK_MARKER = "FLUXO_COMPAT_INNER_JDK="

internal const val CONFIGURATION_CACHE_REUSED = "Reusing configuration cache."

/**
 * Single construction point for every fixture's [GradleRunner] — the *one* place the inner-build
 * JDK is pinned to the row's declared `jdkVersion` via [pinInnerJdk]. Centralised so no runner can
 * silently skip the pin; callers append `.build()` / `.buildAndFail()` and then [assertInnerJdk].
 *
 * Without the pin, fixtures inherit the ambient daemon JDK: a consumer's `compileXxx` then emits
 * bytecode whose major version tracks that JDK, and a bytecode-reading task (BCV `androidApiBuild`,
 * ASM-based) throws `Unsupported class file major version N` once the daemon JDK outruns the
 * wrapped tool's ASM ceiling. That asymmetry — every *other* axis (Gradle/KGP/AGP) is enforced,
 * only `jdkVersion` was dead metadata — let the defect pass dev CI (JDK 21) yet fail release
 * (JDK 23) on the same commit.
 */
private fun compatRunner(
    row: Map<String, String>,
    projectDir: Path,
    arguments: List<String>,
    environment: Map<String, String> = emptyMap(),
): GradleRunner {
    pinInnerJdk(projectDir, row.compatJdkMajor())
    return GradleRunner.create()
        .withProjectDir(projectDir.toFile())
        .withTestKitDir(compatGradleUserHome)
        .withGradleVersion(row.getValue("gradleVersion"))
        .withEnvironment(
            sanitizedEnvironment() + TRIPWIRE_ENVIRONMENT +
                ("ANDROID_USER_HOME" to compatAndroidUserHome.toString()) + environment,
        )
        // The case's own arguments last: of two opposite flags Gradle takes the later one.
        .withArguments(tripwireArguments(projectDir, row) + arguments)
        .forwardOutput()
}

/**
 * Runs one consumer build for [row] and applies the checks every case needs, so a case states
 * only its own project and expectations.
 *
 * [writeProject] fills [projectDir]; a `settings.gradle.kts` is written first from
 * [rootProjectName] and may be overwritten. [tasks] (by default the row's `requiredTasks`) run
 * with [arguments] appended, after a dependency-guard baseline is seeded when they include
 * `check` and [seedBaseline] is on (off where the build has no dependency-guard, as under
 * `DISABLE_TESTS`). A row marked `unsupported` must pass a non-empty [expectFailure].
 * With [expectFailure] empty the build must pass, print none of
 * [forbiddenOutput] and, when [assertTasksSucceed], succeed every task in [tasks]; otherwise it
 * must fail and print every [expectFailure] text. Returns the result for case-specific checks.
 * Several cases may share one [projectDir] to reuse its configuration-cache entry.
 * [environment] is laid over the host's, e.g. to hide a tool the host has.
 * [createsBaseline] allows "baseline created", which otherwise means a guard ran unseeded, for
 * a case whose subject is that the guard writes a baseline.
 */
@Suppress("LongParameterList")
internal fun runConsumerCase(
    row: Map<String, String>,
    tempDir: Path,
    rootProjectName: String,
    projectDir: Path = tempDir.resolve(row.getValue("id")),
    tasks: List<String> = row.getValue("requiredTasks").split(' '),
    arguments: List<String> = emptyList(),
    forbiddenOutput: List<String> = emptyList(),
    expectFailure: List<String> = emptyList(),
    assertTasksSucceed: Boolean = true,
    seedBaseline: Boolean = true,
    environment: Map<String, String> = emptyMap(),
    createsBaseline: Boolean = false,
    writeProject: (Path) -> Unit,
): BuildResult {
    // `status` is the row's claim; the runner's expectation is what actually gets checked.
    // One direction only: a supported row may still carry a case that must fail (a consumer
    // misconfiguration the plugin rejects), and a row wrongly expected to fail is caught by
    // `buildAndFail()` itself once the build passes.
    check(row.getValue("status") != "unsupported" || expectFailure.isNotEmpty()) {
        "Row ${row.getValue("id")}: status 'unsupported' in compat/matrix.tsv contradicts its " +
            "runner, which expects the build to pass"
    }
    Files.createDirectories(projectDir)
    projectDir.resolve("settings.gradle.kts").writeText(markerSettingsScript(rootProjectName))
    writeProject(projectDir)
    val args = gradleArguments(tasks) + arguments
    val runner = compatRunner(row, projectDir, args, environment)

    val result = if (expectFailure.isEmpty()) {
        if (seedBaseline && CHECK_TASK in tasks) {
            seedDependencyGuardBaseline(row, projectDir, arguments)
        }
        runner.build()
    } else {
        runner.buildAndFail()
    }
    result.assertInnerJdk(row)
    result.assertNoOwnDeprecations()
    assertFalse(result.output.containsAny(FORBIDDEN_OUTPUT_SIGNATURES), result.output)
    if (expectFailure.isNotEmpty()) {
        // A failure without the expected text is a third outcome, not the expected one: usually
        // the case's own setup broke. Lead with Gradle's cause, so a reader of the first lines
        // cannot take it for the reproduced defect.
        val missing = expectFailure.filter { it !in result.output }
        check(missing.isEmpty()) {
            val cause = result.output.substringAfter("* What went wrong:", "(none printed)")
                .substringBefore("* Try:").trim()
            "Build failed for a different reason than expected (missing $missing). Cause:\n" +
                cause + "\n\nFull output:\n" + result.output
        }
        return result
    }
    val baselineNoise = if (createsBaseline) emptyList() else DEPENDENCY_GUARD_BASELINE_NOISE
    val noise = forbiddenOutput + PUBLICATION_NOISE_SIGNATURES + baselineNoise +
        UNSUPPORTED_COMPILER_FLAG + OPT_IN_MARKER_DIAGNOSTIC
    assertFalse(result.output.containsAny(noise), result.output)
    if (assertTasksSucceed) {
        tasks.forEach(result::assertTaskSuccess)
    }
    return result
}

/**
 * Falsifies the [compatRunner]/[resolveCompatJdkHome] pin end-to-end: the inner build must report
 * the declared JDK. Fails closed if the pin regresses — on *any* ambient daemon JDK, since the
 * declared value (17/21) differs from the CI daemon (21/23) — so a future "drop the JDK pin"
 * regression cannot pass silently.
 */
internal fun BuildResult.assertInnerJdk(row: Map<String, String>) {
    // A configuration-cache hit runs no settings script, so it cannot print the marker. The run
    // that stored the entry was checked, and a different `org.gradle.java.home` invalidates it.
    if (CONFIGURATION_CACHE_REUSED in output) return
    val major = row.getValue("jdkVersion")
    check("$INNER_JDK_MARKER$major" in output) {
        "Inner build did not run on declared jdkVersion=$major (compat/matrix.tsv); " +
            "org.gradle.java.home pin regressed?\n$output"
    }
}

private fun seedDependencyGuardBaseline(
    row: Map<String, String>,
    projectDir: Path,
    extraArguments: List<String>,
) {
    val args = gradleArguments(listOf(DEPENDENCY_GUARD_BASELINE_TASK)) + extraArguments
    val result = compatRunner(row, projectDir, args).build()
    result.assertInnerJdk(row)
    result.assertNoOwnDeprecations()
    assertFalse(result.output.containsAny(FORBIDDEN_OUTPUT_SIGNATURES), result.output)
    result.assertTaskSuccess(DEPENDENCY_GUARD_BASELINE_TASK)
}

/**
 * A fixture gets only the OS and toolchain variables a build needs, never the outer
 * environment. The plugin reads its flags from env vars (`RELEASE`, `MAX_DEBUG`,
 * `DISABLE_KOTLIN_DEFAULTS`, `KMP_TARGETS`, …) and the release job exports `RELEASE=true`,
 * signing keys and credentials, so an inherited variable silently changes what a case tests, or
 * signs and publishes where it must refuse. A denylist misses every flag added later, and the
 * miss shows only in the release run, after tagging. An allowlist fails loudly instead: a
 * fixture missing a variable it needs breaks on dev CI too; add the variable here. A case that
 * needs a flag passes it itself (`-PRELEASE=true`).
 * Windows names differ in case (`Path`, `SystemRoot`), hence the case-insensitive match.
 */
internal fun sanitizedEnvironment(): Map<String, String> = System.getenv().filterKeys { key ->
    val k = key.uppercase(Locale.ROOT)
    k in FIXTURE_ENV_KEYS || FIXTURE_ENV_PREFIXES.any { k.startsWith(it) }
}

private val FIXTURE_ENV_KEYS = setOf(
    "PATH", "HOME", "USER", "LOGNAME", "SHELL", "TMPDIR", "TMP", "TEMP", "TZ", "LANG",
    "JAVA_HOME", "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY",
    // Windows: the JVM and child processes fail without these.
    "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "USERPROFILE", "APPDATA", "LOCALAPPDATA",
    "PROGRAMDATA", "PROGRAMFILES", "PROGRAMFILES(X86)", "HOMEDRIVE", "HOMEPATH",
    "NUMBER_OF_PROCESSORS", "PROCESSOR_ARCHITECTURE",
)

private val FIXTURE_ENV_PREFIXES = listOf("LC_", "XDG_", "JAVA_HOME_", "ANDROID_")

internal fun Map<String, String>.isExecutionFixture(): Boolean =
    getValue("fixture").endsWith("-exec")

internal fun String.containsAny(needles: Iterable<String>): Boolean = needles.any { it in this }

internal fun BuildResult.assertTaskSuccess(path: String) {
    // Gradle accepts both lib:test and :lib:test, but TestKit reports absolute paths.
    val absolute = if (path.startsWith(':')) path else ":$path"
    val outcome = task(absolute)?.outcome
    require(outcome == TaskOutcome.SUCCESS) {
        "Expected $absolute to succeed, got ${outcome ?: "no matching task"}.\n$output"
    }
}

internal val FORBIDDEN_OUTPUT_SIGNATURES = listOf(
    "NoSuchMethodError",
    "ClassCastException",
    "NoClassDefFoundError",
    "Could not initialize class",
    // AGP prints it per variant whenever a variant API value of a disabled feature is read, so
    // fluxo touching `buildConfigFields` in a module with nothing to add spams every build.
    "has no effect as the feature",
    // AGP's obsolete API/DSL/configuration warnings ("API 'X' is obsolete…", "DSL element 'X' is
    // obsolete…", `DeprecationReporterImpl`) only print, so this check is what makes them fatal.
    "' is obsolete",
)

internal val PUBLICATION_NOISE_SIGNATURES = listOf(
    "SIGNING_KEY",
    "Publications are unsigned",
    "setup maven POM",
    "maven publication",
)

internal val DEPENDENCY_GUARD_BASELINE_NOISE = listOf(
    "Dependency Guard baseline created",
)

/**
 * A flag the consumer's compiler doesn't declare: non-fatal, but printed on every compile that
 * receives it. Checked in every case, since a flag can reach only some compile tasks (Wasm
 * executable links, never the klib compile).
 */
internal const val UNSUPPORTED_COMPILER_FLAG =
    "Flag is not supported by this version of the compiler"

/**
 * An `-opt-in` naming a marker the compiler can't find ("… is unresolved") or deprecates. Fixtures
 * pass opt-ins only through fluxo, so this means fluxo gave a compilation a marker it can't use: a
 * warning on every compile that warnings-as-errors never catches in test, metadata or JS ones.
 */
internal const val OPT_IN_MARKER_DIAGNOSTIC = "Opt-in requirement marker"

internal const val CHECK_TASK = "check"

internal const val DEPENDENCY_GUARD_BASELINE_TASK = "dependencyGuardBaseline"

internal val KMP_NO_TARGET_DIAGNOSTICS = listOf(
    "no applicable Kotlin targets found",
    "No Kotlin Targets Declared",
    "Unused Kotlin Source Sets",
)

internal val ANDROID_LINT_VERSION_NOISE = listOf(
    "A newer version of com.android.library",
    "A newer version of org.jetbrains.kotlin",
    "AndroidGradlePluginVersion",
    "NewerVersionAvailable",
)

internal val FORBIDDEN_RUNTIME_LEAKS = listOf(
    "kotlin-compiler-embeddable",
    "detekt-core",
)
