@file:Suppress("ArgumentListWrapping", "Wrapping")

package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.impl.disableTask
import fluxo.conf.impl.envOrPropValue
import fluxo.conf.impl.namedCompat
import fluxo.conf.impl.registerCompat
import fluxo.conf.impl.splitCamelCase
import fluxo.conf.impl.withType
import fluxo.log.e
import fluxo.log.l
import fluxo.test.TestReportResult
import fluxo.test.TestReportService
import fluxo.test.TestReportsMergeTask
import java.lang.management.ManagementFactory
import java.time.Duration
import java.util.Locale
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.plugins.JavaPlugin.TEST_TASK_NAME
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.gradle.language.base.plugins.LifecycleBasePlugin.BUILD_TASK_NAME
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.jvm.tasks.KotlinJvmTest
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import org.jetbrains.kotlin.gradle.testing.internal.KotlinTestReport
import org.jetbrains.kotlin.konan.target.Family

private const val TEST_REPORTS_TASK_NAME = "mergedTestReport"
private const val TEST_REPORTS_FILE_NAME = "tests-report-merged.xml"

@Suppress("CyclomaticComplexMethod", "LongMethod")
internal fun FluxoKmpConfContext.setupTestsReport() {
    val project = rootProject

    val mergedReportService = when {
        testsDisabled -> null
        else -> try {
            project.gradle.sharedServices.registerIfAbsent(
                TestReportService.NAME, TestReportService::class.java,
            ) {
                // TODO: Support Gradle before 8.0 (set service parameter and usesService) ?
            }
        } catch (e: Throwable) {
            project.logger.e("Failed to register TestReportService: $e", e)
            null
        }
    }

    val mergedReportTask = when {
        testsDisabled || mergedReportService == null -> null

        else -> {
            project.logger.l("setupTestsReport, register :$TEST_REPORTS_TASK_NAME task")
            project.tasks.registerCompat<TestReportsMergeTask>(TEST_REPORTS_TASK_NAME) {
                output.set(project.layout.buildDirectory.file(TEST_REPORTS_FILE_NAME))
                failOnSlowCases.set(!isCI)
            }
        }
    }

    val caseLimitMillis = project.testCaseLimitMillis()

    project.allprojects {
        if (mergedReportTask != null) {
            val finalizedByReport = Action<Task> { finalizedBy(mergedReportTask) }
            tasks.namedCompat { it in COMMON_TEST_TASKS_NAMES }
                .configureEach(finalizedByReport)

            try {
                tasks.withType(KotlinTestReport::class.java, finalizedByReport)
            } catch (e: Throwable) {
                logger.e("Failed to configure KotlinTestReport tasks: $e", e)
            }
        }

        val projectName = name
        tasks.withType<AbstractTestTask> configuration@{
            if (!enabled || mergedReportTask == null || !isTestTaskAllowed(this)) {
                disableTask()
                return@configuration
            }

            val testTask = this
            finalizedBy(mergedReportTask)
            mergedReportTask.configure { mustRunAfter(testTask) }

            testLogging {
                events = setOf(
                    TestLogEvent.FAILED,
                    TestLogEvent.SKIPPED,
                    TestLogEvent.STANDARD_OUT,
                    TestLogEvent.STANDARD_ERROR,
                )
                exceptionFormat = TestExceptionFormat.FULL
                showExceptions = true
                showCauses = true
                showStackTraces = true
            }

            // For release builds, we want to fail on any test failure.
            if (isRelease) {
                ignoreFailures = false
            }

            // Every test runs, also after a failure: tests are slow, so one run must show every
            // failing test for one repair round, never one rerun per failure.
            if (this is Test) failFast = false

            val timeLimited = isEverydayTestTask()

            // A test that waits forever (a coroutine never resumed, a lost latch) does not fail:
            // it parks, the build reports nothing, and only a thread dump shows why. This bound
            // turns a hang into an ordinary failure. Unit-test tasks only: it must sit far above
            // any healthy run so it never doubles as a speed gate, and only unit suites have such
            // a ceiling. A registered suite (TestKit, integration) is slow by design and grows
            // with the project: a TestKit suite of ~20 min on a macOS CI runner was killed by
            // this bound while passing. A `timeout` the consumer sets wins.
            if (timeLimited) timeout.convention(TEST_TASK_HANG_LIMIT)

            val taskPath = path
            val rootLogger = rootProject.logger
            addTestListener(
                object : TestListener {
                    override fun beforeSuite(suite: TestDescriptor) = Unit
                    override fun afterSuite(suite: TestDescriptor, result: TestResult) = Unit
                    override fun beforeTest(testDescriptor: TestDescriptor) = Unit
                    override fun afterTest(desc: TestDescriptor, result: TestResult) {
                        val millis = result.endTime - result.startTime
                        val service = mergedReportService?.orNull
                        // The first case of each test JVM carries that JVM's one-time warm-up
                        // (class loading, JIT of the frameworks under test), not its own work,
                        // so only later cases are held to the limit. The root descriptor names
                        // the JVM ("Gradle Test Executor N").
                        val jvm = generateSequence(desc) { it.parent }.last().name
                        if (timeLimited && service?.firstCaseOf("$taskPath $jvm") == false &&
                            caseLimitMillis in 1 until millis
                        ) {
                            val load = cpuOversubscription()
                            if (caseLimitMillis * load < millis) {
                                val loadText = String.format(Locale.ROOT, "%.1f", load)
                                val atLoad = if (load > 1) " at ${loadText}x load" else ""
                                val case = "${desc.className}.${desc.name}"
                                service.recordOverBudget("$case took $millis ms$atLoad ($taskPath)")
                            }
                        }
                        mergedReportService?.orNull?.registerTestResult(
                            TestReportResult.from(testTask, desc, result, projectName),
                            rootLogger,
                        )
                    }
                },
            )
        }
    }
}


/**
 * The unit-test tasks plugins create, which the everyday loop runs: JVM `test`, Android
 * `test<Variant>UnitTest`, and KMP's JVM, JS/Wasm and native target tests. Only these are held to
 * the per-case time limit and get the hang timeout. A `Test` task the build author registers
 * (`integrationTest`, a TestKit or `JvmTestSuite` suite, an AGP custom test suite's `…TestSuite`)
 * is slow by design, and is the separate task the limit's message points slow cases to, so judging
 * it would make that advice impossible to follow; its run time also has no ceiling a fixed hang
 * bound could sit safely above.
 */
private fun AbstractTestTask.isEverydayTestTask(): Boolean = when (this) {
    is KotlinJvmTest, is KotlinJsTest, is KotlinNativeTest -> true
    else -> name == TEST_TASK_NAME || name.endsWith("UnitTest")
}

/** See the `timeout` convention in [setupTestsReport]. */
private val TEST_TASK_HANG_LIMIT: Duration = Duration.ofMinutes(20)

/**
 * `TEST_CASE_TIME_LIMIT=<seconds>` (env var or Gradle property; default 5, `0` turns it off):
 * a unit-test task ([isEverydayTestTask]) fails once all its tests ran when any single case
 * took longer, framework setup included; on an oversubscribed machine the limit scales by the
 * load ([cpuOversubscription]). A unit case past a few seconds makes the everyday test
 * loop too slow to run, and the slowdown grows unnoticed one case at a time. Measured from the
 * test framework's own start and end times, so it covers JVM, Android, JS and native tests and
 * never moves a test body onto a timeout thread.
 */
private fun Project.testCaseLimitMillis(): Long {
    val value = envOrPropValue(TEST_CASE_TIME_LIMIT) ?: return DEFAULT_TEST_CASE_LIMIT_MILLIS
    // A typo must not silently drop the budget.
    val seconds = requireNotNull(value.toDoubleOrNull()?.takeIf { it >= 0 }) {
        "$TEST_CASE_TIME_LIMIT=$value is not a number of seconds; use e.g. 5, or 0 to turn it off."
    }
    return Duration.ofNanos((seconds * NANOS_PER_SECOND).toLong()).toMillis()
}

/**
 * How many runnable threads share each CPU core right now (1-minute load average per core),
 * never below 1; 1 where the OS reports no load average (Windows).
 *
 * The limit judges wall time, and a full `check` runs test JVMs, compilers and Lint side by
 * side: on an oversubscribed machine every case stretches by about this factor, so a case well
 * under the limit alone went over it there (2.5 s alone, 8.4 s inside a parallel `check`). The
 * limit scales by it, so a case fails for its own cost, not for the build's parallelism.
 */
private fun cpuOversubscription(): Double {
    val os = ManagementFactory.getOperatingSystemMXBean()
    return (os.systemLoadAverage / os.availableProcessors).coerceAtLeast(1.0)
}

internal fun slowCasesFailure(slow: List<String>) = buildString {
    append("Test cases over the per-case time limit ($TEST_CASE_TIME_LIMIT):\n")
    slow.forEach { append("  ").append(it).append('\n') }
    append("Profile the setup and the work in these cases; a case that must stay slow belongs ")
    append("in a test task of its own (e.g. `integrationTest`), which this limit doesn't judge.")
}

private const val TEST_CASE_TIME_LIMIT = "TEST_CASE_TIME_LIMIT"
private const val DEFAULT_TEST_CASE_LIMIT_MILLIS = 5_000L
private const val NANOS_PER_SECOND = 1e9

private val COMMON_TEST_TASKS_NAMES: Set<String> = hashSetOf(
    CHECK_TASK_NAME, BUILD_TASK_NAME, TEST_TASK_NAME,
    "allTests", "jvmTest", "jsTest", "jsNodeTest", "jsBrowserTest",
    "mingwX64Test",
)


internal fun FluxoKmpConfContext.isTestTaskAllowed(task: AbstractTestTask): Boolean = when (task) {
    // Wasm tests are KotlinJsTest tasks too, so the code comes from the task's own target.
    is KotlinJsTest -> KmpTargetCode.fromKotlinTarget(task.compilation.target, logger = null)
        ?.let(::isTargetEnabled) ?: true

    is KotlinNativeTest ->
        isCompilationAllowed(nativeFamilyFromString(platformFromTaskName(task.name)))

    // JVM/Android tests
    else -> isTargetEnabled(KmpTargetCode.JVM) || isTargetEnabled(KmpTargetCode.ANDROID)
}

private fun FluxoKmpConfContext.isCompilationAllowed(family: Family): Boolean =
    KmpTargetCode.fromKotlinFamily(family).any(::isTargetEnabled)

private fun platformFromTaskName(name: String): String? =
    name.splitCamelCase(limit = 2).firstOrNull()

@Suppress("CyclomaticComplexMethod")
private fun nativeFamilyFromString(platform: String?): Family = when {
    platform.equals("watchos", ignoreCase = true) -> Family.WATCHOS
    platform.equals("tvos", ignoreCase = true) -> Family.TVOS
    platform.equals("ios", ignoreCase = true) -> Family.IOS

    platform.equals("darwin", ignoreCase = true) ||
        platform.equals("apple", ignoreCase = true) ||
        platform.equals("macos", ignoreCase = true)
    -> Family.OSX

    platform.equals("android", ignoreCase = true) -> Family.ANDROID
    platform.equals("linux", ignoreCase = true) -> Family.LINUX

    platform.equals("mingw", ignoreCase = true) ||
        platform.equals("win", ignoreCase = true) ||
        platform.equals("windows", ignoreCase = true)
    -> Family.MINGW

    else -> throw IllegalArgumentException("Unsupported family: $platform")
}
