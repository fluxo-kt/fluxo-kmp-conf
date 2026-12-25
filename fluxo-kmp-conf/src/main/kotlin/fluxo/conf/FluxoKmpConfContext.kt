package fluxo.conf

import fluxo.conf.data.BuildConstants.PLUGIN_ID
import fluxo.conf.deps.GradleProvisioner
import fluxo.conf.deps.Provisioner
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.feat.CollectSarifReportsTask
import fluxo.conf.feat.registerSarifCollector
import fluxo.conf.impl.isRootProject
import fluxo.log.FluxoProblem
import fluxo.log.SHOW_DEBUG_LOGS
import fluxo.log.d
import fluxo.log.i
import fluxo.log.reportProblem
import fluxo.log.v
import fluxo.settings.MAIN_PLUGIN_SERVICE
import getValue
import javax.inject.Inject
import org.gradle.api.DomainObjectSet
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.TaskProvider
import org.gradle.util.GradleVersion

/**
 * One module's view of the build: the module itself, and what it shares with the others.
 *
 * Module code reads and changes only [project]. Everything it needs from the root or from other
 * modules, and everything they need from it, goes through [build].
 *
 * @see FluxoKmpConfPlugin
 */
internal open class FluxoKmpConfContext
@Inject constructor(
    val project: Project,
    val build: FluxoBuild,
) {
    /** `true` only the first time [key] is seen in this build: for warnings due once per build. */
    fun firstInBuild(key: String): Boolean = build.firstInBuild(key)

    internal val provisioner: Provisioner = GradleProvisioner.DedupingProvisioner(
        GradleProvisioner.forProject(project),
    )

    internal val buildEndReport get() = build.buildEndReport
    internal val deprecatedKotlinVersions get() = build.deprecatedKotlinVersions
    val libs get() = build.libs
    val kotlinPluginVersion get() = build.kotlinPluginVersion

    val testsDisabled get() = build.testsDisabled
    val isIncludedBuild get() = build.isIncludedBuild
    val isCI get() = build.isCI
    val isRelease get() = build.isRelease
    val isMaxDebug get() = build.isMaxDebug
    val isDesugaringEnabled get() = build.isDesugaringEnabled
    val useKotlinDebug get() = build.useKotlinDebug
    val composeMetricsEnabled get() = build.composeMetricsEnabled
    val scmTag: String get() = build.scmTag(project)

    val allTargetsEnabled get() = build.allTargetsEnabled
    fun isTargetEnabled(code: KmpTargetCode): Boolean = build.isTargetEnabled(code)

    val startTaskNames: Set<String> get() = build.startTaskNames

    fun hasStartTaskCalled(name: String) = name in startTaskNames

    @JvmName("hasStartTaskCalledVararg")
    fun hasStartTaskCalled(vararg name: String) = hasStartTaskCalled(name)

    fun hasStartTaskCalled(names: Array<out String>) = names.any { it in startTaskNames }


    /**
     * This module's part of the root's merged Lint report, or `null` when verification is off.
     * Registered on first use, so only modules that lint get the task.
     */
    val lintReports: TaskProvider<CollectSarifReportsTask>? by lazy(LazyThreadSafetyMode.NONE) {
        project.registerSarifCollector("collectLintSarif", this, build.lintReports)
    }

    /** The same for the root's merged Detekt report. */
    val detektReports: TaskProvider<CollectSarifReportsTask>? by lazy(LazyThreadSafetyMode.NONE) {
        project.registerSarifCollector("collectDetektSarif", this, build.detektReports)
    }


    // region Project IDE synchronization detection

    private val projectInSyncFlag: DomainObjectSet<String> =
        project.objects.domainObjectSet(String::class.java)

    init {
        if (SHOW_DEBUG_LOGS && project.isRootProject) {
            onProjectInSyncRun {
                val reason = projectInSyncFlag.firstOrNull()
                project.logger.d("onProjectInSyncRun, because $reason")
                if (testsDisabled) {
                    project.logger.i(
                        "Tests are off, so their tasks are not configured for IDE sync",
                    )
                }
            }
        }
        taskGraphBasedProjectSyncDetection()
    }

    internal val isProjectInSyncRun: Boolean
        get() = projectInSyncFlag.isNotEmpty()

    /**
     * Configures the project to apply everything that can be applied.
     * It's a special mode for IDE synchronization and other similar processes.
     *
     * @return `false` if was already done earlier.
     */
    fun markProjectInSync(reason: String): Boolean =
        projectInSyncFlag.let { set ->
            if (set.isEmpty()) set.add(reason) else false
        }

    /**
     * Runs provided `action` if the project is in sync mode now or will be marked for it later.
     *
     * @see markProjectInSync
     * @FIXME Allow to use it from any build scripts
     */
    fun onProjectInSyncRun(
        forceIf: Boolean = false,
        rethrow: Boolean = false,
        action: FluxoKmpConfContext.() -> Unit,
    ) {
        val context = this
        // A failing action is logged and skipped, so one broken optional setup doesn't fail
        // every build; with `rethrow` (the build asked for what the action sets up) it fails it.
        val run = {
            try {
                context.action()
            } catch (e: Throwable) {
                if (rethrow) throw e
                // A warning: the build goes on, and the message names the fix. The trace is
                // only for debugging fluxo itself.
                project.reportProblem(
                    FluxoProblem.SETUP_STEP_SKIPPED,
                    "Setup step skipped: ${e.message ?: e}",
                )
                project.logger.v("Setup step failure", e)
            }
        }
        when {
            forceIf || isProjectInSyncRun -> run()
            else -> projectInSyncFlag.configureEach { run() }
        }
    }

    private fun taskGraphBasedProjectSyncDetection() {
        // TODO: Better integration with `gradle-idea-ext-plugin` or `idea` plugins.
        //  https://github.com/JetBrains/gradle-idea-ext-plugin
        // Gradle 8.11+ limits lazy plugin configuration, so `onProjectInSyncRun` cannot be
        // relied on for IDE-import detection at config time. Mark eagerly. Floor is now
        // Gradle 9.x via the wrapper, so the version gate is unconditional.
        // Keep it unconditional even though `idea.sync.active` and the requested import tasks
        // would allow detecting a sync before configuration: since 0.14.0 every plain build
        // has applied dependency-guard and set up publication, and has registered
        // `dependencyUpdates`, `allDeps`, `resolveDependencies` and the `printKotlin*` tasks.
        // Consumers reach those tasks by name abbreviation and `tasks.named`, and this repo's
        // own `compatibilityTest` depends on the local publication. Gating any of them is a
        // breaking change, and on `checks/kmp` sync work measured no configuration-time cost.
        markProjectInSync(reason = "${GradleVersion.current()}")
    }

    // endregion


    internal companion object {
        /** Creates the context of [target]; for the root, also what the whole build shares. */
        internal fun createFor(target: Project): FluxoKmpConfContext {
            val service = target.gradle.sharedServices
                .registerIfAbsent(MAIN_PLUGIN_SERVICE, FluxoBuildService::class.java) {}
                .get()
            if (target.isRootProject) {
                service.build = target.objects.newInstance(FluxoBuild::class.java, target)
            }
            val build = service.build ?: throw GradleException(
                "Apply the \"$PLUGIN_ID\" plugin to the root project, not only to " +
                    "'${target.path}': the root applies it to every module.",
            )
            val clazz = FluxoKmpConfContext::class.java
            return target.extensions.create(NAME, clazz, target, build)
        }

        /** Whether the root applied the plugin, so any module may get it. */
        internal fun isBuildSetUp(project: Project): Boolean =
            project.gradle.sharedServices.registrations.findByName(MAIN_PLUGIN_SERVICE) != null

        private const val NAME = "fluxoInternalConfigurationContext"

        // https://twitter.com/Sellmair/status/1619308362881187840
        internal const val KOTLIN_IDEA_IMPORT_TASK = "prepareKotlinIdeaImport"
        internal const val KOTLIN_IDEA_BSM_TASK = "prepareKotlinBuildScriptModel"
    }
}

/** Holds the [FluxoBuild] where every module can reach it without reading another project. */
internal abstract class FluxoBuildService : BuildService<BuildServiceParameters.None> {
    @Volatile
    var build: FluxoBuild? = null
}
