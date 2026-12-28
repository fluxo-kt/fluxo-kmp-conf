package fluxo.conf.feat

import dev.detekt.gradle.Detekt as Detekt2
import dev.detekt.gradle.DetektCreateBaselineTask as Detekt2CreateBaselineTask
import dev.detekt.gradle.extensions.DetektExtension as Detekt2Extension
import dev.detekt.gradle.plugin.DetektPlugin as Detekt2Plugin
import dev.detekt.gradle.plugin.getSupportedKotlinVersion as getDetekt2CompilerVersion
import fluxo.conf.DetektConfigTask
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.MergeDetektBaselinesTask
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.addAndLog
import fluxo.conf.impl.android.AgpVersion
import fluxo.conf.impl.android.disableSkippedAndroidDetektVariants
import fluxo.conf.impl.android.withKmpAndroidLibPlugin
import fluxo.conf.impl.configureExtensionIfAvailable
import fluxo.conf.impl.dependencies
import fluxo.conf.impl.disableTask
import fluxo.conf.impl.kotlin.FALSE_CAN_BE_VAL_WARNINGS
import fluxo.conf.impl.kotlin.mppExtOrNull
import fluxo.conf.impl.kotlin.setupTargets
import fluxo.conf.impl.namedCompat
import fluxo.conf.impl.registerCompat
import fluxo.conf.impl.withType
import fluxo.log.l
import fluxo.log.logDecision
import fluxo.log.w
import fluxo.vc.l
import fluxo.vc.onLibrary
import io.github.detekt.gradle.DetektKotlinCompilerPlugin
import io.github.detekt.gradle.extensions.KotlinCompileTaskDetektExtension
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.DetektCreateBaselineTask
import io.gitlab.arturbosch.detekt.DetektPlugin
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import java.io.File
import org.gradle.api.DomainObjectCollection
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.dsl.DependencyHandler
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.plugins.JavaBasePlugin
import org.gradle.api.plugins.JavaPlugin.TEST_TASK_NAME
import org.gradle.api.provider.Provider
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.SourceTask
import org.gradle.api.tasks.TaskCollection
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME
import org.jetbrains.kotlin.gradle.dsl.kotlinExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

private const val DEBUG_DETEKT_LOGS = false

private const val MERGE_DETEKT_TASK_NAME = "mergeDetektSarif"

internal const val CONFIG_DIR_NAME = "config"

// https://detekt.dev/docs/introduction/reporting/#merging-reports
internal fun FluxoKmpConfContext.registerDetektMergeRootTask(): TaskProvider<MergeSarifTask> {
    val sources = build.detektReports
    return project.tasks.registerCompat<MergeSarifTask>(MERGE_DETEKT_TASK_NAME) {
        readFrom(sources)
        detektBaselines.from(project.provider { sources.baselineRules.keys.toList() })
        detektBaselineRules.putAll(project.provider { sources.baselineRules.toMap() })
        group = JavaBasePlugin.VERIFICATION_GROUP
        description = "Merges all Detekt reports from all modules to the root one"
        output.set(project.layout.buildDirectory.file("detekt-merged.sarif"))
        failOnNewApi.set(false)
    }
}

// TODO: Add option to ignore baselines completely and fail on anything,
//  to help working on reducing baselines.

// FIXME: Setup the "InvalidPackageDeclaration" rule for each module,
//  set the 'rootPackage' automatically from module group/package.
//  https://github.com/detekt/detekt/issues/4936#issue-1265233509

// FIXME: Setup checks for the non source set kotlin files (e.g., *.kts scripts).
//  See orbit-mvi setup for an example.

// FIXME: Setup the light-weight mode for the git hooks, to run only on the changed files.
//  And probably without types resolution.

@Suppress("LongMethod")
internal fun Project.setupDetekt(
    conf: FluxoConfigurationExtensionImpl,
    ignoredBuildTypes: List<String>,
    ignoredFlavors: List<String>,
    testsDisabled: Boolean,
) {
    val context = conf.ctx
    val detekt2 = usesDetekt2(conf)
    if (!testsDisabled) {
        val wantsCompilerPlugin = conf.enableDetektCompilerPlugin == true
        val asCompilerPlugin = wantsCompilerPlugin && !detekt2
        if (wantsCompilerPlugin && detekt2) {
            logger.w(
                "enableDetektCompilerPlugin has no effect in '$path': the module runs Detekt 2, " +
                    "which no longer has a compiler plugin. Its Detekt tasks run as usual. " +
                    "Remove the option, or apply id(\"io.gitlab.arturbosch.detekt\") in the " +
                    "module to stay on Detekt 1.",
            )
        }
        logger.l("setup Detekt" + if (asCompilerPlugin) " as COMPILER PLUGIN" else "")

        // Both Detekt lines are always available in the classpath as implementation
        // dependencies.
        pluginManager.apply(
            when {
                detekt2 -> Detekt2Plugin::class.java
                asCompilerPlugin -> DetektKotlinCompilerPlugin::class.java
                else -> DetektPlugin::class.java
            },
        )
        if (!detekt2) {
            withKmpAndroidLibPlugin(context) {
                useCompilerClasspathInKmpAndroidDetekt()
            }
        }
    }

    val detektBaselineFile = layout.projectDirectory.file(DETEKT_BASELINE_FILE_NAME)
    val neverBaselined = conf.detektRulesNeverBaselined
    val mergeDetektBaselinesTask = when {
        testsDisabled || !context.hasStartTaskCalled(MergeDetektBaselinesTask.TASK_NAME) -> null

        else -> tasks.registerCompat<MergeDetektBaselinesTask>(MergeDetektBaselinesTask.TASK_NAME) {
            outputFile.set(detektBaselineFile)
            this.neverBaselined.set(neverBaselined)
        }
    }
    // A hand-added entry escapes the merge's drop; the root verdict reports it with the rest.
    if (!testsDisabled && neverBaselined.isNotEmpty()) {
        context.build.detektReports
            .baselineRules[detektBaselineFile.asFile.path] = neverBaselined.sorted()
    }
    val detektMergeStarted = mergeDetektBaselinesTask != null
    val testStarted = context.startTaskNames.any { name ->
        TEST_TASK_PREFIXES.any { name.startsWith(it) }
    }

    val baselineIntermediateDir = project.layout.buildDirectory.dir("intermediates/detekt")
    val rootProjectDir = isolated.rootProject.projectDirectory
    val rulePackSettings = when {
        // No pack is added then.
        testsDisabled -> ""

        else -> detektRulePackSettings(detekt2, published = conf.enablePublication == true)
    }
    val hasRulePackSettings = rulePackSettings.isNotEmpty()
    val configTask = tasks.registerCompat<DetektConfigTask>(DetektConfigTask.TASK_NAME) {
        workNotePolicy.set(layout.buildDirectory.file("fluxo/detekt-work-notes.yml"))
        if (hasRulePackSettings) {
            this.rulePackSettings.set(rulePackSettings)
            rulePackDefaults.set(layout.buildDirectory.file("fluxo/detekt-rule-packs.yml"))
        }
    }
    val settings = DetektSettings(
        ignoreFailures = detektMergeStarted,
        autoCorrect = conf.enableDetektAutoCorrect == true &&
            !context.isCI && !testStarted && !detektMergeStarted,
        // For GitHub or another report consumers to know
        // where the file with issue is to place annotations correctly.
        basePath = rootProjectDir,
        config = detektConfigFiles(rootProjectDir, setupCompose = conf.kotlinConfig.setupCompose),
        configGenerators = tasks.namedCompat { it == "detektGenerateConfig" },
        rulePackDefaults = configTask.takeIf { hasRulePackSettings }
            ?.flatMap { it.rulePackDefaults },
        workNotePolicy = configTask.flatMap { it.workNotePolicy },
        baseline = when {
            !detektMergeStarted -> detektBaselineFile
            else -> baselineIntermediateDir.get().file("$BASELINE.$EXT")
        }.asFile,
        intermediateBaseline = { name ->
            baselineIntermediateDir.map { it.file("$BASELINE-$name.$EXT") }
        },
        mergeBaselines = mergeDetektBaselinesTask,
        ignoredBuildTypes = ignoredBuildTypes,
        ignoredFlavors = ignoredFlavors,
        testsDisabled = testsDisabled,
    )
    val detektTasks: DomainObjectCollection<out Task> = when {
        detekt2 -> setupDetekt2(settings, context)
        else -> setupDetekt1(settings, conf)
    }
    setupDetektCompilerPolicy(settings)

    if (!testsDisabled) {
        val analysisTasks: Provider<List<Task>> = when {
            detekt2 -> detekt2AnalysisTasks().map<List<Task>> { it }
            else -> provider { detektTasks.toList() }
        }
        val detektAll = tasks.registerCompat<Task>("detektAll") {
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            description = "Calls all available Detekt tasks for this project"
            dependsOn(analysisTasks)
        }
        tasks.namedCompat { it == CHECK_TASK_NAME }
            .configureEach { dependsOn(detektAll) }
        // Detekt's own `detekt` task analyses its `source` without types. By default that is the
        // `main`/`test` directories the type-resolved tasks (`detektMain`, `detektTest`, per
        // variant or target) analyse already, and in KMP modules nothing, so the command people
        // type passed on zero files while `check` failed; Detekt's plugin still wires it into
        // `check`, where its own pass doubled the analysis time. So it runs every other Detekt
        // task (not `detektAll`, which includes it) and skips its own pass when they cover every
        // file it would analyse; a consumer-set `source` elsewhere still gets analysed.
        tasks.namedCompat { it == DetektPlugin.DETEKT_TASK_NAME }.configureEach {
            val others = analysisTasks.map { all ->
                all.filter { it.name != DetektPlugin.DETEKT_TASK_NAME }
            }
            dependsOn(others)
            val covered = files(
                others.map { all -> all.filter { it.enabled }.map { (it as SourceTask).source } },
            )
            val own = (this as SourceTask).source
            onlyIf("it has files the type-resolved Detekt tasks don't analyse") {
                !covered.files.containsAll(own.files)
            }
        }

        context.libs.run {
            dependencies {
                // The consumer's catalog entry wins (its version); without one, FKC's bundled
                // entry. Reading only the consumer's catalog left most builds without any pack,
                // while FKC's own builds, whose catalog lists every key, hid that.
                fun pack(id: String) {
                    l(id)?.let { detektPlugins(dh = this, it) }
                }
                val packs = if (detekt2) DETEKT2_RULE_PACKS else DETEKT1_RULE_PACKS
                packs.forEach(::pack)
                // A JitPack-only pack as a default would fail every build whose repositories lack
                // JitPack, and FKC can't add a repository (a settings `FAIL_ON_PROJECT_REPOS`
                // rejects it).
                val optIn = if (detekt2) DETEKT2_OPT_IN_RULE_PACKS else DETEKT1_OPT_IN_RULE_PACKS
                optIn.forEach { id -> onLibrary(id) { detektPlugins(dh = this, it) } }

                val prefix = if (detekt2) "detekt2-" else "detekt-"
                if (conf.kotlinConfig.setupCompose) {
                    pack(prefix + "compose")
                }
                // Its rules guard a published API (no public internals, explicit return types), so
                // an unpublished module (an app's internal library) gets only noise from them.
                if (conf.enablePublication == true) {
                    pack(prefix + "libraries")
                }
                // The rules module itself analyses without its own jar: that would be a cycle.
                conf.detektRulesProject?.takeIf { it != path }?.let { rules ->
                    detektPlugins(dh = this, project(mapOf("path" to rules)))
                }
            }
        }
    }
}

/**
 * The baselines the merge reads: only those of tasks that run. A disabled task (a filtered-out
 * target, or a compilation `detektMain` already covers) writes nothing, but its file from an older
 * build stays in `build/`, and merging it kept findings for code long gone. Read lazily, so a task
 * disabled after this call is left out too.
 */
private fun <T : Task> Task.enabledBaselines(
    tasks: DomainObjectCollection<T>,
    baseline: (T) -> Provider<RegularFile>,
): Provider<List<Provider<RegularFile>>> =
    project.provider { tasks.filter { it.enabled }.map(baseline) }

/** What FKC sets on either Detekt line; each line's adapter applies it in its own types. */
private class DetektSettings(
    val ignoreFailures: Boolean,
    val autoCorrect: Boolean,
    val basePath: Directory,
    val config: List<RegularFile>,
    private val configGenerators: TaskCollection<Task>,
    private val rulePackDefaults: Provider<RegularFile>?,
    private val workNotePolicy: Provider<RegularFile>,
    val baseline: File,
    /** Where a baseline task writes its part when `detektBaselineMerge` merges them. */
    val intermediateBaseline: (taskName: String) -> Provider<RegularFile>,
    val mergeBaselines: TaskProvider<MergeDetektBaselinesTask>?,
    val ignoredBuildTypes: List<String>,
    val ignoredFlavors: List<String>,
    val testsDisabled: Boolean,
) {
    fun applyConfigTo(task: Task, target: ConfigurableFileCollection) {
        // Keep the extension's live config in the middle. Detekt gives later files precedence.
        // The generator reads the extension directly and must keep the consumer's destination.
        target.setFrom(listOfNotNull(rulePackDefaults) + target.from + workNotePolicy)
        // The generator can write this input when requested. A plain lint run uses existing config.
        task.mustRunAfter(configGenerators)
    }
}

/** Detekt 1 only: Detekt 2 has no compiler plugin. */
private fun Project.setupDetektCompilerPolicy(s: DetektSettings) {
    if (!plugins.hasPlugin(DetektKotlinCompilerPlugin::class.java)) return
    tasks.withType<KotlinJvmCompile>().configureEach {
        extensions.findByType(KotlinCompileTaskDetektExtension::class.java)?.config?.let {
            s.applyConfigTo(this, it)
            // Detekt's Kotlin subplugin reads these files for its options and config digest.
            inputs.files(it)
        }
    }
}

/**
 * Which Detekt line analyses this module.
 *
 * The line the module applied itself wins: both lines register the extension `detekt`, so one
 * project can hold only one. Otherwise Detekt 2 when the module's stdlib is 2.2 or newer:
 * Detekt 1.23 embeds Kotlin 2.0, which can't read that stdlib's metadata, so its type-resolved
 * rules go silent with no warning (Detekt 1.23.8 CLI, `RedundantHigherOrderMapUsage` on
 * `List.map`: found with stdlib 2.1.21, missing with 2.4.20; Detekt 2 finds it). Below 2.2
 * Detekt 1 keeps working, and stays: Detekt 2 is a pre-release that renames rules and config.
 *
 * Detekt 2 needs AGP 8.8.2 or newer (its migration guide); with an older AGP on the build
 * classpath every module stays on Detekt 1.
 */
private fun Project.usesDetekt2(conf: FluxoConfigurationExtensionImpl): Boolean {
    val (detekt2, reason) = when {
        DETEKT2_IDS.any(pluginManager::hasPlugin) -> true to "applied by the module"

        DETEKT1_IDS.any(pluginManager::hasPlugin) -> false to "applied by the module"

        AgpVersion.current(this)?.let { it < DETEKT2_MIN_AGP } == true ->
            false to "Detekt 2 needs AGP $DETEKT2_MIN_AGP or newer"

        parseDetektLangVersion(conf.kotlinConfig.coreLibs) >= DETEKT2_MIN_STDLIB -> {
            conf.ctx.buildEndReport.hintOnDetekt2Failure(this)
            true to "stdlib ${conf.kotlinConfig.coreLibs}: Detekt 1 can't read stdlib " +
                "$DETEKT2_MIN_STDLIB_TEXT+, so its type-resolved rules would go silent"
        }

        else -> false to "stdlib ${conf.kotlinConfig.coreLibs} is readable by Detekt 1"
    }
    conf.ctx.logDecision(
        project = this,
        setting = "Detekt",
        value = if (detekt2) "2 (dev.detekt)" else "1 (io.gitlab.arturbosch.detekt)",
        reason = reason,
        howToChange = "apply the other line's plugin id in the module's plugins block",
    )
    return detekt2
}

/**
 * Moving to Detekt 2 can fail a build that passed on Detekt 1: its baselines match nothing,
 * rules and config keys were renamed, and its type resolution finds what Detekt 1 missed.
 * Only for modules FKC moved: a module that applied Detekt 2 itself chose it knowingly.
 * Printed only when a Detekt 2 task fails, since a line on every build would be noise long
 * after the upgrade.
 */
private fun fluxo.conf.BuildEndReport.hintOnDetekt2Failure(project: Project) {
    val module = project.path
    project.tasks.withType<Detekt2>().configureEach {
        hintOnFailure(
            taskPath = path,
            hint = "w: Module '$module' runs Detekt 2, chosen by FluxoKMPConf because its " +
                "Kotlin stdlib is $DETEKT2_MIN_STDLIB_TEXT or newer, which Detekt 1 can't " +
                "read. Detekt 1 baselines match nothing in Detekt 2 (regenerate: " +
                "./gradlew detektBaselineMerge), the `formatting` config section is now " +
                "`ktlint`, some rules were renamed, and type resolution finds issues Detekt 1 " +
                "missed: https://detekt.dev/docs/next/introduction/migration " +
                "To stay on Detekt 1, apply id(\"io.gitlab.arturbosch.detekt\") in the module.",
        )
    }
}

private fun Project.setupDetekt1(
    s: DetektSettings,
    conf: FluxoConfigurationExtensionImpl,
): DomainObjectCollection<Detekt> {
    configureExtensionIfAvailable<DetektExtension>(DetektPlugin.DETEKT_EXTENSION) {
        // See configureDetekt2Extension: Gradle already runs tasks in parallel.
        parallel = !gradle.startParameter.isParallelProjectExecutionEnabled
        buildUponDefaultConfig = true
        ignoreFailures = s.ignoreFailures
        autoCorrect = s.autoCorrect
        basePath = s.basePath.asFile.absolutePath
        this.ignoredBuildTypes = s.ignoredBuildTypes
        this.ignoredFlavors = s.ignoredFlavors
        if (s.config.isNotEmpty()) {
            @Suppress("SpreadOperator")
            config.from(*s.config.toTypedArray())
        }
        baseline = s.baseline
        if (s.testsDisabled) {
            enableCompilerPlugin.set(false)
        }
    }

    // Detekt 1 analyses with the language version and JVM target FKC passes, clamped to
    // what its embedded Kotlin 2.0 knows.
    val kc = conf.kotlinConfig
    val firstInBuild = conf.ctx::firstInBuild
    val (lang) = kc.langAndApiVersions(isTest = false)
    val baselineTasks = tasks.withType<DetektCreateBaselineTask>()
    baselineTasks.configureEach {
        s.applyConfigTo(this, config)
        excludeGeneratedSources()
        // FIXME: Use kotlin settings directly from the linked kotlin compilation task?
        jvmTarget = clampJvmTargetForDetekt(kc.jvmTarget, logger, firstInBuild)
        lang?.let {
            languageVersion.set(clampKotlinLangVersionForDetekt(it.version, logger, firstInBuild))
        }
        s.mergeBaselines?.let {
            baseline.set(s.intermediateBaseline(name))
            finalizedBy(it)
        }
    }
    s.mergeBaselines?.configure {
        mustRunAfter(baselineTasks)
        baselineFiles.from(enabledBaselines(baselineTasks) { it.baseline })
    }

    detekt1SharedKmpSourceSets()

    val detektTasks = tasks.withType<Detekt>()
    detektTasks.configureEach {
        s.applyConfigTo(this, config)
        if (s.testsDisabled) {
            disableTask("tests are disabled")
        }
        // FIXME: Use kotlin settings directly from the linked kotlin compilation task?
        jvmTarget = clampJvmTargetForDetekt(kc.jvmTarget, logger, firstInBuild)
        lang?.let {
            languageVersion = clampKotlinLangVersionForDetekt(it.version, logger, firstInBuild)
        }
        if (DEBUG_DETEKT_LOGS) {
            debug = true
        }
        excludeGeneratedSources()
        // Conventions: a consumer's own Detekt task keeps the reports it asked for.
        reports.apply {
            sarif.required.convention(true)
            html.required.convention(true)
            txt.required.convention(false)
            md.required.convention(false)
            xml.required.convention(false)
        }
    }

    if (!s.testsDisabled) {
        conf.ctx.detektReports?.configure {
            // Detekt's report property is empty when a consumer's `sarif.required = false`,
            // and an empty one fails `check` while Gradle builds the task graph.
            for (task in detektTasks) {
                val sarif = task.sarifReportFile
                if (task.enabled && sarif.isPresent) {
                    dependsOn(task)
                    input.from(sarif)
                }
            }
        }
    }
    return detektTasks
}

/**
 * Detekt 1 gives each KMP compilation a task over that compilation's own source sets, and shared
 * main ones come through the metadata compilations; a source set no compilation includes
 * directly (the shared test ones: `commonTest`, `nativeTest`, …) went unanalysed. Detekt's plain
 * task takes them, without type resolution, as Detekt 2's per-source-set tasks do; its baseline
 * task takes the same files, so findings there can be baselined.
 */
private fun Project.detekt1SharedKmpSourceSets() {
    val kmp = mppExtOrNull ?: return
    val unanalysed = provider {
        val direct = kmp.targets.flatMap { it.compilations }
            .flatMapTo(HashSet()) { it.kotlinSourceSets }
        kmp.sourceSets.filter { it !in direct }.map { it.kotlin.sourceDirectories }
    }
    tasks.namedCompat {
        it == DetektPlugin.DETEKT_TASK_NAME || it == DetektPlugin.BASELINE_TASK_NAME
    }.configureEach { (this as SourceTask).source(unanalysed) }
}

private fun Project.configureDetekt2Extension(s: DetektSettings) {
    // Conventions, so what the consumer sets wins whether its convention plugin ran before
    // `fkcSetup*()` or its script after. Only `ignoreFailures` is set: `detektBaselineMerge`
    // needs every baseline task to finish despite findings.
    configureExtensionIfAvailable<Detekt2Extension>(DetektPlugin.DETEKT_EXTENSION) {
        // With parallel project execution Gradle already runs many tasks at once, and Detekt's
        // own threads only take cores from them: on a 16-core multi-module Android build it
        // halved one Detekt task yet made an incremental `check` slower (3m34s → 4m04s).
        parallel.convention(!gradle.startParameter.isParallelProjectExecutionEnabled)
        buildUponDefaultConfig.convention(true)
        ignoreFailures.set(s.ignoreFailures)
        autoCorrect.convention(s.autoCorrect)
        basePath.convention(s.basePath)
        ignoredBuildTypes.convention(s.ignoredBuildTypes)
        ignoredFlavors.convention(s.ignoredFlavors)
        // Detekt 2 presets `config/detekt/detekt.yml` with an explicit `setFrom` (2.0.0-alpha.6
        // `DetektBasePlugin`), so a convention would be ignored, and a file given twice is applied
        // twice. Holding nothing beyond FKC's own files, `config` gets FKC's list in its
        // order; holding a consumer's layers, those stay and FKC's missing files join them.
        if (s.config.isNotEmpty()) {
            val own = s.config.mapTo(HashSet()) { it.asFile.absoluteFile }
            val present = config.files.mapTo(HashSet()) { it.absoluteFile }
            when {
                own.containsAll(present) -> config.setFrom(s.config)
                else -> config.from(s.config.filter { it.asFile.absoluteFile !in present })
            }
        }
        baseline.convention(layout.file(provider { s.baseline }))
    }
}

private fun Project.setupDetekt2(
    s: DetektSettings,
    ctx: FluxoKmpConfContext,
): DomainObjectCollection<Detekt2> {
    configureDetekt2Extension(s)

    // Detekt 2 takes the language version, API version and JVM target from each task's compile
    // task, and its own compiler reads every stdlib FKC supports; only versions newer than
    // that compiler are capped.
    capDetekt2KotlinVersions()
    val baselineTasks = tasks.withType<Detekt2CreateBaselineTask>()
    baselineTasks.configureEach {
        s.applyConfigTo(this, config)
        s.mergeBaselines?.let {
            baseline.set(s.intermediateBaseline(name))
            finalizedBy(it)
        }
    }
    s.mergeBaselines?.configure {
        mustRunAfter(baselineTasks)
        baselineFiles.from(enabledBaselines(baselineTasks) { it.baseline })
    }

    // Detekt 2 runs Kotlin's Analysis API inside the Gradle daemon, and that registers its
    // services in one process-wide application object: two Detekt 2 tasks starting together
    // race on it and one fails at random ("Key …BuiltinsVirtualFileProvider duplicated" from
    // `StandaloneProjectFactory.registerApplicationServices`). So they run one at a time.
    val analysisLock = gradle.sharedServices.registerIfAbsent(
        "fluxoDetekt2AnalysisLock",
        Detekt2AnalysisLock::class.java,
    ) { maxParallelUsages.set(1) }
    baselineTasks.configureEach {
        usesService(analysisLock)
        excludeGeneratedSources()
    }
    val detektTasks = tasks.withType<Detekt2>()
    detektTasks.configureEach {
        s.applyConfigTo(this, config)
        usesService(analysisLock)
        excludeGeneratedSources()
        if (s.testsDisabled) {
            disableTask("tests are disabled")
        }
        if (DEBUG_DETEKT_LOGS) {
            debug.set(true)
        }
        // Conventions: a consumer's own Detekt task (a probe, a policy gate reading checkstyle)
        // keeps the reports it asked for, whichever action runs first.
        reports.sarif.required.convention(true)
        reports.html.required.convention(true)
        reports.markdown.required.convention(false)
        reports.checkstyle.required.convention(false)
    }
    if (mppExtOrNull == null) {
        // Guarded by name: AGP is compileOnly, and its types load only on this path.
        if (extensions.findByName("androidComponents") != null) {
            disableSkippedAndroidDetektVariants(s.ignoredBuildTypes, s.ignoredFlavors)
        }
        useCompileClasspathInAndroidDetekt2()
        analyseSkippedSourceSets()
    }

    if (!s.testsDisabled) {
        val analysisTasks = detekt2AnalysisTasks()
        ctx.detektReports?.configure {
            for (task in analysisTasks.get()) {
                val sarif = task.reports.sarif
                if (task.enabled && sarif.required.get()) {
                    dependsOn(task)
                    input.from(sarif.outputLocation)
                }
            }
        }
    }
    return detektTasks
}

/**
 * The Detekt 2 tasks that analyse this module once each.
 *
 * Detekt 2 registers a type-resolved task per JVM/Android compilation and, beside them, a plain
 * task per source set (`detekt<SourceSet>SourceSet`), so a source set a JVM/Android compilation
 * covers would be analysed twice: double the time and duplicate findings in the merged report.
 * Only the source sets no such compilation covers (native, JS, Wasm, shared non-JVM ones) keep
 * their plain task. A compilation counts only while its Detekt task is enabled: with the JVM and
 * Android targets filtered out by `KMP_TARGETS`, `commonTest` would otherwise go unanalysed.
 * The plain `detekt` task is left out too: its default sources are what the `main`/`test`
 * compilations already analyse with types.
 */
private fun Project.detekt2AnalysisTasks(): Provider<List<Detekt2>> = provider {
    val kmp = mppExtOrNull
    val covered: Set<String>? = kmp?.targets
        ?.filter { it.platformType in JVM_PLATFORMS }
        ?.flatMap { t ->
            t.compilations.filter { c ->
                detektTaskNames(t, c, this).any { tasks.findByName(it)?.enabled == true }
            }
        }
        ?.flatMapTo(HashSet()) { c -> c.allKotlinSourceSets.map { it.name.capitalized() } }
    tasks.withType(Detekt2::class.java).filter { task ->
        // A disabled task (a skipped variant or filtered target) runs nothing, but depending on it
        // still runs its compilation.
        if (!task.enabled) return@filter false
        val sourceSet = task.name.removePrefix(DETEKT_TASK_NAME).removeSuffix(SOURCE_SET_SUFFIX)
        // A source-set task runs only when no type-resolved task covers its source set
        // (`analyseSkippedSourceSets`); single-target modules have no such cover.
        when {
            task.name == DETEKT_TASK_NAME -> false
            !task.name.endsWith(SOURCE_SET_SUFFIX) -> true
            covered == null -> true
            else -> sourceSet !in covered
        }
    }
}

/**
 * Detekt tasks over a target `KMP_TARGETS` filters out must not run: their classpath is that
 * target's disabled compilation, which may not even resolve (AGP 9's consumer-applied `android`
 * target). Matched by name from the Kotlin model, so custom target names work: Detekt 1 names a
 * task after the target then the compilation, Detekt 2 after the compilation then the target,
 * and in a single-target module both use the compilation alone.
 */
internal fun KotlinTarget.disableDetektTasks(project: Project) {
    val target = this
    compilations.configureEach {
        disableDetektTasks(project, "target '${target.name}' is not in KMP_TARGETS")
    }
}

/** Disables both Detekt lines' analysis and baseline tasks over this compilation. */
internal fun KotlinCompilation<*>.disableDetektTasks(project: Project, reason: String) {
    val names = detektTaskNames(target, compilation = this, project)
    project.tasks.namedCompat { it in names }.configureEach { disableTask(reason) }
}

/**
 * Names of the analysis and baseline tasks either Detekt line registers for [compilation]:
 * Detekt 1 names them after the target then the compilation, Detekt 2 after the compilation
 * then the target, and in a single-target module both use the compilation alone.
 */
private fun detektTaskNames(
    target: KotlinTarget,
    compilation: KotlinCompilation<*>,
    project: Project,
): Set<String> {
    val c = compilation.name.capitalized()
    val t = target.name.capitalized()
    val suffixes = if (project.mppExtOrNull == null) listOf(c) else listOf(t + c, c + t)
    return suffixes.flatMapTo(HashSet()) {
        listOf(DETEKT_TASK_NAME + it, DETEKT_BASELINE_TASK_NAME + it)
    }
}

/**
 * Detekt 2 analyses each compilation with that compilation's language and API version, but its
 * own compiler rejects any version newer than one minor past itself (Detekt 2.0.0-alpha.6,
 * compiler 2.4.10: `"2.6" passed to --api-version, expected one of [2.0, …, 2.5]`). FKC's
 * experimental compilations, and any Kotlin newer than Detekt's, would fail every Detekt task;
 * they are analysed at that newest version instead. The bound comes from Detekt itself, so a
 * newer Detekt lifts it with no change here; a Detekt 2 without that function gets no cap.
 */
private fun Project.capDetekt2KotlinVersions() {
    val max = try {
        parseDetektLangVersion(getDetekt2CompilerVersion())
            .let { KotlinVersion(it.major, it.minor + 1) }
    } catch (_: LinkageError) {
        return
    }
    val capped = { v: String ->
        if (parseDetektLangVersion(v) <= max) v else "${max.major}.${max.minor}"
    }
    kotlinExtension.setupTargets {
        val target = this
        target.compilations.configureEach {
            val names = detektTaskNames(target, compilation = this, project)
            val options = compileTaskProvider.map { it.compilerOptions }
            val lang = options.flatMap { it.languageVersion }.map { capped(it.version) }
            val api = options.flatMap { it.apiVersion }.map { capped(it.version) }
            tasks.withType(Detekt2::class.java).named { it in names }.configureEach {
                languageVersion.set(lang)
                apiVersion.set(api)
            }
            tasks.withType(Detekt2CreateBaselineTask::class.java).named { it in names }
                .configureEach {
                    languageVersion.set(lang)
                    apiVersion.set(api)
                }
        }
    }
}

/**
 * Warns when a module's own `detekt.yml` can never apply: FKC sets up no Detekt there
 * (`enableDetekt = false`, or verification off), and the module applies no Detekt plugin itself,
 * so its rules silently never run while the build stays green. Silent when the module applies
 * Detekt (its rules then run) or when tests are off for the whole build, a deliberate switch.
 * A root `config/detekt` file is not judged here: other modules may use it, and reading their
 * settings is cross-project access.
 */
internal fun Project.warnOnModuleDetektConfigThatNeverRuns(conf: FluxoConfigurationExtensionImpl) {
    val cause = when {
        conf.ctx.testsDisabled -> null
        !conf.enableDetekt -> "enableDetekt = false"
        !conf.setupVerification -> "setupVerification is off"
        else -> null
    }
    val config = layout.projectDirectory.file("detekt.yml").asFile
    val appliesDetekt = (DETEKT1_IDS + DETEKT2_IDS).any(pluginManager::hasPlugin)
    if (cause == null || !config.isFile || appliesDetekt) return
    logger.w(
        "Module '$path' has ${config.name}, but no Detekt runs here ($cause), so its rules are " +
            "never applied while the build passes. To run them, turn Detekt on for this module " +
            "(enableDetekt and setupVerification in fluxoConfiguration) or apply the Detekt " +
            "plugin in its plugins block; if the module is not to be analysed, delete the file.",
    )
}

/**
 * Generated sources (KSP, Room, BuildConfig, AIDL: everything under the module's
 * `build/generated`) are not the consumer's code and change with every generator run: no rule may
 * analyse them, and a baseline that captured them goes stale at once. A glob matching any
 * `build` directory can't express it: Detekt matches patterns relative to each source root, and KSP
 * registers `build/generated/ksp/<variant>/kotlin` as a root of its own, so a generated file's
 * relative path starts at its package. Its absolute path always starts with this directory.
 * Sources elsewhere in the build directory (a consumer's generated probe) are still analysed.
 */
private fun SourceTask.excludeGeneratedSources() {
    // A plain String: the configuration cache serialises what the Spec captures.
    val generated = project.layout.buildDirectory.dir("generated").get().asFile.absolutePath +
        File.separator
    exclude { it.file.absolutePath.startsWith(generated) }
}

/**
 * Detekt 2's Android tasks get a classpath without the module's own compiled Java and generated
 * classes (BuildConfig, R): AGP's built-in Kotlin leaves javac out of the compilation model Detekt
 * reads, so type-resolved rules miss every symbol from those sources while the build compiles
 * fine. Each variant task gets what its compilers really used instead: the Kotlin compile task's
 * `libraries` and output, plus javac's output (a real app's analysis went from false findings
 * on valid code, like Java-defined calls read as unreachable, to none).
 *
 * Replaced with `setFrom`: adding to the libraries Detekt chose (`from`) collides with them (17x
 * the compiler errors in that app). The analysis task reads them from `libraries` and ignores its
 * old `classpath`; the baseline task still has only `classpath`. A consumer that needs other
 * libraries sets them after FKC's setup. Tasks without both compile tasks keep Detekt's own.
 */
private fun Project.useCompileClasspathInAndroidDetekt2() {
    fun compileClasspathOf(task: Task, prefix: String): FileCollection? {
        val variant = task.name.removePrefix(prefix)
        val javaName = "compile${variant}JavaWithJavac"
        val kotlinName = "compile${variant}Kotlin"
        val isVariantTask = variant.isNotEmpty() && !variant.endsWith(SOURCE_SET_SUFFIX)
        val hasCompilers = javaName in tasks.names && kotlinName in tasks.names
        if (extensions.findByName("android") == null || !isVariantTask || !hasCompilers) return null
        val kotlin = tasks.named(kotlinName, KotlinJvmCompile::class.java)
        return files(
            kotlin.map { it.libraries },
            kotlin.flatMap { it.destinationDirectory },
            tasks.named(javaName, JavaCompile::class.java).flatMap { it.destinationDirectory },
        )
    }
    tasks.withType<Detekt2>().configureEach {
        compileClasspathOf(this, DETEKT_TASK_NAME)?.let { libraries.setFrom(it) }
    }
    tasks.withType<Detekt2CreateBaselineTask>().configureEach {
        compileClasspathOf(this, DETEKT_BASELINE_TASK_NAME)?.let { classpath.setFrom(it) }
    }
}

/**
 * In a single-target module each source set a verified variant compiles is analysed with types by
 * that variant's task, so its plain `detekt<SourceSet>SourceSet` task would only repeat it. A
 * source set that only skipped variants compile (`noVerificationBuildTypes`/
 * `noVerificationFlavors`, e.g. `src/release` with `release` skipped) has no such task: its plain
 * task runs, so that code is analysed without types instead of silently not at all.
 */
private fun Project.analyseSkippedSourceSets() {
    val typed = files(
        provider {
            tasks.withType(Detekt2::class.java)
                .filter {
                    it.enabled && it.name != DETEKT_TASK_NAME &&
                        !it.name.endsWith(SOURCE_SET_SUFFIX)
                }
                .map { it.source }
        },
    )
    tasks.withType(Detekt2::class.java).named { it.endsWith(SOURCE_SET_SUFFIX) }.configureEach {
        val own = source
        onlyIf("it has files no type-resolved Detekt task analyses") {
            !typed.files.containsAll(own.files)
        }
    }
}

private fun Project.detektConfigFiles(
    rootProjectDir: Directory,
    setupCompose: Boolean,
): List<RegularFile> {
    var configDir = rootProjectDir.dir(CONFIG_DIR_NAME)
        .takeIf { it.asFile.exists() } ?: rootProjectDir
    configDir = configDir.let {
        val detektDir = it.dir("detekt")
        if (detektDir.asFile.exists()) detektDir else it
    }
    // Detekt lets a later file win (`CompositeConfig(next, previous)`), so the module's own file
    // goes last: it narrows the root settings for this module.
    val files = arrayListOf(
        configDir.file("detekt.yml"),
        configDir.file("detekt-formatting.yml"),
    )
    if (setupCompose) {
        files += configDir.file("detekt-compose.yml")
    }
    files += layout.projectDirectory.file("detekt.yml")
    files.retainAll {
        val f = it.asFile
        f.exists() && f.canRead()
    }
    return files
}

internal fun String.capitalized() = replaceFirstChar { it.uppercase() }

private fun Project.detektPlugins(dh: DependencyHandler, dependencyNotation: Any) =
    addAndLog(dh, "detektPlugins", dependencyNotation)

/** Detekt config for the added rule packs whose own defaults report correct code; "" for none. */
private fun detektRulePackSettings(detekt2: Boolean, published: Boolean): String = buildString {
    // Public declarations are expected in a published library.
    if (published) {
        append("libraries:\n  LibraryEntitiesShouldNotBePublic:\n    active: false\n")
    }
    // The pack repeats the warnings of the Kotlin compiler inside Detekt 2, whatever Kotlin the
    // module uses. Detekt's own `VarCouldBeVal` still finds a `var` that is never reassigned.
    // The list replaces the pack's own, so it repeats that one entry.
    if (detekt2) {
        append("compiler:\n  CompilerDiagnostics:\n    ignoreDiagnostic:\n")
        (listOf("REDUNDANT_VISIBILITY_MODIFIER") + FALSE_CAN_BE_VAL_WARNINGS)
            .forEach { append("      - '$it'\n") }
    }
}

/** Catalog keys of the rule packs every module gets; `compose`/`libraries` are conditional. */
private val DETEKT1_RULE_PACKS = arrayOf(
    "detekt-arrow",
    "detekt-compiler",
    "detekt-faire",
    "detekt-formatting",
    "detekt-ruleauthors",
    "detekt-verify-implementation",
)

/**
 * Packs only a consumer's own catalog entry adds: `explicit` is published only on JitPack, and
 * `hbmartin` turns on every one of its opinionated rules by default.
 */
private val DETEKT1_OPT_IN_RULE_PACKS = arrayOf(
    "detekt-explicit",
    "detekt-hbmartin",
)

/** @see DETEKT1_OPT_IN_RULE_PACKS */
private val DETEKT2_OPT_IN_RULE_PACKS = arrayOf("detekt2-hbmartin")

/** A pack built for Detekt 1 can't load in Detekt 2; see the `detekt2-` catalog keys. */
private val DETEKT2_RULE_PACKS = arrayOf(
    "detekt2-compiler",
    "detekt2-faire",
    "detekt2-formatting",
    "detekt2-ruleauthors",
)

private val DETEKT1_IDS = arrayOf(
    "io.gitlab.arturbosch.detekt",
    "io.github.detekt.gradle.compiler-plugin",
)

private val DETEKT2_IDS = arrayOf("dev.detekt", "dev.detekt.gradle.compiler-plugin")

/** Detekt 2's documented AGP floor (its 2.0 migration guide). */
private val DETEKT2_MIN_AGP = KotlinVersion(8, 8, 2)

private const val DETEKT2_MIN_STDLIB_TEXT = "2.2"

private val DETEKT2_MIN_STDLIB = parseDetektLangVersion(DETEKT2_MIN_STDLIB_TEXT)

internal const val DETEKT_TASK_NAME = "detekt"

internal const val DETEKT_BASELINE_TASK_NAME = "detektBaseline"

private const val SOURCE_SET_SUFFIX = "SourceSet"

private const val BASELINE = "baseline"

private const val EXT = "xml"

private const val DETEKT_BASELINE_FILE_NAME = "detekt-$BASELINE.$EXT"

private val TEST_TASK_PREFIXES = arrayOf(CHECK_TASK_NAME, TEST_TASK_NAME)

/** A lock only: registered with `maxParallelUsages = 1`, it holds no state. */
internal interface Detekt2AnalysisLock : BuildService<BuildServiceParameters.None>

private val JVM_PLATFORMS = setOf(KotlinPlatformType.jvm, KotlinPlatformType.androidJvm)
