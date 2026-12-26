@file:Suppress("KDocUnresolvedReference", "NestedBlockDepth")

package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.deps.loadAndApplyPluginIfNotApplied
import fluxo.conf.deps.tryGetClassForName
import fluxo.conf.dsl.BinaryCompatibilityValidatorConfig
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.configureExtension
import fluxo.conf.impl.namedCompat
import fluxo.conf.impl.withType
import fluxo.log.l
import java.nio.file.Files
import kotlinx.validation.ApiValidationExtension
import kotlinx.validation.ExperimentalBCVApi
import kotlinx.validation.KotlinApiBuildTask
import kotlinx.validation.KotlinApiCompareTask
import kotlinx.validation.api.klib.KlibSignatureVersion
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.internal.project.ProjectStateInternal
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

internal fun setupBinaryCompatibilityValidator(
    conf: FluxoConfigurationExtensionImpl,
    project: Project = conf.project,
): Unit = project.run r@{
    val ctx = conf.ctx
    val config = conf.apiValidationGetter
    val disabledByRelease = ctx.isRelease && config?.disableForNonRelease == true
    if (disabledByRelease || ctx.testsDisabled) {
        val isCalledExplicitly = ctx.startTaskNames.any {
            API_DUMP_SPEC.isSatisfiedBy(it) || API_CHECK_SPEC.isSatisfiedBy(it)
        }
        if (!isCalledExplicitly) {
            if (!ctx.isIncludedBuild) {
                logger.l("BinaryCompatibilityValidator checks are disabled")
            }
            return
        }
    }

    when (val type = conf.mode) {
        ConfigurationType.KOTLIN_MULTIPLATFORM -> {
            // Not deferred: its plugin must be applied before the module is evaluated.
            setupBinaryCompatibilityValidatorTs(config, ctx, hasWebTarget = conf.kmpHasWebTarget)
            onceOwnPluginsAreApplied { setupKmpBinaryCompatibilityValidator(conf, config, ctx) }
        }

        ConfigurationType.ANDROID_LIB,
        ConfigurationType.KOTLIN_JVM,
        ConfigurationType.GRADLE_PLUGIN,
        -> onceOwnPluginsAreApplied {
            if (!setupKotlinAbiValidationIfUsable(conf, isMultiplatform = false)) {
                setupBinaryCompatibilityValidator(config, ctx)
            }
        }

        else ->
            error("Unsupported project type for BinaryCompatibilityValidator checks: $type")
    }
}

/**
 * Whether the module applies BCV decides the engine, and BCV fails to apply once fluxo has taken
 * its task names. A root script (`subprojects { fkcSetup*() }`) sets a module up before the
 * module's own `plugins {}` block runs, so there [action] waits for the end of the module's script.
 * Elsewhere it runs at once, as a script may use the tasks right after the setup call.
 */
private fun Project.onceOwnPluginsAreApplied(action: Project.() -> Unit) {
    val state = state
    // Gradle has no public way to ask whether a project's evaluation has started.
    if (state is ProjectStateInternal && state.isUnconfigured) {
        afterEvaluate { action() }
    } else {
        action()
    }
}

private fun Project.setupKmpBinaryCompatibilityValidator(
    conf: FluxoConfigurationExtensionImpl,
    config: BinaryCompatibilityValidatorConfig?,
    ctx: FluxoKmpConfContext,
) {
    val kgpEngine = setupKotlinAbiValidationIfUsable(conf, isMultiplatform = true)
    if (!kgpEngine) {
        setupBinaryCompatibilityValidator(config, ctx)
        // KGP's engine dumps the Android main compilation itself.
        setupKmpAndroidMainApiValidation(ctx)
    }

    if (!kgpEngine) {
        setupKmpBcvTargetFilters(ctx)
        val klib = AbiTasks(check = "klibApiCheck", update = "klibApiDump")
        skipPartialAbiDump(conf, klib) { it !in KmpTargetCode.COMMON_JVM }
    }
}

private fun Project.setupKmpBcvTargetFilters(ctx: FluxoKmpConfContext) {
    // API checks are available only for JVM and Android targets.
    if (!ctx.isTargetEnabled(KmpTargetCode.JVM) || !ctx.isTargetEnabled(KmpTargetCode.ANDROID)) {
        tasks.withType<KotlinApiCompareTask> {
            val target = getTargetForTaskName(taskName = name)
            if (target != null) {
                val isAllowed = ctx.isMultiplatformApiTargetAllowed(target)
                if (!isAllowed && enabled) {
                    enabled = false
                    logger.l("API check $this disabled!")
                }
            }
        }
    }
}

private fun Project.setupBinaryCompatibilityValidator(
    config: BinaryCompatibilityValidatorConfig?,
    ctx: FluxoKmpConfContext,
) {
    logger.l("Setup BinaryCompatibilityValidator")
    failIfBcvClassesAreHidden()

    ctx.loadAndApplyPluginIfNotApplied(
        id = KOTLINX_BCV_PLUGIN_ID,
        className = KOTLINX_BCV_PLUGIN_CLASS_NAME,
        catalogPluginIds = KOTLINX_BCV_PLUGIN_ALIASES,
        catalogVersionIds = KOTLINX_BCV_PLUGIN_ALIASES,
        project = this,
        // Explicit classpath for direct plugin classes interaction.
        canLoadDynamically = false,
    ).orThrow()

    // Without an `apiValidation {}` block the documented defaults apply, klib dumps included, as
    // on the Kotlin Gradle plugin's engine; the dumps then match whichever engine runs.
    val settings = config ?: BinaryCompatibilityValidatorConfig()
    configureExtension<ApiValidationExtension>(KOTLINX_BCV_EXTENSION_NAME) {
        ignoredPackages += settings.ignoredPackages
        nonPublicMarkers += settings.nonPublicMarkers
        ignoredClasses += settings.ignoredClasses
        configureKlibValidation(settings)
    }

    // BCV reads the committed dumps without ordering itself after the tasks that write them, so
    // Gradle fails a build that runs both (`apiDump check`).
    val dumps = tasks.named(Spec<String> { it.endsWith("ApiDump") })
    tasks.named(Spec<String> { it.endsWith("ApiCheck") || it == "klibApiExtractForValidation" })
        .configureEach { mustRunAfter(dumps) }
}

/** Else the build fails with only the name of a BCV class, which tells nobody what to change. */
private fun Project.failIfBcvClassesAreHidden() {
    val isApplied = pluginManager.hasPlugin(KOTLINX_BCV_PLUGIN_ID)
    if (!isApplied || tryGetClassForName(KOTLINX_BCV_PLUGIN_CLASS_NAME) != null) return
    throw GradleException(
        "fluxo can't set up the API checks of '$path': only that module has " +
            "$KOTLINX_BCV_PLUGIN_ID on its build classpath, where fluxo can't see it. Remove " +
            "the plugin from the module to use the API checks of Kotlin 2.2+. To keep it, also " +
            "add `id(\"$KOTLINX_BCV_PLUGIN_ID\") version \"<the same version>\" apply false` " +
            "to the `plugins {}` block of the root build script.",
    )
}

private fun Project.setupKmpAndroidMainApiValidation(ctx: FluxoKmpConfContext) {
    if (!ctx.isTargetEnabled(KmpTargetCode.ANDROID)) {
        return
    }

    plugins.withId(KOTLINX_BCV_PLUGIN_ID) {
        if (tasks.names.contains(ANDROID_API_CHECK_TASK)) {
            return@withId
        }
        val kotlin = extensions.findByName("kotlin") as? KotlinMultiplatformExtension
            ?: return@withId
        kotlin.targets
            .matching { it.platformType == KotlinPlatformType.androidJvm }
            .configureEach {
                // AGP-9 KMP exposes `main`/`hostTest` compilations (no `release`); wire the
                // Android-main API lane off the main compilation's classes.
                // `?.let`, not `?: return@configureEach`: an elvis-return out of this inlined
                // receiver lambda makes Kotlin's CFG mark the whole body unreachable
                // (spurious UNREACHABLE_CODE/UNUSED_VARIABLE), silently dropping the lane.
                compilations.findByName("main")?.let {
                    registerAndroidMainApiTasks(it.output.classesDirs)
                }
            }
    }
}

private fun Project.registerAndroidMainApiTasks(classesDirs: ConfigurableFileCollection) {
    val extension = extensions.getByType(ApiValidationExtension::class.java)
    val projectName = name
    val dumpFileName = "$projectName.api"
    val generatedAndroidApiFile = layout.buildDirectory.file("$API_DIR/android/$dumpFileName")
    val projectAndroidApiFile = layout.projectDirectory.file("$API_DIR/android/$dumpFileName")
    val apiEnabled = projectName !in extension.ignoredProjects && !extension.validationDisabled

    val apiBuild = tasks.register(ANDROID_API_BUILD_TASK, KotlinApiBuildTask::class.java) {
        isEnabled = apiEnabled
        description = "Builds Kotlin API for the Android main compilation of $projectName"
        inputClassesDirs.from(classesDirs)
        outputApiFile.set(generatedAndroidApiFile)
        // Reuse BCV's own JVM runtime resolver (created unconditionally by its `configureProject`)
        // so the android-main dump filters external classes exactly as BCV's JVM lane does — same
        // resolution, consistent dumps. Coupling to this internal config name is acceptable because
        // BCV is consumer-declared and effectively pinned (canLoadDynamically=false); if a future
        // BCV renames it this `named` fails fast and loud rather than silently mis-dumping.
        runtimeClasspath.from(configurations.named("bcv-rt-jvm-cp-resolver"))
    }

    val apiCheck = tasks.register(ANDROID_API_CHECK_TASK, KotlinApiCompareTask::class.java) {
        isEnabled = apiEnabled
        group = "verification"
        description = "Checks Android main signatures against the golden API file for $projectName"
        projectApiFile.set(projectAndroidApiFile)
        generatedApiFile.set(apiBuild.flatMap { task -> task.outputApiFile })
    }

    val apiDump = tasks.register(ANDROID_API_DUMP_TASK) {
        enabled = apiEnabled
        group = "other"
        description = "Syncs the Android main API file for $projectName"
        dependsOn(apiBuild)
        inputs.file(apiBuild.flatMap { task -> task.outputApiFile })
        outputs.file(projectAndroidApiFile)
        doLast {
            val fromFile = generatedAndroidApiFile.get().asFile
            val toFile = projectAndroidApiFile.asFile
            if (fromFile.exists()) {
                fromFile.copyTo(toFile, overwrite = true)
            } else {
                Files.deleteIfExists(toFile.toPath())
            }
        }
    }

    tasks.named("apiCheck") { dependsOn(apiCheck) }
    tasks.named("apiDump") { dependsOn(apiDump) }
}

@OptIn(ExperimentalBCVApi::class)
private fun ApiValidationExtension.configureKlibValidation(
    config: BinaryCompatibilityValidatorConfig,
) {
    klib.enabled = config.klibValidationEnabled
    config.klibSignatureVersion?.let {
        klib.signatureVersion = KlibSignatureVersion.of(it)
    }
}

internal const val KOTLINX_BCV_PLUGIN_ID: String =
    "org.jetbrains.kotlinx.binary-compatibility-validator"
private const val ANDROID_API_BUILD_TASK = "androidApiBuild"
private const val ANDROID_API_CHECK_TASK = "androidApiCheck"
private const val ANDROID_API_DUMP_TASK = "androidApiDump"

private val KOTLINX_BCV_PLUGIN_ALIASES = arrayOf(
    "bcv",
    "kotlinx-bcv",
    "kotlinx-binCompatValidator",
    "binCompatValidator",
)

// `getTargetForTaskName` + `ApiTarget` live in the KGP-free `ApiTarget.kt`
// (split out so they're unit-testable; see that file's KDoc).
private fun FluxoKmpConfContext.isMultiplatformApiTargetAllowed(target: ApiTarget): Boolean =
    when (target) {
        ApiTarget.ANDROID -> isTargetEnabled(KmpTargetCode.ANDROID)
        ApiTarget.JVM -> isTargetEnabled(KmpTargetCode.JVM)
        ApiTarget.JS -> isTargetEnabled(KmpTargetCode.JS)
    }


/**
 * @see kotlinx.validation.configureCheckTasks
 * @see kotlinx.validation.KotlinApiBuildTask
 */
internal fun Project.bindToApiDumpTasks(task: TaskProvider<*>, optional: Boolean = false) {
    // Live by-name collections: they match BCV's tasks and the aliases fluxo registers for
    // KGP's engine whenever those appear, and stay empty in modules without ABI validation.
    val tasks = tasks
    val apiDumpTasks = tasks.namedCompat(API_DUMP_SPEC)
    if (!optional) {
        apiDumpTasks.configureEach { this.finalizedBy(task) }
    }
    task.configure { this.dependsOn(apiDumpTasks) }

    // Fix the issue with Gradle:
    //  "Task 'apiCheck' uses this output of task 'apiDump'
    //  without declaring an explicit or implicit dependency."
    val apiCheckTasks = tasks.namedCompat(API_CHECK_SPEC)
    apiCheckTasks.configureEach {
        this.mustRunAfter(apiDumpTasks)
    }
}

/** @see kotlinx.validation.BinaryCompatibilityValidatorPlugin */
private const val KOTLINX_BCV_PLUGIN_CLASS_NAME =
    "kotlinx.validation.BinaryCompatibilityValidatorPlugin"

private const val KOTLINX_BCV_EXTENSION_NAME = "apiValidation"


// apiDump
private val API_DUMP_SPEC = Spec<String> {
    (it.startsWith("api") && it.endsWith("Dump")) || it == KGP_ABI_UPDATE_TASK
}

// apiCheck
private val API_CHECK_SPEC = Spec<String> {
    (it.startsWith("api") && it.endsWith("Check")) || it == KGP_ABI_CHECK_TASK
}


/**
 * Fallback name of the directory holding BCV's API dumps.
 *
 * BCV ≥ 0.14.0 exposes per-project customisation via
 * [kotlinx.validation.ApiValidationExtension.apiDumpDirectory], but does NOT
 * publish a top-level `API_DIR` constant — so this stays as the fallback used
 * when consumers haven't customised the directory.
 *
 * Wiring the customised value through to [fluxo.shrink.ShrinkerKeepRulesFromApiTask]
 * and [fluxo.artifact.proc.SetupArtifactsProcessing] requires capturing the
 * extension value at configuration time and routing it as a CC-safe task input
 * — a deliberate refactor scheduled with the next BCV bump, not a drop-in swap.
 */
internal const val API_DIR = "api"
