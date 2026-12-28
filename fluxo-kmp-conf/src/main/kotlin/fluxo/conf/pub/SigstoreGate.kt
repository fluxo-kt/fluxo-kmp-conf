package fluxo.conf.pub

import fluxo.annotation.AllowedGradleApi
import fluxo.conf.dsl.FluxoPublicationConfig
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.execution.TaskExecutionGraph
import org.gradle.api.provider.Property
import org.gradle.api.publish.maven.tasks.PublishToMavenLocal
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

/**
 * Sigstore keyless signing (`dev.sigstore.sign`) needs an OIDC identity: a GitHub Actions token
 * (`id-token: write`), else a sign-in in the browser. The plugin puts a sign task into every
 * publication's publish chain, so without a gate `publishToMavenLocal` stops at a browser prompt
 * and a CI snapshot upload fails "Failed to obtain signing certificate"; consumers each wrote
 * their own gate (a start-task check, an env var). A signature belongs on what ships, so the sign
 * tasks run for a release version unless this build publishes it only locally; local, `file:`
 * repository and snapshot publishes skip them. A release upload without an identity still fails.
 *
 * Decided from the task graph, never from the requested task names: an abbreviation (`pAPTRR`)
 * or the consumer's own `release` task that depends on a publish task reads as nothing uploading,
 * which would ship an unsigned release silently. The graph is final in `whenReady`; the
 * configuration cache stores the value set there, so a cache hit keeps the decision.
 */
internal fun Project.gateSigstoreSigning(config: FluxoPublicationConfig) =
    pluginManager.withPlugin(SIGSTORE_PLUGIN_ID) {
        val sign = signsThisBuild(config)
        tasks.named { it.startsWith(SIGSTORE_TASK_PREFIX) }.configureEach {
            // Unset only if `whenReady` never ran; signing then is the side that fails loudly.
            onlyIf("Sigstore signs only release uploads off this machine") { sign.getOrElse(true) }
        }
    }

@AllowedGradleApi("Only the final graph shows uploads, and the cache stores the property set here")
private fun Project.signsThisBuild(config: FluxoPublicationConfig): Property<Boolean> {
    val sign = objects.property(Boolean::class.java)
    gradle.taskGraph.whenReady {
        sign.set(!config.isSnapshot && (uploadsRemotely(this) || !publishesLocally(this)))
    }
    return sign
}

/** Only this project's tasks: reading other projects' tasks would block Isolated Projects. */
private fun Project.uploadsRemotely(graph: TaskExecutionGraph): Boolean =
    requested<PublishToMavenRepository>(graph).any { it.repository.url.scheme != "file" } ||
        graph.hasTask(absoluteProjectPath(PUBLISH_PLUGINS_TASK_NAME))

/**
 * A sign task requested with no publish at all (a release re-run that signs a version the
 * repository already has) must sign: skip only when the graph publishes locally instead.
 */
private fun Project.publishesLocally(graph: TaskExecutionGraph): Boolean =
    requested<PublishToMavenLocal>(graph).isNotEmpty() ||
        requested<PublishToMavenRepository>(graph).any { it.repository.url.scheme == "file" }

/**
 * This project's tasks of type [T] that the build runs. Looked up by name: looping over the tasks
 * themselves would create every publish task in every build, even `help`.
 */
internal inline fun <reified T : Task> Project.requested(graph: TaskExecutionGraph): List<T> {
    val ofType = tasks.withType(T::class.java)
    return ofType.names.filter { graph.hasTask(absoluteProjectPath(it)) }
        .map { ofType.named(it).get() }
}

private const val SIGSTORE_PLUGIN_ID = "dev.sigstore.sign"
private const val SIGSTORE_TASK_PREFIX = "sigstoreSign"
