package fluxo.conf.pub

import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME
import org.gradle.language.base.plugins.LifecycleBasePlugin.VERIFICATION_GROUP
import org.gradle.work.DisableCachingByDefault

/**
 * The Plugin Portal rejects a plugin whose declaration lacks an id with a namespace, a display
 * name, a description, an implementation class or tags, or whose `gradlePlugin` lacks `website`
 * or `vcsUrl`, and plugin-publish checks that only inside `publishPlugins`: after the release
 * tag is pushed, when a fix means another tag. This check runs on `check` and before
 * `publishPlugins`, listing every problem at once. Only for modules that publish
 * (`enablePublication`): a build's own convention plugins never reach the Portal.
 */
internal fun Project.setupPluginPortalMetadataCheck(conf: FluxoConfigurationExtensionImpl) {
    val gradlePlugin = gradlePluginExt
    val task = tasks.register(TASK_NAME, CheckPluginPortalMetadataTask::class.java) {
        group = VERIFICATION_GROUP
        description = "Checks the Plugin Portal metadata of every declared plugin."
        // It writes nothing, and Gradle reruns a task without outputs in every build unless told
        // that its inputs alone decide.
        outputs.upToDateWhen { true }
    }
    // Read after the build script, so later declarations count, but never through a provider the
    // task resolves: without the configuration cache that happens while the task runs, where
    // FKC's settings may no longer read the project (an error from Gradle 10).
    afterEvaluate {
        task.configure {
            if (conf.enablePublication != true) return@configure
            problems.set(
                pluginPortalProblems(
                    declarations = gradlePlugin.plugins.map {
                        PortalDeclaration(
                            name = it.name,
                            id = it.id,
                            displayName = it.displayName,
                            description = it.description,
                            implementationClass = it.implementationClass,
                            tags = it.tags.orNull.orEmpty(),
                        )
                    },
                    website = gradlePlugin.website.orNull,
                    vcsUrl = gradlePlugin.vcsUrl.orNull,
                    version = version.toString(),
                ),
            )
        }
    }
    tasks.named(CHECK_TASK_NAME) { dependsOn(task) }
    tasks.named { it == PUBLISH_PLUGINS_TASK_NAME }.configureEach { dependsOn(task) }
}

@DisableCachingByDefault(because = "Compares configuration-time strings only")
internal abstract class CheckPluginPortalMetadataTask : DefaultTask() {
    @get:Input
    abstract val problems: ListProperty<String>

    @TaskAction
    fun check() {
        val found = problems.get()
        if (found.isNotEmpty()) {
            throw GradleException(
                "The Plugin Portal would reject this plugin:\n" +
                    found.joinToString("\n") { "  - $it" },
            )
        }
    }
}

private const val TASK_NAME = "checkPluginPortalMetadata"
internal const val PUBLISH_PLUGINS_TASK_NAME = "publishPlugins"
