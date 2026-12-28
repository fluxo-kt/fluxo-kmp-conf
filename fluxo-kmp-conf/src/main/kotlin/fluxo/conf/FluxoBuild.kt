package fluxo.conf

import allKmpTargetsEnabled
import areComposeMetricsEnabled
import disableTests
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.container.impl.getSetOfRequestedKmpTargets
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.feat.MergedReportSources
import fluxo.conf.feat.PinnedDependencies
import fluxo.conf.impl.CPUs
import fluxo.conf.impl.TOTAL_OS_MEMORY
import fluxo.conf.impl.XMX
import fluxo.conf.impl.android.AgpVersion
import fluxo.conf.impl.kotlin.DeprecatedKotlinVersions
import fluxo.conf.impl.kotlin.JRE_VERSION_STRING
import fluxo.conf.impl.kotlin.kotlinPluginVersion
import fluxo.conf.impl.tryAsBoolean
import fluxo.log.FluxoProblem
import fluxo.log.SHOW_DEBUG_LOGS
import fluxo.log.i
import fluxo.log.reportProblem
import fluxo.log.v
import fluxo.shrink.BUNDLED_PROGUARD_VERSION
import fluxo.shrink.BUNDLED_R8_VERSION
import fluxo.util.readableByteSize
import fluxo.vc.FluxoVersionCatalog
import getValue
import isCI
import isDesugaringEnabled
import isFluxoExplain
import isFluxoVerbose
import isMaxDebugEnabled
import isRelease
import isShrinkerDisabled
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import org.gradle.api.Project
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.configuration.BuildFeatures
import org.gradle.api.flow.FlowProviders
import org.gradle.api.flow.FlowScope
import org.gradle.api.plugins.JavaPlugin.TEST_TASK_NAME
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME
import scmTag
import useKotlinDebug

/**
 * What the modules of one build share, created once when the plugin is applied to the root.
 *
 * Two kinds of members live here, and no others:
 * - facts read once from the root (flags, requested targets, tool versions), which never change;
 * - registries modules add plain data to (task paths, folders, finished configurations), which
 *   the root's tasks and other modules read later.
 *
 * Never add a task, a [Project] or another live object here: Gradle configures modules in parallel
 * under Isolated Projects, and an object reached through this class bypasses Gradle's own check
 * for that, so the race would stay silent. The one exception is [configurations], read only once
 * its project is finished. The registries are concurrent for the same reason.
 *
 * @see FluxoKmpConfContext one per module, the way module code reaches this
 */
internal abstract class FluxoBuild
@Inject constructor(rootProject: Project) {
    /** Keys already reported; this object lives for one build, a static for the whole daemon. */
    private val reportedInBuild: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** `true` only the first time [key] is seen in this build: for warnings due once per build. */
    fun firstInBuild(key: String): Boolean = reportedInBuild.add(key)

    private val publishedCoordinates = ConcurrentHashMap<String, String>()

    /**
     * Records that [projectPath] publishes `group:artifactId` [coordinates]; returns the path of
     * another project that already claimed them in this build, or `null`.
     */
    fun claimPublishedCoordinates(coordinates: String, projectPath: String): String? =
        publishedCoordinates.putIfAbsent(coordinates, projectPath)?.takeIf { it != projectPath }

    /**
     * Each project's `fluxoConfiguration` by project path, how a module reaches the settings it
     * inherits. Gradle finishes a parent, its `afterEvaluate` included, before it starts a
     * child, also under Isolated Projects, so a child reads a finished configuration.
     */
    val configurations = ConcurrentHashMap<String, FluxoConfigurationExtensionImpl>()

    val lintReports = MergedReportSources()
    val detektReports = MergedReportSources()

    /** Paths of every `dependencyGuard*` task, for the order Spotless needs after them. */
    val dependencyGuardTasks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether the root applies BCV, which then configures every module itself. */
    @Volatile
    var rootAppliesBcv: Boolean = false

    /** Whether the root's `apiValidation { validationDisabled = true }` turns BCV off. */
    @Volatile
    var rootDisablesBcv: Boolean = false

    /** Versions the catalog's `pinned` bundles force in every module ([PinnedDependencies]). */
    @Volatile
    var pinnedDependencies: PinnedDependencies = emptyMap()

    /** The root build script's own repositories: where the consumer's mirror of plugins is. */
    val pluginRepositories: List<URI> = rootProject.buildscript.repositories
        .withType(MavenArtifactRepository::class.java).map { it.url }

    @get:Inject
    internal abstract val flowScope: FlowScope

    @get:Inject
    internal abstract val flowProviders: FlowProviders

    @get:Inject
    protected abstract val buildFeatures: BuildFeatures

    /** Only for a clearer error: what FKC sets up is the same with and without the feature. */
    val isIsolatedProjects: Boolean
        get() = buildFeatures.isolatedProjects.active.get()

    internal val buildEndReport = BuildEndReport(
        flowScope,
        flowProviders,
        rootProject.providers,
        explain = rootProject.isFluxoExplain().get(),
    )


    /** One view for every module: a catalog belongs to the build, not to a project. */
    val libs = FluxoVersionCatalog(rootProject)

    val kotlinPluginVersion: KotlinVersion = rootProject.logger.kotlinPluginVersion()

    internal val deprecatedKotlinVersions =
        DeprecatedKotlinVersions(buildEndReport, kotlinPluginVersion)

    val testsDisabled: Boolean


    /**
     * Whether the project is part of a composite build.
     *
     * `true` when the project has "included" builds.
     */
    private val isInCompositeBuild: Boolean

    /**
     * Whether the project is a child of a composite build and has no startup tasks.
     *
     * `true` when the project has a parent build.
     */
    val isIncludedBuild: Boolean

    val isCI: Boolean = rootProject.isCI().get()
    val isRelease: Boolean = rootProject.isRelease().get()
    val isMaxDebug: Boolean = rootProject.isMaxDebugEnabled().get()
    val isDesugaringEnabled: Boolean = rootProject.isDesugaringEnabled().get()
    val useKotlinDebug: Boolean = rootProject.useKotlinDebug().get()
    val composeMetricsEnabled: Boolean = rootProject.areComposeMetricsEnabled().get()

    private val kmpTargets: Set<KmpTargetCode> = rootProject.getSetOfRequestedKmpTargets(isCI)
    val allTargetsEnabled: Boolean = rootProject.allKmpTargetsEnabled() || kmpTargets.isEmpty()
    fun isTargetEnabled(code: KmpTargetCode): Boolean = allTargetsEnabled || code in kmpTargets


    val startTaskNames: Set<String>

    init {
        val project = rootProject
        val gradle = project.gradle
        val logger = project.logger

        // FIXME: Detekt and use here if CI (GitHub) debug logs are enabled.
        val isVerbose = isMaxDebug || logger.isInfoEnabled || project.isFluxoVerbose().get()
        // Assigned on every build, never only raised: the flag is a static in a class the
        // daemon reuses across builds, so one verbose build would leave every later one verbose.
        SHOW_DEBUG_LOGS = isVerbose

        // Machine figures and bundled shrinkers go to info; the banner follows once the modes
        // it lists are known.
        logger.i(
            buildString {
                append("$CPUs CPUs,  ${readableByteSize(XMX)} XMX")
                val ram = TOTAL_OS_MEMORY
                if (ram > 0) {
                    append(" from ${readableByteSize(ram)} RAM")
                }
                BUNDLED_R8_VERSION?.let { r8 -> append(", Bundled R8 $r8") }
                BUNDLED_PROGUARD_VERSION?.let { pg -> append(", Bundled ProGuard $pg") }
            },
        )

        val start = gradle.startParameter
        startTaskNames = start.taskNames.let { taskNames ->
            LinkedHashSet<String>(taskNames.size).apply {
                for (name in taskNames) {
                    if (name.isNotEmpty() && name[0] != '-') {
                        add(name.substringAfterLast(':'))
                    }
                }
            }
        }

        val includedBuilds = gradle.includedBuilds.size
        val includedBuilds2 = start.includedBuilds.size
        isInCompositeBuild = includedBuilds > 0 || includedBuilds2 > 0
        val compositeMsg =
            "$includedBuilds gradle.includedBuilds, $includedBuilds2 start.includedBuilds"

        if (isInCompositeBuild) {
            logger.i("COMPOSITE BUILD USED! ($compositeMsg)")
        } else if (isVerbose) {
            logger.i("NOT in a COMPOSITE build! ($compositeMsg)")
        }

        // Detect when the project is a child of a composite build
        // and has no startup tasks.
        // https://github.com/JetBrains/intellij-community/blob/ccb1ede/plugins/kotlin/gradle/gradle-tooling/impl/src/org/jetbrains/kotlin/idea/gradleTooling/PrepareKotlinIdeaImportTaskModelBuilder.kt#L84
        isIncludedBuild = when (val parent = gradle.parent) {
            null -> false

            else -> {
                val noTasks = startTaskNames.isEmpty()
                if (noTasks) logger.i("INCLUDED BUILD!")

                val pDir = parent.startParameter.run { projectDir ?: currentDir }
                val dir = pDir.run {
                    val relDir = relativeTo(start.projectDir ?: project.projectDir)
                    if (relDir.path.startsWith("..")) pDir else relDir
                }
                logger.i("Parent Gradle build: $dir")

                noTasks
            }
        }

        if (start.isDryRun) logger.i("DryRun mode is enabled!")
        if (start.isContinueOnFailure) logger.i("ContinueOnFailure mode is enabled!")
        if (composeMetricsEnabled) logger.i("COMPOSE_METRICS are enabled!")

        // Disable all tests if:
        //  - `DISABLE_TESTS` is enabled;
        //  - `check` or `test` tasks are excluded from the build;
        //  - is included build with no tasks (so it's a child of a composite build);
        val testsDisabledReason = when {
            isIncludedBuild -> "INCLUDED BUILD"

            project.disableTests().get() -> "DISABLE_TESTS flag"

            start.excludedTaskNames.let { CHECK_TASK_NAME in it || TEST_TASK_NAME in it } -> {
                "EXCLUDED_TASKS${start.excludedTaskNames}"
            }

            else -> null
        }
        testsDisabled = testsDisabledReason != null

        // The one lifecycle line per build: the toolchain FKC adapts to and the modes that
        // change what it sets up.
        logger.lifecycle(environmentBanner(project, testsDisabledReason))

        if (testsDisabled) {
            val name = startTaskNames.firstOrNull { CHECK_TASK_NAME in it || TEST_TASK_NAME in it }
            if (name != null) {
                project.reportProblem(
                    FluxoProblem.TESTS_OFF,
                    "`$name` runs no tests: FluxoKMPConf turns them off because of " +
                        "$testsDisabledReason.",
                    fix = "Unset DISABLE_TESTS, and don't exclude `check` or `test`, to run them.",
                )
            }
        }

        logger.v("Cleaned start task names: $startTaskNames")

        val isInIde = start.systemPropertiesArgs["idea.active"].tryAsBoolean()
        logger.v("isInIde: $isInIde")
    }

    private fun environmentBanner(project: Project, testsOffReason: String?): String = buildString {
        append("FluxoKMPConf: Gradle ${project.gradle.gradleVersion}, JDK $JRE_VERSION_STRING, ")
        append("Kotlin $kotlinPluginVersion")
        AgpVersion.current(project)?.let { append(", AGP $it") }
        composePluginVersion(project)?.let { append(", Compose $it") }
        if (isCI) append(", CI")
        if (isRelease) append(", RELEASE")
        if (!allTargetsEnabled) append(", KMP_TARGETS=${kmpTargets.joinToString(",")}")
        when {
            isMaxDebug -> append(", MAX_DEBUG")
            project.isFluxoVerbose().get() -> append(", FLUXO_VERBOSE")
        }
        if (useKotlinDebug) append(", USE_KOTLIN_DEBUG")
        if (isDesugaringEnabled) append(", DESUGARING")
        if (project.isShrinkerDisabled().get()) append(", DISABLE_R8")
        testsOffReason?.let { append(", tests off ($it)") }
    }

    private var scmTag: String? = null

    /** The commit or tag being built. Runs git, so it is read by the first module that asks. */
    @Synchronized
    fun scmTag(project: Project): String =
        scmTag ?: project.scmTag(allowBranch = false).get().also { scmTag = it }
}

/**
 * Compose Multiplatform's plugin version when it is on the root build classpath. Read by name: the
 * plugin is optional, and its version is a `const` that a typed read would inline at our compile.
 */
private fun composePluginVersion(project: Project): String? = try {
    val cl = project.buildscript.classLoader
    Class.forName("org.jetbrains.compose.ComposeBuildConfig", false, cl)
        .getField("composeVersion").get(null) as? String
} catch (_: ReflectiveOperationException) {
    null
} catch (_: LinkageError) {
    null
}
