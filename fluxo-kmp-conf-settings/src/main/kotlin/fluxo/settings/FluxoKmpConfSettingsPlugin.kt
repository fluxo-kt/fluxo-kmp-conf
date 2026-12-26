package fluxo.settings

import fluxo.settings.data.BuildConstants
import java.util.concurrent.ConcurrentHashMap
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.initialization.Settings
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

/**
 * The settings part of fluxo-kmp-conf: puts the plugins fluxo applies by id (KSP, fluxo-bcv-js,
 * plugin-publish, dependency analysis) on each project's own build classpath before it is evaluated
 * ([addFluxoTools]); applies the catalog's `pinned` bundles to the root build classpath, which
 * loads before the main plugin can act ([pinRootClasspathFromCatalogs]), and warns where they
 * can't apply ([reportOldPinnedModulesInSettings]); and fills the settings a consumer left
 * undeclared ([applyFluxoSettingsDefaults]). A separate artifact because settings plugins load
 * into the settings class loader, where the main plugin's classes couldn't see the Kotlin plugin.
 *
 * `gradle.lifecycle.beforeProject` is the Isolated-Projects-safe hook, so a project never reads
 * another project's state: each records its own class loader after evaluation, and its children
 * check those records for tools already on a parent's classpath.
 *
 * Which projects get which tools, and why parents get almost none: [addFluxoTools].
 */
public class FluxoKmpConfSettingsPlugin : Plugin<Settings> {
    override fun apply(settings: Settings) {
        val gradle = settings.gradle
        settings.applyFluxoSettingsDefaults()
        // Tells the root plugin not to register its own fallback hook.
        gradle.extensions.extraProperties.set(SETTINGS_PLUGIN_MARKER, BuildConstants.PLUGIN_VERSION)

        // Lifecycle actions are isolated (copied, sharing nothing), so they capture only plain
        // values; the class loaders projects share live in a build service, looked up inside
        // each action (a service provider is not isolatable).
        val allTools = fluxoTools(
            ksp = BuildConstants.KSP_PLUGIN_VERSION,
            pluginPublish = BuildConstants.GRADLE_PLUGIN_PUBLISH_PLUGIN_VERSION,
            dependencyAnalysis = BuildConstants.DEPS_ANALYSIS_PLUGIN_VERSION,
            bcvJs = BuildConstants.FLUXO_BCV_JS_PLUGIN_VERSION,
        )
        // `pluginManagement {}` is evaluated before any settings plugin is applied.
        val repositories = settings.pluginManagement.repositories
            .withType(MavenArtifactRepository::class.java).map { it.url }
        val tools = gradle.resolvableFluxoTools(
            allTools,
            repositories,
            probe = settings.buildscript,
            rootDir = settings.rootDir,
        )
        val settingsClasspath = settings.buildscript.configurations.findByName("classpath")
            ?.versionsInUse().orEmpty()
        gradle.lifecycle.beforeProject {
            val project = this
            if (project.path == ":") project.pinRootClasspathFromCatalogs()
            val state = project.toolState()
            project.addFluxoTools(tools, repositories) { id ->
                state.onAncestorClasspath(project.path, id)
            }
            // Gradle finishes the root before it starts a module, so by now the root has applied
            // the main plugin, or doesn't use it. An older main plugin registers no service: it
            // reaches the modules itself and refuses to be applied to one.
            if (project.path != ":" && project.isMainPluginInBuild()) {
                project.pluginManager.apply(MAIN_PLUGIN_ID)
            }
        }
        gradle.lifecycle.afterProject {
            toolState().loaders[path] = buildscript.classLoader
            if (path == ":") reportOldPinnedModulesInSettings(settingsClasspath)
        }
    }
}

private fun Project.toolState() =
    gradle.sharedServices.registerIfAbsent(SETTINGS_PLUGIN_SERVICE, ToolState::class.java) {}.get()

private fun Project.isMainPluginInBuild() =
    gradle.sharedServices.registrations.findByName(MAIN_PLUGIN_SERVICE) != null

/** Each evaluated project's build class loader, shared by all projects. */
internal abstract class ToolState : BuildService<BuildServiceParameters.None> {
    val loaders = ConcurrentHashMap<String, ClassLoader>()

    /** Ancestors are evaluated first, so their class loaders are recorded by now. */
    fun onAncestorClasspath(path: String, pluginId: String): Boolean {
        val resource = "META-INF/gradle-plugins/$pluginId.properties"
        val ancestors = generateSequence(path) {
            if (it == ":") null else it.substringBeforeLast(':').ifEmpty { ":" }
        }.drop(1)
        return ancestors.any { loaders[it]?.getResource(resource) != null }
    }
}
