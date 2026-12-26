@file:Suppress("KDocUnresolvedReference", "NestedBlockDepth")

package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.deps.hiddenPluginMessage
import fluxo.conf.deps.loadAndApplyPluginIfNotApplied
import fluxo.conf.deps.onceOwnPluginsAreApplied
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
    val disabledForNonRelease = !ctx.isRelease && config?.disableForNonRelease == true
    if (disabledForNonRelease || ctx.testsDisabled) {
        val isCalledExplicitly = ctx.startTaskNames.any {
            API_DUMP_SPEC.isSatisfiedBy(it) || API_CHECK_SPEC.isSatisfiedBy(it)
        }
        if (!isCalledExplicitly) {
            if (!ctx.isIncludedBuild) {
                logger.l("BinaryCompatibilityValidator checks are disabled")
            }
            // BCV in the root has registered this module's checks whatever fluxo does.
            if (isCheckedByRootBcv(ctx)) {
                tasks.withType<KotlinApiCompareTask> { enabled = false }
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

private fun Project.setupKmpBinaryCompatibilityValidator(
    conf: FluxoConfigurationExtensionImpl,
    config: BinaryCompatibilityValidatorConfig?,
    ctx: FluxoKmpConfContext,
) {
    if (setupKotlinAbiValidationIfUsable(conf, isMultiplatform = true)) return

    setupBinaryCompatibilityValidator(config, ctx)
    // Kotlin's own engine dumps the Android main compilation itself.
    setupKmpAndroidMainApiValidation(ctx)
    setupKmpBcvTargetFilters(ctx)
    val klib = AbiTasks(check = "klibApiCheck", update = "klibApiDump")
    skipPartialAbiDump(conf, klib) { it !in KmpTargetCode.COMMON_JVM }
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
    if (pluginManager.hasPlugin(KOTLINX_BCV_PLUGIN_ID) &&
        tryGetClassForName(KOTLINX_BCV_PLUGIN_CLASS_NAME) == null
    ) {
        val otherwise = "Remove it from the module to use the API checks of Kotlin 2.2+. "
        val job = "set up the API checks"
        throw GradleException(hiddenPluginMessage(KOTLINX_BCV_PLUGIN_ID, job, otherwise))
    }

    if (isCheckedByRootBcv(ctx)) {
        // Applying BCV here too fails the build.
        warnAboutSettingsRootBcvIgnores(config, ctx)
        runApiChecksAfterDumps()
        return
    }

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
    runApiChecksAfterDumps()
}

/**
 * BCV doesn't order its checks after the tasks that write the dumps they read, so Gradle fails a
 * build that runs both (`apiDump check`). They are `apiCheck` in a module with one target, else
 * `jvmApiCheck` and `klibApiCheck`.
 */
private fun Project.runApiChecksAfterDumps() {
    val dumps = tasks.namedCompat { it.endsWith("apiDump", ignoreCase = true) }
    tasks.namedCompat {
        it.endsWith("apiCheck", ignoreCase = true) || it == "klibApiExtractForValidation"
    }.configureEach { mustRunAfter(dumps) }
}

private fun Project.setupKmpAndroidMainApiValidation(ctx: FluxoKmpConfContext) {
    if (!ctx.isTargetEnabled(KmpTargetCode.ANDROID)) {
        return
    }

    // BCV registers no `apiDump` in a module its `ignoredProjects` names.
    val names = tasks.names
    if (ANDROID_API_CHECK_TASK in names || "apiDump" !in names) {
        return
    }
    val kotlin = extensions.findByName("kotlin") as? KotlinMultiplatformExtension
    kotlin?.targets
        ?.matching { it.platformType == KotlinPlatformType.androidJvm }
        ?.configureEach {
            // AGP-9 KMP exposes `main`/`hostTest` compilations (no `release`); wire the
            // Android-main API lane off the main compilation's classes.
            // `?.let`, not `?: return@configureEach`: an elvis-return out of this inlined
            // receiver lambda makes Kotlin's CFG mark the whole body unreachable
            // (spurious UNREACHABLE_CODE/UNUSED_VARIABLE), silently dropping the lane.
            compilations.findByName("main")?.let {
                registerAndroidMainApiTasks(it.output.classesDirs, ctx)
            }
        }
}

private fun Project.registerAndroidMainApiTasks(
    classesDirs: ConfigurableFileCollection,
    ctx: FluxoKmpConfContext,
) {
    // Absent when BCV is applied in the root.
    val extension = extensions.findByType(ApiValidationExtension::class.java)
    val projectName = name
    val dumpFileName = "$projectName.api"
    val generatedAndroidApiFile = layout.buildDirectory.file("$API_DIR/android/$dumpFileName")
    val projectAndroidApiFile = layout.projectDirectory.file("$API_DIR/android/$dumpFileName")
    val apiEnabled = when (extension) {
        null -> !ctx.build.rootDisablesBcv
        else -> projectName !in extension.ignoredProjects && !extension.validationDisabled
    }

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
    runApiChecksAfterDumps()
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
