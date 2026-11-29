package fluxo.settings

import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension

/**
 * A version catalog bundle named `pinned` or `pinned.<anything>` holds versions the consumer
 * requires as minimums (mostly security fixes). One filter for both users: the main plugin pins
 * every project's configurations from it, the settings plugin pins the root build classpath.
 */
internal fun isPinnedBundleAlias(alias: String): Boolean {
    if (!alias.startsWith(PINNED_BUNDLE, ignoreCase = true)) return false
    return alias.length == PINNED_BUNDLE.length || alias[PINNED_BUNDLE.length] == '.'
}

/**
 * Adds the catalog's pinned bundles as constraints on the root build-script classpath.
 *
 * Why here: Gradle resolves and loads the root classpath before any project plugin runs, so the
 * main plugin can only warn about an old jar there (`reportUnpinnableRootClasspath`). A settings
 * plugin's `beforeProject` runs earlier, but the catalog extension does not exist yet at that
 * point; `withDependencies` defers the read to the moment the classpath resolves, when the
 * catalog is readable and a constraint still changes the jar the class loader serves (verified
 * on Gradle 9.9: commons-io 2.16.1 without the constraint, 2.18.0 with it).
 *
 * A constraint only raises a version (the highest wins), matching what a minimum means, and it
 * adds no module the classpath does not already hold. Off-switch: no `pinned` bundle, nothing
 * happens.
 */
internal fun Project.pinRootClasspathFromCatalogs() {
    val classpath = buildscript.configurations.findByName("classpath") ?: return
    val constraints = buildscript.dependencies.constraints
    classpath.withDependencies {
        val catalogs = extensions.findByType(VersionCatalogsExtension::class.java)
            ?: return@withDependencies
        for (catalog in catalogs) {
            for (alias in catalog.bundleAliases) {
                if (!isPinnedBundleAlias(alias)) continue
                val bundle = catalog.findBundle(alias).orElse(null)?.get() ?: continue
                for (dep in bundle) {
                    classpath.dependencyConstraints.add(constraints.create(dep.toString()))
                }
            }
        }
    }
}

internal const val PINNED_BUNDLE = "pinned"
