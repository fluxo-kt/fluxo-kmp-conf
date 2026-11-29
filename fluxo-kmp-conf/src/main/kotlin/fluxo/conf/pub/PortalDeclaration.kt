package fluxo.conf.pub

import org.gradle.api.Project

/*
 * Pure: no Gradle task or KGP types, so unit tests load it (see PluginPortalMetadata.kt for why
 * the check exists).
 */

internal data class PortalDeclaration(
    val name: String,
    val id: String?,
    val displayName: String?,
    val description: String?,
    val implementationClass: String?,
    val tags: Collection<String>,
)

/**
 * Every reason the Portal would reject this metadata, in the consumer's words. No declared plugin
 * means nothing goes to the Portal (a module publishing only to Maven), so nothing to report.
 */
internal fun pluginPortalProblems(
    declarations: List<PortalDeclaration>,
    website: String?,
    vcsUrl: String?,
    version: String,
): List<String> {
    if (declarations.isEmpty()) return emptyList()
    return buildList {
        val unset = "is not set (`githubProject` sets it)"
        if (website.isNullOrBlank()) add("gradlePlugin.website $unset")
        if (vcsUrl.isNullOrBlank()) add("gradlePlugin.vcsUrl $unset")
        val noVersion = version.isBlank() || version == Project.DEFAULT_VERSION
        if (noVersion) add("the project has no version")
        for (d in declarations) {
            val p = "plugin '${d.name}'"
            // Gradle 9.4+ pre-fills an id with the declaration name, which has no namespace.
            if (d.id.isNullOrBlank() || '.' !in d.id) {
                add("$p: id '${d.id}' needs a namespace (a dot)")
            }
            if (d.displayName.isNullOrBlank()) add("$p: displayName is not set")
            if (d.description.isNullOrBlank()) add("$p: description is not set")
            if (d.implementationClass.isNullOrBlank()) add("$p: implementationClass is not set")
            if (d.tags.isEmpty()) add("$p: tags are empty")
        }
    }
}
