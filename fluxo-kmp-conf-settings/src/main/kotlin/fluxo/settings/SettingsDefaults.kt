package fluxo.settings

import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.initialization.Settings

/**
 * Settings every fluxo build otherwise writes by hand, each applied only where the consumer
 * declared nothing, so a declared choice always wins.
 *
 * - Plugin repositories: the settings plugin itself resolves through `pluginManagement {}`, so
 *   that block stays the consumer's; it is evaluated before this plugin applies, and only an
 *   empty list is filled. The Portal is added explicitly because a non-empty list drops
 *   Gradle's implicit one.
 * - Dependency repositories: Maven Central plus Google filtered to its own groups (fewer 404
 *   lookups, and a hijacked group name on Google cannot shadow a Central artifact). The
 *   settings body declaring them runs after this plugin applies, hence `settingsEvaluated`.
 *   `FAIL_ON_PROJECT_REPOS` is not defaulted: KGP adds project repositories for its Node.js
 *   and Yarn downloads, which that mode rejects.
 * - Type-safe project accessors (`projects.foo`), used by most fluxo builds; off with
 *   `fluxo.typesafeProjectAccessors=false`.
 */
internal fun Settings.applyFluxoSettingsDefaults() {
    if (pluginManagement.repositories.isEmpty()) {
        pluginManagement.repositories.apply {
            filteredGoogle()
            gradlePluginPortal()
        }
    }
    gradle.settingsEvaluated {
        val repositories = dependencyResolutionManagement.repositories
        if (repositories.isEmpty()) {
            repositories.mavenCentral()
            repositories.filteredGoogle()
        }
    }
    val accessors = providers.gradleProperty("fluxo.typesafeProjectAccessors").orNull
    if (accessors?.toBooleanStrictOrNull() != false) {
        enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")
    }
}

private fun RepositoryHandler.filteredGoogle() = google {
    content {
        includeGroupByRegex("android.*")
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("org\\.chromium.*")
    }
}
