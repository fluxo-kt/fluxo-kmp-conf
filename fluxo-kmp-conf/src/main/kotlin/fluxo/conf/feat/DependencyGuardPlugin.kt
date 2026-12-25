@file:Suppress("MaxLineLength")

package fluxo.conf.feat

import com.android.build.api.variant.AndroidComponentsExtension
import com.diffplug.gradle.spotless.SpotlessTask
import com.dropbox.gradle.plugins.dependencyguard.DependencyGuardPlugin
import com.dropbox.gradle.plugins.dependencyguard.DependencyGuardPluginExtension
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.data.BuildConstants.DEPS_GUARD_PLUGIN_ALIAS
import fluxo.conf.data.BuildConstants.DEPS_GUARD_PLUGIN_ID
import fluxo.conf.data.BuildConstants.DEPS_GUARD_PLUGIN_VERSION
import fluxo.conf.deps.loadAndApplyPluginIfNotApplied
import fluxo.conf.impl.android.ANDROID_APP_PLUGIN_ID
import fluxo.conf.impl.android.ANDROID_LIB_PLUGIN_ID
import fluxo.conf.impl.android.RELEASE
import fluxo.conf.impl.isRootProject
import fluxo.conf.impl.withAnyPlugin
import fluxo.log.d
import java.util.Locale
import java.util.concurrent.Callable
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME

// No opt-out switch yet (e.g. `fluxoConfiguration { depsGuard = false }`).

// Plugin that guards against unintentional dependency changes
// https://github.com/dropbox/dependency-guard/blob/main/CHANGELOG.md#change-log
// https://mvnrepository.com/artifact/com.dropbox.dependency-guard/dependency-guard
internal fun FluxoKmpConfContext.prepareDependencyGuardPlugin() {
    val isCalled = hasStartTaskCalled(DEPS_GUARD_TASK_NAMES)
    if (isCalled) {
        markProjectInSync("$DEPS_GUARD_EXTENSION_NAME is called")
    }

    onProjectInSyncRun(forceIf = isCalled) {
        orderSpotlessAfterDependencyGuard()
        if (project.isRootProject) {
            loadAndApplyPluginIfNotApplied(project)

            // Nothing more is possible for the root project.
            // TODO: Update when resolved (https://github.com/dropbox/dependency-guard/issues/3)
            project.logger.d("Dependency guard the 'classpath' configuration")
            project.dependencyGuard {
                configuration("classpath", COMMON_CONFIGURATION)
            }
            return@onProjectInSyncRun
        }

        // Configure non-root modules automatically
        project.run p@{
            // TODO: Allow to customize projects auto-filtration
            //  (custom list, `modules` switch, `allowedFilter`, callback)

            // Skip test or benchmark modules
            val projectPath = path.lowercase(Locale.US)
            for (marker in TEST_MARKERS) {
                if (marker in projectPath) {
                    return@p
                }
            }

            val project = this
            var isAndroid = false
            project.withAnyPlugin(ANDROID_APP_PLUGIN_ID, ANDROID_LIB_PLUGIN_ID) {
                isAndroid = true
                guardShippedAndroidVariants(project)
            }
            // Deferred to afterEvaluate until configurations are populated (revisit if dropbox
            //  ever supports an empty config set): target-restricted variants (e.g.
            //  `-Dsplit_targets` on a CI runner) can leave *zero* configurations matching
            //  `isShouldBeGuarded`. Applying dropbox with an empty extension fails task
            //  creation ("No configurations provided to Dependency Guard Plugin"), so skip the
            //  apply on those projects instead — guarding an empty graph adds no signal anyway.
            project.afterEvaluate {
                // AGP creates its variant configurations later than this callback, so an Android
                // module always matched nothing here and went unguarded; it is guarded per variant.
                if (isAndroid) return@afterEvaluate
                if (isBenchmarkModule) {
                    logger.d("dependencyGuard skipped on $path: a benchmark module ships nothing")
                    return@afterEvaluate
                }
                val matching = configurations.filter { it.isShouldBeGuarded() }
                if (matching.isEmpty()) {
                    logger.d("dependencyGuard skipped on $path: no matching configurations")
                    return@afterEvaluate
                }
                loadAndApplyPluginIfNotApplied(project = project)

                // Guard all non-test, non-benchmark, non-meta configurations
                // (rules: dependency-guard's `ConfigurationValidators.validatePluginConfiguration`).
                dependencyGuard {
                    // TODO: Allow to customize configurations auto-filtration
                    //  (custom list, `allowedFilter`, callback)
                    matching.forEach { conf ->
                        logger.d("Dependency guard the '${conf.name}' configuration")
                        configuration(conf.name, RELEASE_CONFIGURATION)
                    }
                }
            }
        }
    }
}

/**
 * dependency-guard declares the whole project directory as its output, though it writes only to
 * `dependencies/`, and Spotless reads its sources from the project directory, nested modules
 * included. Gradle fails a build where one task reads another's output without a declared order,
 * so `check` failed whenever a Spotless task really ran. The output can't be narrowed: the task
 * builds its file paths from the same property. Remove this once dependency-guard declares only
 * the files it writes.
 */
private fun FluxoKmpConfContext.orderSpotlessAfterDependencyGuard() {
    val guards = build.dependencyGuardTasks
    project.pluginManager.withPlugin(DEPS_GUARD_PLUGIN_ID) {
        guards += project.absoluteProjectPath(DEPS_GUARD_TASK_NAME)
        guards += project.absoluteProjectPath(DEPS_GUARD_BASELINE_TASK_NAME)
    }
    // This module's own guard and those of the modules nested in it. Read when the task graph is
    // built, as nested modules configure later.
    val ownPrefix = if (project.isRootProject) ":" else "${project.path}:"
    project.tasks.withType(SpotlessTask::class.java).configureEach {
        mustRunAfter(Callable { guards.filter { it.startsWith(ownPrefix) } })
    }
}

/**
 * Guards what an Android module ships to a store: the runtime classpath of each `release`
 * build-type variant, the same store-build rule as `guardReleasePackaging`. Non-debuggable
 * alone is not that rule: a minified QA build type (`initWith(debug)`, signed for testers)
 * resolves libraries' debug variants on purpose, test helpers included, and would fail the
 * release filter for being what it is. A module guards other paths (benchmarks, dev builds) by
 * listing them itself. Compile classpaths add nothing: a compile-side change breaks the compile.
 * `onVariants` runs once AGP has created the variant's configurations, which a project's
 * `afterEvaluate` registered from the root does not wait for. A configuration the module lists
 * itself is kept with its own settings: the guard's container ignores an added duplicate name.
 */
private fun FluxoKmpConfContext.guardShippedAndroidVariants(project: Project) {
    if (project.isBenchmarkModule) return
    val components = project.extensions.findByType(AndroidComponentsExtension::class.java) ?: return
    components.onVariants { variant ->
        if (variant.buildType != RELEASE) return@onVariants
        val name = variant.runtimeConfiguration.name
        loadAndApplyPluginIfNotApplied(project = project)
        project.logger.d("Dependency guard the '$name' configuration")
        project.dependencyGuard { configuration(name, RELEASE_CONFIGURATION) }
    }
}

private fun Configuration.isShouldBeGuarded(): Boolean {
    return isCanBeResolved && name.lowercase(Locale.US).let { confNameL ->
        if (!isClasspathConfig(confNameL)) return@let false
        if (TEST_MARKERS.any { it in confNameL }) return@let false
        "release" in confNameL || NON_GUARD_MARKERS.none { it in confNameL }
    }
}

/** @see com.dropbox.gradle.plugins.dependencyguard.internal.ConfigurationValidators.isClasspathConfig */
private fun isClasspathConfig(configName: String): Boolean =
    configName.endsWith("compileclasspath") || configName.endsWith("runtimeclasspath")

private fun FluxoKmpConfContext.loadAndApplyPluginIfNotApplied(project: Project) =
    loadAndApplyPluginIfNotApplied(
        id = DEPS_GUARD_PLUGIN_ID,
        className = DEPS_GUARD_CLASS_NAME,
        version = DEPS_GUARD_PLUGIN_VERSION,
        catalogPluginId = DEPS_GUARD_PLUGIN_ALIAS,
        project = project,
    )

private fun Project.dependencyGuard(action: Action<in DependencyGuardPluginExtension>) =
    extensions.configure(DEPS_GUARD_EXTENSION_NAME, action)

private val TEST_MARKERS = arrayOf("test", "benchmark", "mock", "jmh")
private val NON_GUARD_MARKERS = TEST_MARKERS + arrayOf("metadata", "scriptdef", "compilerplugin")

/** @see DependencyGuardPlugin.DEPENDENCY_GUARD_EXTENSION_NAME */
private const val DEPS_GUARD_EXTENSION_NAME = "dependencyGuard"

/** @see DependencyGuardPlugin.DEPENDENCY_GUARD_TASK_NAME */
private const val DEPS_GUARD_TASK_NAME = "dependencyGuard"

/** @see DependencyGuardPlugin.DEPENDENCY_GUARD_BASELINE_TASK_NAME */
private const val DEPS_GUARD_BASELINE_TASK_NAME = "dependencyGuardBaseline"

private val DEPS_GUARD_TASK_NAMES = arrayOf(
    DEPS_GUARD_TASK_NAME,
    DEPS_GUARD_BASELINE_TASK_NAME,
    CHECK_TASK_NAME,
)

/** @see com.dropbox.gradle.plugins.dependencyguard.DependencyGuardPlugin */
private const val DEPS_GUARD_CLASS_NAME =
    "com.dropbox.gradle.plugins.dependencyguard.DependencyGuardPlugin"
