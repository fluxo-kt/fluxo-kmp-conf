package fluxo.conf.pub

import fluxo.annotation.AllowedGradleApi
import fluxo.conf.data.BuildConstants
import java.net.URI
import org.gradle.api.Action
import org.gradle.api.DomainObjectCollection
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property

/**
 * Links every Dokka page of a published module to its source on GitHub at the published tag
 * (`<githubProject>/blob/<scmTag>/<path>#L<line>`), so a reader of the API docs lands on the code
 * that shipped, not on the default branch, which moves on after the release. Without a link
 * Dokka shows no "source" button at all.
 *
 * The consumer's own link wins, whatever the order: Dokka uses the FIRST link whose directory
 * contains the file (`SourceLinksTransformer.resolveSources`, dokka-base 2.3.0), and this one
 * covers the whole repository, so it would shadow any link added after it. It is therefore added
 * only to a source set without links, and removed as soon as the consumer adds one.
 *
 * Reflective: Dokka is often applied from the module's build classpath (fluxo loads it there,
 * see `loadAndApplyDokkaIfNotApplied`), whose classes fluxo's class loader can't see. Only
 * Dokka 2 (DGPv2) has this model; any other shape leaves the source sets untouched.
 */
internal fun Project.setupDokkaSourceLinks(githubProject: String?, scmTag: String?) {
    if (githubProject.isNullOrBlank() || scmTag.isNullOrBlank()) return
    val remote = URI("https://github.com/$githubProject/blob/$scmTag")
    val repositoryRoot = isolated.rootProject.projectDirectory
    pluginManager.withPlugin(BuildConstants.DOKKA_PLUGIN_ID) {
        val sourceSets = extensions.findByName(DOKKA_EXTENSION)
            ?.call("getDokkaSourceSets") as? DomainObjectCollection<*>
            ?: return@withPlugin
        sourceSets.configureEach {
            @Suppress("UNCHECKED_CAST")
            val links = call("getSourceLinks") as? DomainObjectCollection<Any>
                ?: return@configureEach
            if (links.isNotEmpty()) return@configureEach
            var own: Any? = null
            call(
                "sourceLink",
                Action<Any> {
                    own = this
                    (call("getLocalDirectory") as DirectoryProperty).set(repositoryRoot)
                    @Suppress("UNCHECKED_CAST")
                    (call("getRemoteUrl") as Property<URI>).set(remote)
                    @Suppress("UNCHECKED_CAST")
                    (call("getRemoteLineSuffix") as Property<String>).set("#L")
                },
            )
            own?.let { links.dropWhenAnotherIsAdded(it) }
        }
    }
}

@AllowedGradleApi("Must see only what the consumer adds later, never the link already there")
private fun DomainObjectCollection<Any>.dropWhenAnotherIsAdded(own: Any) {
    whenObjectAdded { if (this !== own) remove(own) }
}

private const val DOKKA_EXTENSION = "dokka"

/** Matched by parameter types too: `sourceLink` also has a Groovy `Closure` overload. */
private fun Any.call(name: String, vararg args: Any): Any? = javaClass.methods.firstOrNull { m ->
    m.name == name && m.parameterCount == args.size &&
        m.parameterTypes.indices.all { m.parameterTypes[it].isInstance(args[it]) }
}?.invoke(this, *args)
