package fluxo.conf.feat

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryExtension
import com.android.build.api.dsl.Lint
import com.android.build.gradle.internal.lint.AndroidLintAnalysisTask
import com.android.build.gradle.internal.lint.AndroidLintTask
import com.android.build.gradle.internal.lint.AndroidLintTextOutputTask
import com.android.build.gradle.internal.lint.LINT_XML_CONFIG_FILE_NAME
import com.android.build.gradle.internal.lint.LintModelWriterTask
import com.android.build.gradle.internal.lint.LintTool
import com.android.build.gradle.internal.tasks.AndroidVariantTask
import com.android.build.gradle.tasks.ExtractAnnotations
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.android.ANDROID_EXT_NAME
import fluxo.conf.impl.android.ANDROID_LINT_PLUGIN_ID
import fluxo.conf.impl.android.noSuchMethodSafe
import fluxo.conf.impl.configureExtension
import fluxo.conf.impl.disableTask
import fluxo.conf.impl.ifNotEmpty
import fluxo.conf.impl.kotlin.mppExtOrNull
import fluxo.conf.impl.registerCompat
import fluxo.conf.impl.withType
import fluxo.log.SHOW_DEBUG_LOGS
import fluxo.log.l
import fluxo.log.v
import fluxo.log.w
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.plugins.JavaBasePlugin
import org.gradle.api.tasks.TaskProvider

private const val MERGE_LINT_TASK_NAME = "mergeLintSarif"
private const val BASELINE_LINT_TASK_NAME = "updateLintBaseline"

private const val EMPTY_LINT_BASELINE = "<issues>\n</issues>\n"

private const val BASELINE_FILE_NAME = "lint-baseline.xml"

private val CONFIG_FILE_NAMES = arrayOf(
    "$CONFIG_DIR_NAME/$LINT_XML_CONFIG_FILE_NAME",
    "$CONFIG_DIR_NAME/lint/$LINT_XML_CONFIG_FILE_NAME",
    LINT_XML_CONFIG_FILE_NAME, // "lint.xml"
)

private val VERSION_CHECKS = arrayOf(
    "GradleDependency",
    "NewerVersionAvailable",
    "AndroidGradlePluginVersion",
)

internal fun FluxoKmpConfContext.registerLintMergeRootTask(): TaskProvider<MergeSarifTask>? {
    if (testsDisabled) return null
    return rootProject.tasks.registerCompat<MergeSarifTask>(MERGE_LINT_TASK_NAME) {
        group = JavaBasePlugin.VERIFICATION_GROUP
        description = "Merges every module's Lint report; fails on calls above minSdk (NewApi)"
        output.set(project.layout.buildDirectory.file("lint-merged.sarif"))
        failOnNewApi.set(true)
    }
}

internal fun Project.setupAndroidLint(
    conf: FluxoConfigurationExtensionImpl,
    ignoredBuildTypes: List<String> = emptyList(),
    ignoredFlavors: List<String> = emptyList(),
    testsDisabled: Boolean = !conf.setupVerification || conf.ctx.testsDisabled,
    notForAndroid: Boolean = false,
) {
    val ctx = conf.ctx
    val disableLint = testsDisabled || !notForAndroid && !ctx.isTargetEnabled(KmpTargetCode.ANDROID)
    val isBaselineRequested = conf.ctx.hasStartTaskCalled(BASELINE_LINT_TASK_NAME)
    configureAndroidLintExtension(conf, disableLint, isBaselineRequested, notForAndroid)
    wireAndroidLintTaskGraph(conf, ignoredBuildTypes, ignoredFlavors, disableLint)
}

/**
 * Parallel of [setupAndroidLint] for the AGP-9 KMP+Android plugin
 * (`com.android.kotlin.multiplatform.library`).
 *
 * The new plugin does NOT register a top-level `android` Gradle extension; lint is exposed
 * via [KotlinMultiplatformAndroidLibraryExtension.lint] (same `Lint` DSL type as the legacy
 * `CommonExtension.lint`), so the inner [Lint.configureAndroidLintExtension] body is reused
 * verbatim — only the extension lookup differs. The shared post-extension task wiring is
 * delegated to [wireAndroidLintTaskGraph], which is plugin-agnostic.
 *
 * Idempotent and CC-safe: configuration runs inside a `configureEach` callback against the
 * KMP+Android target (which itself implements [KotlinMultiplatformAndroidLibraryExtension]).
 */
@Suppress("UnstableApiUsage")
internal fun Project.setupKmpAndroidLint(
    conf: FluxoConfigurationExtensionImpl,
    ignoredBuildTypes: List<String> = emptyList(),
    ignoredFlavors: List<String> = emptyList(),
    testsDisabled: Boolean = !conf.setupVerification || conf.ctx.testsDisabled,
) {
    val ctx = conf.ctx
    val disableLint = testsDisabled || !ctx.isTargetEnabled(KmpTargetCode.ANDROID)
    val isBaselineRequested = ctx.hasStartTaskCalled(BASELINE_LINT_TASK_NAME)

    // AGP 9's KMP plugin creates Lint tasks for the main code only when the standalone
    // `com.android.lint` plugin is applied (AGP 9.4.1 `KmpTaskManager`); without it `check`
    // runs no Lint at all. It ships in the same AGP jar, so applying it downloads nothing.
    if (!disableLint) pluginManager.apply(ANDROID_LINT_PLUGIN_ID)

    val mppExt = mppExtOrNull ?: return
    mppExt.configureKmpAndroidLint(conf, disableLint, reBaseline = isBaselineRequested)

    wireAndroidLintTaskGraph(conf, ignoredBuildTypes, ignoredFlavors, disableLint)
}

/**
 * Plugin-agnostic post-extension wiring: variant-driven task disabling, sarif merge hookup,
 * and lint-version reporting. Operates on AGP-internal task types (`AndroidLintTask`,
 * `AndroidLintAnalysisTask`, …) which are emitted regardless of which AGP plugin
 * (`com.android.{library,application}` or `com.android.kotlin.multiplatform.library`)
 * created the Android variants — so this helper is shared by both
 * [setupAndroidLint] (legacy) and [setupKmpAndroidLint] (AGP-9 KMP+Android).
 */
internal fun Project.wireAndroidLintTaskGraph(
    conf: FluxoConfigurationExtensionImpl,
    ignoredBuildTypes: List<String>,
    ignoredFlavors: List<String>,
    disableLint: Boolean,
) {
    if (disableLint) {
        return
    }

    if (conf.verifyLintBaseline) {
        // Judged by the root `mergeLintSarif` with every other Lint verdict, once, at the end.
        val baseline = layout.projectDirectory.file(BASELINE_FILE_NAME)
        val extra = conf.lintRulesNeverBaselined.sorted()
        conf.ctx.mergeLintTask?.configure {
            baselines.from(baseline)
            lintBaselineRules.put(baseline.asFile.path, extra)
        }
    }
    if (conf.ctx.hasStartTaskCalled(BASELINE_LINT_TASK_NAME)) {
        wireLintBaselineMerge(conf.verifyLintBaseline, conf.lintRulesNeverBaselined)
    }

    val variants = (ignoredBuildTypes + ignoredFlavors)
        .ifNotEmpty { toHashSet().toTypedArray() }
    val disableIgnoredVariants: AndroidVariantTask.() -> Unit = {
        reportLintVersion()
        if (enabled && !variants.isNullOrEmpty()) {
            for (v in variants) {
                // TODO: Check variantName instead of the task name?
                if (name.contains(v, ignoreCase = true)) {
                    disableTask()
                    break
                }
            }
        }
    }

    configureAndroidLintTasks(conf, disableIgnoredVariants)

    if (variants.isNullOrEmpty()) {
        tasks.withType<AndroidLintAnalysisTask> { reportLintVersion() }
        return
    }
    tasks.withType<AndroidLintTextOutputTask>(disableIgnoredVariants)
    tasks.withType<AndroidLintAnalysisTask>(disableIgnoredVariants)
    tasks.withType<LintModelWriterTask>(disableIgnoredVariants)
    // tasks.withType<AndroidLintTask>(disableIgnoredVariants) // Already configured
}

/**
 * Makes `updateLintBaseline` cover every linted variant, not just AGP's default one.
 *
 * `check` lints every variant (each `lintReport*` feeds `mergeLintSarif`), but AGP gives all of
 * them one baseline path, locked, and its `updateLintBaseline` lifecycle task regenerates it from
 * the default variant only: a finding in another flavour's sources could never be baselined. Each
 * `updateLintBaseline<Variant>` deletes and rewrites that one file without declaring it as an
 * output, so the updates run one after another; each copies its result aside, and a finalizer
 * unions the copies into the committed baseline ([mergeLintBaselines]).
 */
private fun Project.wireLintBaselineMerge(dropNeverBaselined: Boolean, extra: Set<String>) {
    val baselineFile = layout.projectDirectory.file(BASELINE_FILE_NAME).asFile
    val partsDir = layout.buildDirectory.dir("intermediates/fluxo/lint-baseline").get().asFile
    val merge = tasks.register("mergeLintBaselines") {
        description = "Unions the baselines of every variant's updateLintBaseline (Fluxo task)."
        doLast {
            val parts = partsDir.listFiles().orEmpty().filter { it.extension == "xml" }
            mergeLintBaselines(parts.sorted(), baselineFile, dropNeverBaselined, extra)
            parts.forEach { it.delete() }
        }
    }
    val updates = tasks.withType(AndroidLintTask::class.java)
        .matching { it.name.startsWith(BASELINE_LINT_TASK_NAME) }
    tasks.matching { it.name == BASELINE_LINT_TASK_NAME }.configureEach {
        // Read when the graph is built, after each update task is configured: a skipped variant's
        // task is disabled, and depending on it would still compile that variant for nothing.
        dependsOn(provider { updates.filter { it.name != BASELINE_LINT_TASK_NAME && it.enabled } })
    }
    updates.configureEach {
        val self = name
        val part = File(partsDir, "$self.xml")
        mustRunAfter(updates.matching { it.name < self })
        finalizedBy(merge)
        // AGP waits for its Lint worker only when a baseline existed before the run (AGP 9.4.1
        // `AndroidLintTask`); otherwise this task's `doLast` could copy before Lint wrote.
        doFirst { if (!baselineFile.isFile) baselineFile.writeText(EMPTY_LINT_BASELINE) }
        doLast {
            partsDir.mkdirs()
            if (baselineFile.isFile) baselineFile.copyTo(part, overwrite = true) else part.delete()
        }
    }
}

private fun Project.configureAndroidLintTasks(
    conf: FluxoConfigurationExtensionImpl,
    disableIgnoredVariants: AndroidVariantTask.() -> Unit,
) = tasks.withType<AndroidLintTask> {
    disableIgnoredVariants()

    val taskName = name
    val mergeLintTask = conf.ctx.mergeLintTask
    // A skipped variant's task is disabled above, but depending on it would still compile that
    // variant, so it stays out of the merge.
    if (mergeLintTask != null && enabled && taskName.startsWith("lintReport")) {
        if (SHOW_DEBUG_LOGS) {
            logger.v("Setup merging of sarif Lint reports for task $taskName")
        }
        val lintTask = this
        val strict = conf.failOnLintIssues
        mergeLintTask.configure {
            input.from(lintTask.sarifReportOutputFile)
            if (strict) strictInput.from(lintTask.sarifReportOutputFile)
            dependsOn(lintTask)
        }
    }
}

private fun Project.configureAndroidLintExtension(
    conf: FluxoConfigurationExtensionImpl,
    disableLint: Boolean,
    isBaselineRequested: Boolean,
    notForAndroid: Boolean,
) {
    val lintConfiguration: Lint.() -> Unit = {
        configureAndroidLintExtension(
            conf = conf,
            disableLint = disableLint,
            reBaseline = isBaselineRequested,
        )
    }
    if (notForAndroid) {
        configureExtension(name = LINT_EXTENSION_NAME, action = lintConfiguration)
    } else {
        configureExtension(name = ANDROID_EXT_NAME, CommonExtension::class) {
            lint.apply(lintConfiguration)
        }
    }
}

@Suppress("CyclomaticComplexMethod")
internal fun Lint.configureAndroidLintExtension(
    conf: FluxoConfigurationExtensionImpl,
    disableLint: Boolean,
    reBaseline: Boolean,
) {
    val p = conf.project

    if (SHOW_DEBUG_LOGS) {
        p.logger.v("Setup Android Lint (off=$disableLint, baseline=$reBaseline)")
    }

    // AGP 9.x always generates every report and deprecates these switches, but AGP 8.x
    // still needs them (SARIF is off there by default and the merged SARIF report reads it).
    // Each setter is guarded on its own because AGP will eventually remove them.
    @Suppress("DEPRECATION")
    noSuchMethodSafe { sarifReport = !disableLint }
    @Suppress("DEPRECATION")
    noSuchMethodSafe { htmlReport = !disableLint }
    @Suppress("DEPRECATION")
    noSuchMethodSafe { textReport = !disableLint }
    @Suppress("DEPRECATION")
    noSuchMethodSafe { xmlReport = false }

    // A missing baseline makes Android Lint create the file and fail the first run, so an
    // ordinary run points at it only when it exists; creating one stays explicit through
    // updateLintBaseline. The baseline is read on local runs too: with `abortOnError` on,
    // a local run without it would fail on the whole registered backlog that CI accepts.
    val rootProjectDir = p.rootProject.layout.projectDirectory
    var hasBaseline = false
    val baselineFile = p.layout.projectDirectory.file(BASELINE_FILE_NAME).asFile
    if (reBaseline || baselineFile.exists()) {
        hasBaseline = true
        baseline = baselineFile
    }

    // TODO: Cache the Lint configuration file?
    var hasConfig = false
    for (name in CONFIG_FILE_NAMES) {
        val confFile = rootProjectDir.file(name).asFile
        if (confFile.exists()) {
            hasConfig = true
            lintConfig = confFile
            break
        }
    }
    if (!hasConfig) {
        if (!reBaseline) {
            informational += VERSION_CHECKS
        }
        // fatal += "KotlincFE10"
        // disable += "UnknownIssueId"
    }
    if (hasBaseline) {
        disable += "LintBaseline"
        // The module baseline is merged from every linted variant (`updateLintBaseline`), so an
        // entry one flavour finds (a resource only it leaves unused) is "fixed" in every other
        // variant; reported, it would fail the gate on a baseline regeneration just wrote. A stale
        // entry hides nothing; the next regeneration drops it.
        disable += "LintBaselineFixed"
    }
    // Guards UAST-based Lint check implementations, which live in JVM modules, never in Android
    // sources; here it only resolves every call's receiver, extra Kotlin analysis per module.
    disable += "UElementAsPsi"
    if (reBaseline) {
        disable += VERSION_CHECKS
    }

    // Off, so every module's Lint runs and reports; the root `mergeLintSarif`, last in `check`,
    // fails once with every module's findings (`failOnLintIssues`). On, the first module with
    // an issue would stop the build and hide the rest, one rebuild per module to see them all.
    abortOnError = false
    absolutePaths = false
    checkAllWarnings = !disableLint
    checkDependencies = false
    checkReleaseBuilds = !disableLint
    explainIssues = false
    noLines = true
    warningsAsErrors = !disableLint
}

private fun Task.reportLintVersion() {
    if (IS_VERSION_REPORTED.get()) {
        return
    }

    // Android Lint version reporting
    //
    // Version can be altered in runtime,
    // so we need to get the actual loaded version from the task.
    // https://vadzimv.dev/2021/07/28/calculate-lint-version.html
    // https://mvnrepository.com/artifact/com.android.tools.lint/lint
    /** @see com.android.build.gradle.options.StringOption.LINT_VERSION_OVERRIDE */

    val lintTool = when (this) {
        is AndroidLintTask -> lintTool
        is AndroidLintAnalysisTask -> lintTool
        is ExtractAnnotations -> lintTool
        else -> null
    } ?: return

    // Usually, the version is available only right before the task execution.
    if (!reportLintVersion(lintTool)) {
        doFirst {
            reportLintVersion(lintTool)
        }
    }
}

@Suppress("ReturnCount")
private fun Task.reportLintVersion(lintTool: LintTool?): Boolean {
    // `versionKey` exists on every supported AGP (8.4+); the catch covers a future AGP that
    // drops it, since this line is informational and must never fail the build.
    val lintVersion = try {
        lintTool?.versionKey?.orNull?.trim()
    } catch (e: Throwable) {
        logger.w("Failed to get Android Lint version", e)
        return false
    }
    if (lintVersion.isNullOrEmpty() || !IS_VERSION_REPORTED.compareAndSet(false, true)) {
        return false
    }
    logger.l("Android Lint version: $lintVersion")
    return true
}

private val IS_VERSION_REPORTED = AtomicBoolean()


/** @see com.android.build.api.dsl.Lint */
private const val LINT_EXTENSION_NAME = "lint"
