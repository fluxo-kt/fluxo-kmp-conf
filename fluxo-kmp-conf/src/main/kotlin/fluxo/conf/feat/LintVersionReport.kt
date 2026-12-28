package fluxo.conf.feat

import com.android.build.gradle.internal.lint.AndroidLintAnalysisTask
import com.android.build.gradle.internal.lint.AndroidLintTask
import com.android.build.gradle.internal.lint.LintTool
import fluxo.log.l
import fluxo.log.w
import java.util.concurrent.atomic.AtomicBoolean
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.logging.Logger
import org.gradle.api.provider.Provider
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

/**
 * Prints the Android Lint version a build really runs, once per build.
 *
 * The version can differ from AGP's (`android.experimental.lint.version`) and is known only when a
 * Lint task runs, so each Lint task gets the same action and this service lets one of them print.
 * Whether to add the action must never depend on what was already printed: Gradle compares a task's
 * actions between builds, so a task that has the action in one build and lacks it in the next runs
 * its whole analysis again.
 *
 * @see com.android.build.gradle.options.StringOption.LINT_VERSION_OVERRIDE
 */
internal abstract class LintVersionReport : BuildService<BuildServiceParameters.None> {

    private val printed = AtomicBoolean()

    fun print(lintTool: LintTool, logger: Logger) {
        if (printed.get()) return
        // `versionKey` exists on every supported AGP (8.4+); the catch covers a future AGP that
        // drops it, since this line is informational and must never fail the build.
        val version = try {
            lintTool.versionKey.orNull?.trim()
        } catch (e: Throwable) {
            logger.w("Failed to get Android Lint version", e)
            return
        }
        if (!version.isNullOrEmpty() && printed.compareAndSet(false, true)) {
            logger.l("Android Lint version: $version")
        }
    }
}

internal fun Project.reportLintVersion() {
    val report = gradle.sharedServices
        .registerIfAbsent("fluxoLintVersionReport", LintVersionReport::class.java) {}
    tasks.withType(AndroidLintTask::class.java)
        .configureEach { printLintVersion(report, lintTool) }
    tasks.withType(AndroidLintAnalysisTask::class.java)
        .configureEach { printLintVersion(report, lintTool) }
}

private fun Task.printLintVersion(report: Provider<LintVersionReport>, lintTool: LintTool) {
    usesService(report)
    doFirst { report.get().print(lintTool, logger) }
}
