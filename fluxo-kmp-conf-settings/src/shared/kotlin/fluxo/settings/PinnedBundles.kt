package fluxo.settings

import java.math.BigInteger
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.initialization.dsl.ScriptHandler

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
        for (dep in pinnedCatalogDependencies()) {
            classpath.dependencyConstraints.add(constraints.create(dep.toString()))
        }
    }
}

/** Every module of the `pinned` bundles in the build's catalogs, once the catalogs are readable. */
private fun Project.pinnedCatalogDependencies(): List<MinimalExternalModuleDependency> =
    extensions.findByType(VersionCatalogsExtension::class.java)?.flatMap { catalog ->
        catalog.bundleAliases.filter(::isPinnedBundleAlias)
            .flatMap { catalog.findBundle(it).orElse(null)?.get().orEmpty() }
    }.orEmpty()

/** Version in use of each module (`group:name`) on this script's already resolved classpath. */
internal fun ScriptHandler.classpathVersionsInUse(): Map<String, String> {
    val classpath = configurations.findByName("classpath") ?: return emptyMap()
    return classpath.incoming.resolutionResult.allComponents
        .mapNotNull { it.moduleVersion }
        .associate { "${it.group}:${it.name}" to it.version }
}

/**
 * Warns about each pinned module that the settings build classpath holds at an older version than
 * its pin, with the lines that fix it.
 *
 * Why only a warning: the plugins a build applies in its settings script are loaded before any
 * plugin, this one included, can add a constraint, so a pinned security minimum never reaches
 * them (Kover's aggregation plugin brings its own FreeMarker there). Gradle reads the settings
 * script's `buildscript {}` block in time, but only the build itself can write one.
 */
internal fun Project.reportOldPinnedModulesInSettings(inUse: Map<String, String>) {
    val lines = pinnedCatalogDependencies().mapNotNull { dep ->
        val pinned = dep.versionConstraint.toString()
        val used = inUse["${dep.module}"]?.takeIf { isOlderVersion(it, pinned) }
        used?.let { "classpath(\"${dep.module}:$pinned\") // in use: $it" }
    }.distinct()
    if (lines.isEmpty()) return
    logger.warn(
        "w: Pinned versions can't change the settings build classpath: Gradle loads the plugins " +
            "applied in settings.gradle.kts before any pin applies, so these modules run at " +
            "older versions. Add to settings.gradle.kts, before its plugins {} block:\n" +
            "buildscript { dependencies { constraints {\n    " +
            lines.joinToString("\n    ") + "\n} } }",
    )
}

/** Compares the numeric parts in order ("1.80.2" < "1.86", "33.4.0-jre" < "33.7.2-jre"). */
internal fun isOlderVersion(version: String, than: String): Boolean {
    val a = version.split(NON_DIGITS).filter { it.isNotEmpty() }.map { it.toBigInteger() }
    val b = than.split(NON_DIGITS).filter { it.isNotEmpty() }.map { it.toBigInteger() }
    for (i in 0 until maxOf(a.size, b.size)) {
        val c = (a.getOrNull(i) ?: BigInteger.ZERO).compareTo(b.getOrNull(i) ?: BigInteger.ZERO)
        if (c != 0) return c < 0
    }
    return false
}

private val NON_DIGITS = Regex("[^0-9]+")

internal const val PINNED_BUNDLE = "pinned"
