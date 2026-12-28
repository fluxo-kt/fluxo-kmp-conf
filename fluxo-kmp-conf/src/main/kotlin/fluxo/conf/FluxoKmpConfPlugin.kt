package fluxo.conf

import fluxo.annotation.AllowedGradleApi
import fluxo.artifact.proc.setupArtifactsProcessing
import fluxo.conf.data.BuildConstants.DEPS_ANALYSIS_PLUGIN_VERSION
import fluxo.conf.data.BuildConstants.FLUXO_BCV_JS_PLUGIN_VERSION
import fluxo.conf.data.BuildConstants.GRADLE_PLUGIN_PUBLISH_PLUGIN_VERSION
import fluxo.conf.data.BuildConstants.KSP_PLUGIN_VERSION
import fluxo.conf.data.BuildConstants.PLUGIN_ID
import fluxo.conf.data.BuildConstants.PLUGIN_VERSION
import fluxo.conf.deps.FluxoCache
import fluxo.conf.dsl.FluxoConfigurationExtension
import fluxo.conf.dsl.container.Container
import fluxo.conf.dsl.fluxoConfiguration
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.ConfigureContainers
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.feat.pinDependencies
import fluxo.conf.feat.prepareBuildConfigKmpPlugin
import fluxo.conf.feat.prepareBuildScanPlugin
import fluxo.conf.feat.prepareDependencyAnalysisPlugin
import fluxo.conf.feat.prepareDependencyAnalysisTasks
import fluxo.conf.feat.prepareDependencyGuardPlugin
import fluxo.conf.feat.prepareDependencyPinningBundle
import fluxo.conf.feat.prepareDependencyUpdatesPlugin
import fluxo.conf.feat.prepareKotlinSetupDiagnosticTasks
import fluxo.conf.feat.prepareModuleDependencyGraphPlugin
import fluxo.conf.feat.prepareTaskInfoPlugin
import fluxo.conf.feat.prepareTaskTreePlugin
import fluxo.conf.feat.recordRootBinaryCompatibilityValidator
import fluxo.conf.feat.registerKoverLogForAggregatedKover
import fluxo.conf.feat.requireStrictVerificationOnCi
import fluxo.conf.feat.resolveCrossHostToolchainsWhenWritingMetadata
import fluxo.conf.feat.setupBinaryCompatibilityValidator
import fluxo.conf.feat.setupGeneratedBuildConfig
import fluxo.conf.feat.setupGradleDoctorPlugin
import fluxo.conf.feat.setupMergedTestReport
import fluxo.conf.feat.setupSpotless
import fluxo.conf.feat.setupTestsReport
import fluxo.conf.feat.setupVerificationRoot
import fluxo.conf.feat.warnIfCodeCompletionFlagSet
import fluxo.conf.impl.configureExtension
import fluxo.conf.impl.isRootProject
import fluxo.conf.impl.kotlin.KOTLIN_EXT
import fluxo.conf.impl.kotlin.configureKotlinJvm
import fluxo.conf.impl.kotlin.configureKotlinMultiplatform
import fluxo.conf.impl.kotlin.setupKmpYarnPlugin
import fluxo.conf.pub.setupPublication
import fluxo.settings.SETTINGS_PLUGIN_MARKER
import fluxo.settings.SETTINGS_PLUGIN_SERVICE
import fluxo.settings.addFluxoTools
import fluxo.settings.fluxoTools
import fluxo.settings.resolvableFluxoTools
import isShrinkerDisabled
import java.net.URI
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.language.base.plugins.LifecycleBasePlugin

public class FluxoKmpConfPlugin : Plugin<Project> {

    /**
     * Consumers apply the plugin to the root; every module then gets it too, and each instance
     * sets up only the project it is applied to. That is the whole of Isolated Projects support:
     * no code here may reach into another project ([FluxoBuild] carries what they share).
     */
    override fun apply(target: Project) {
        val isRoot = target.isRootProject
        if (isRoot) {
            checkKotlinPlugin(target)
            // Make sure there's a `clean`, and a `check` tasks in the root project.
            checkGradleLifecycleBase(target)
        }

        val ctx = FluxoKmpConfContext.createFor(target)
        createExtension(ctx)
        ctx.prepareBuildConfigKmpPlugin()
        FluxoCache.bindToProjectLifecycle(ctx)
        if (isRoot) setUpRoot(ctx)
        ctx.pinDependencies()
        if (!ctx.testsDisabled) {
            ctx.prepareDependencyUpdatesPlugin()
            ctx.prepareDependencyGuardPlugin()
            ctx.prepareDependencyAnalysisTasks()
            ctx.prepareKotlinSetupDiagnosticTasks()
            ctx.setupTestsReport()
        }

        if (isRoot) applyToModulesWithoutSettingsPlugin(ctx)
    }

    private fun createExtension(ctx: FluxoKmpConfContext) {
        val configureContainers: ConfigureContainers = ::configureContainers
        val conf = ctx.project.extensions.create(
            FluxoConfigurationExtension::class.java,
            FluxoConfigurationExtension.NAME,
            FluxoConfigurationExtensionImpl::class.java,
            ctx,
            configureContainers,
        ) as FluxoConfigurationExtensionImpl
        ctx.build.configurations[ctx.project.path] = conf
    }

    /** What only the root has: build-wide checks, and tasks over all modules. */
    private fun setUpRoot(ctx: FluxoKmpConfContext) {
        val root = ctx.project
        root.setupKmpYarnPlugin(ctx)
        ctx.requireStrictVerificationOnCi()
        root.resolveCrossHostToolchainsWhenWritingMetadata(ctx)
        ctx.prepareDependencyPinningBundle()
        ctx.recordRootBinaryCompatibilityValidator()
        ctx.prepareBuildScanPlugin()
        if (ctx.testsDisabled) return

        // FIXME: Prepare lazy APIs to avoid afterEvaluate in such cases.
        root.afterEvaluate {
            val conf = fluxoConfiguration ?: return@afterEvaluate
            if (conf.enableGradleDoctor) {
                ctx.setupGradleDoctorPlugin()
            }
            if (conf.setupVerification && conf.enableSpotless) {
                setupSpotless(ctx)
            }
        }
        ctx.warnIfCodeCompletionFlagSet()
        ctx.prepareDependencyAnalysisPlugin()
        ctx.prepareTaskTreePlugin()
        ctx.prepareTaskInfoPlugin()
        ctx.prepareModuleDependencyGraphPlugin()
        ctx.setupMergedTestReport()
        root.registerKoverLogForAggregatedKover()
        ctx.setupVerificationRoot()
    }

    /**
     * The settings plugin applies this one to each module as Gradle starts it, which works with
     * Isolated Projects. Without the settings line only the root can do it, by reaching into its
     * modules: Isolated Projects refuse that, and Gradle offers a root nothing in its place.
     */
    @AllowedGradleApi("The route for builds without the settings line; Isolated Projects stop here")
    private fun applyToModulesWithoutSettingsPlugin(ctx: FluxoKmpConfContext) {
        val root = ctx.project
        val services = root.gradle.sharedServices.registrations
        if (services.findByName(SETTINGS_PLUGIN_SERVICE) != null || root.subprojects.isEmpty()) {
            return
        }
        if (ctx.build.isIsolatedProjects) {
            throw GradleException(
                "Isolated Projects need the FluxoKMPConf settings plugin, because a root project " +
                    "may not configure its modules. Add to `plugins {}` in settings.gradle.kts:\n" +
                    "  id(\"$PLUGIN_ID.settings\") version \"$PLUGIN_VERSION\"",
            )
        }
        addToolsWithoutSettingsPlugin(root)
        root.subprojects { pluginManager.apply(FluxoKmpConfPlugin::class.java) }
    }

    /**
     *
     * @see FluxoConfigurationExtensionImpl.configureAs
     * @see ConfigureContainers
     */
    private fun configureContainers(
        conf: FluxoConfigurationExtensionImpl,
        containers: Collection<Container>,
    ) {
        val containerArray = containers.toTypedArray()
        val configured = when (conf.mode) {
            ConfigurationType.KOTLIN_MULTIPLATFORM ->
                configureKotlinMultiplatform(conf, containerArray)

            else ->
                configureKotlinJvm(conf, containerArray)
        }
        if (!configured) {
            return
        }

        conf.setupGeneratedBuildConfig()

        // Public API validation
        if (conf.enableApiValidation && !conf.isApplication) {
            setupBinaryCompatibilityValidator(conf)
        }

        // Gradle project atifacts publication
        setupPublication(conf)

        // Artifacts processing: minification/shrinking, shadowing, etc.
        val project = conf.project
        if (!project.isShrinkerDisabled().get()) {
            setupArtifactsProcessing(conf)
        }

        // Generic custom lazy configuration
        conf.onConfiguration?.let { action ->
            project.configureExtension(KOTLIN_EXT, action = action)
        }
    }

    /**
     * Without the FKC settings line, does what the settings plugin does ([addFluxoTools]) for
     * subprojects: the root project is already being evaluated, so a tool it needs itself gets
     * the line to add instead. Dependency analysis is applied to the root only, so it is left out.
     *
     * Reads the parent project's class loader, a cross-project access Isolated Projects forbid;
     * the settings plugin is the route that works with them. The marker is what a settings
     * plugin older than this one leaves: it adds the tools but doesn't apply this plugin.
     */
    @AllowedGradleApi("Used only without the settings plugin, which Isolated Projects need")
    private fun addToolsWithoutSettingsPlugin(root: Project) {
        val gradle = root.gradle
        if (gradle.extensions.extraProperties.has(SETTINGS_PLUGIN_MARKER)) return
        val allTools = fluxoTools(
            ksp = KSP_PLUGIN_VERSION,
            pluginPublish = GRADLE_PLUGIN_PUBLISH_PLUGIN_VERSION,
            dependencyAnalysis = DEPS_ANALYSIS_PLUGIN_VERSION,
            bcvJs = FLUXO_BCV_JS_PLUGIN_VERSION,
        ).filter { it.tasks.isEmpty() }
        // Plugin repositories aren't visible from a project; the root build-script ones are
        // the consumer's closest choice, the Portal is Gradle's default for plugins.
        val repositories = root.buildscript.repositories
            .withType(MavenArtifactRepository::class.java).map { it.url } +
            URI("https://plugins.gradle.org/m2")
        val tools = gradle.resolvableFluxoTools(
            allTools,
            repositories,
            probe = root.buildscript,
            rootDir = root.rootDir,
        )
        if (tools.isEmpty()) return
        gradle.beforeProject {
            val parentLoader = parentBuildClassLoader()
            if (parentLoader != null) {
                addFluxoTools(tools, repositories) { id ->
                    parentLoader.getResource("META-INF/gradle-plugins/$id.properties") != null
                }
            }
        }
    }

    @AllowedGradleApi("Used only without the settings plugin, which Isolated Projects need")
    private fun Project.parentBuildClassLoader(): ClassLoader? = parent?.buildscript?.classLoader

    /**
     * Make sure there's a `clean`, and a `check` tasks in a root project.
     *
     * @see org.gradle.api.plugins.BasePlugin ('base')
     * @see org.gradle.language.base.plugins.LifecycleBasePlugin
     * @see org.gradle.api.plugins.JavaPlugin
     * @see org.gradle.api.plugins.JavaBasePlugin
     * @see org.gradle.api.plugins.JavaPlatformPlugin
     * @see org.gradle.api.plugins.JavaLibraryPlugin
     * @see org.gradle.api.plugins.JavaTestFixturesPlugin
     * @see org.gradle.api.plugins.JvmEcosystemPlugin
     * @see org.gradle.api.plugins.JvmTestSuitePlugin
     * @see org.gradle.api.plugins.JvmToolchainManagementPlugin
     * @see org.gradle.api.plugins.JvmToolchainsPlugin
     * @see org.gradle.api.plugins.catalog.VersionCatalogPlugin
     * @see org.gradle.api.plugins.ReportingBasePlugin
     * @see org.gradle.api.plugins.ProjectReportsPlugin
     * @see org.gradle.api.plugins.TestReportAggregationPlugin
     * @see org.gradle.api.plugins.HelpTasksPlugin
     */
    @Suppress("UnstableApiUsage")
    private fun checkGradleLifecycleBase(target: Project) {
        // https://docs.gradle.org/current/userguide/base_plugin.html
        // https://github.com/gradle/gradle/tree/a300b86/platforms/documentation/docs/src/docs/userguide/core-plugins

        target.pluginManager.apply(LifecycleBasePlugin::class.java)
    }

    /**
     * Make sure there is a Kotlin plugin in the classpath.
     *
     * @see org.jetbrains.kotlin.gradle.plugin.mpp.KotlinMultiplatformPlugin
     * @see org.jetbrains.kotlin.gradle.plugin.AbstractKotlinPlugin
     */
    private fun checkKotlinPlugin(target: Project) {
        val kotlinVersionClass = "org.jetbrains.kotlin.gradle.dsl.KotlinVersion"
        val classLoaders = listOf(target.buildscript.classLoader, javaClass.classLoader)
            .distinct()
        val missingKotlin = classLoaders.none { classLoader ->
            classLoader.hasClass(kotlinVersionClass)
        }
        if (missingKotlin) {
            // TODO: Support version catalog declarations if available
            val msg = """
                Kotlin plugin not found in classpath.
                Please apply any Kotlin plugin before applying the "$PLUGIN_ID" plugin.
                Example:
                ```
                plugins {
                    id("org.jetbrains.kotlin.multiplatform") apply false
                    id("$PLUGIN_ID")
                }
                ```
            """.trimIndent()
            throw GradleException(msg)
        }
    }
}

private fun ClassLoader.hasClass(className: String): Boolean = try {
    Class.forName(className, false, this)
    true
} catch (_: ClassNotFoundException) {
    false
} catch (_: NoClassDefFoundError) {
    false
}
