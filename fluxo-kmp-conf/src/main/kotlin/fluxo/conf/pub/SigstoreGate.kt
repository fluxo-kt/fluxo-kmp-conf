package fluxo.conf.pub

import fluxo.conf.dsl.FluxoPublicationConfig
import org.gradle.api.Project
import org.gradle.api.artifacts.repositories.UrlArtifactRepository
import org.gradle.api.publish.PublishingExtension

/**
 * Sigstore keyless signing (`dev.sigstore.sign`) needs an OIDC identity: a GitHub Actions token
 * (`id-token: write`), else a sign-in in the browser. The plugin puts a sign task into every
 * publication's publish chain, so without a gate `publishToMavenLocal` stops at a browser prompt
 * and a CI snapshot upload fails "Failed to obtain signing certificate"; consumers each wrote
 * their own gate (a start-task check, an env var). A signature belongs on what ships, so the sign
 * tasks run only when the build uploads a release version ([uploadsRemotely]); local, file
 * repository and snapshot publishes skip them. A release upload without an identity still fails.
 *
 * The decision is a provider: repositories may be declared after `fkcSetup*()`, and the
 * configuration cache stores the provider's value, read once configuration is complete.
 */
internal fun Project.gateSigstoreSigning(
    config: FluxoPublicationConfig,
    startTaskNames: Set<String>,
) = pluginManager.withPlugin(SIGSTORE_PLUGIN_ID) {
    val publishing = extensions.findByType(PublishingExtension::class.java)
    val sign = providers.provider {
        val schemes = publishing?.repositories.orEmpty().associate {
            it.name.lowercase() to (it as? UrlArtifactRepository)?.url?.scheme
        }
        !config.isSnapshot && uploadsRemotely(startTaskNames, schemes)
    }
    tasks.named { it.startsWith(SIGSTORE_TASK_PREFIX) }.configureEach {
        onlyIf("Sigstore signs only release uploads to a remote repository") { sign.get() }
    }
}

/**
 * Whether any requested task uploads to a remote repository. [repositorySchemes] maps each
 * declared publishing repository (lowercase name) to its URL scheme; a `file:` one stays on this
 * machine. Plain `publish` publishes to every declared repository. An undeclared repository counts
 * as remote, so a release is never left unsigned because of a name this can't read.
 */
internal fun uploadsRemotely(
    startTaskNames: Set<String>,
    repositorySchemes: Map<String, String?>,
): Boolean = startTaskNames.any { path ->
    val name = path.substringAfterLast(':')
    // publish<Publication>PublicationTo<Repo>Repository, publishAllPublicationsTo<Repo>Repository
    val repository = name.removeSuffix("Repository").let { base ->
        base.substringAfter("PublicationsTo", base.substringAfter("PublicationTo", ""))
    }
    val toRepository = name.startsWith("publish") && name.endsWith("Repository") &&
        repository.isNotEmpty()
    when {
        name.contains("MavenCentral", ignoreCase = true) -> true
        name == "publishPlugins" -> true
        name == "publish" -> repositorySchemes.values.any { it != "file" }
        toRepository -> repositorySchemes[repository.lowercase()] != "file"
        else -> false
    }
}

private const val SIGSTORE_PLUGIN_ID = "dev.sigstore.sign"
private const val SIGSTORE_TASK_PREFIX = "sigstoreSign"
