package fluxo.settings

import java.io.Serializable
import java.math.BigInteger
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.artifacts.component.ModuleComponentSelector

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
 * Raises the modules of the catalog's pinned bundles on the root build-script classpath.
 *
 * Why here: Gradle resolves and loads the root classpath before any project plugin runs, so the
 * main plugin can only warn about an old jar there (`reportUnpinnableRootClasspath`). A settings
 * plugin's `beforeProject` runs earlier, but the catalog extension does not exist yet at that
 * point; `withDependencies` defers the read to the moment the classpath resolves, when the
 * catalog is readable and a constraint still changes the jar the class loader serves (verified
 * on Gradle 9.9: commons-io 2.16.1 without the constraint, 2.18.0 with it).
 *
 * A constraint only raises a version (the highest wins), matching what a minimum means, and it
 * adds no module the classpath does not already hold. But against a dependency declared `strictly`
 * it is a conflict that fails the build, and Gradle adds such ones itself: it pins the classpath of
 * every Kotlin build script to its embedded Kotlin (`org.jetbrains:annotations:{strictly 13.0}`).
 * So each request for an older version is also rewritten to the pin. The rewrite alone is not
 * enough: it leaves out dynamic versions, which it would lower, and requests without a version.
 * Off-switch: no `pinned` bundle, nothing happens.
 */
internal fun Project.pinRootClasspathFromCatalogs() {
    val classpath = buildscript.configurations.findByName("classpath") ?: return
    val constraints = buildscript.dependencies.constraints
    val pins by lazy(LazyThreadSafetyMode.PUBLICATION) { pinnedCatalogVersions() }
    classpath.withDependencies {
        for ((module, version) in pins) {
            classpath.dependencyConstraints.add(constraints.create("$module:$version"))
        }
    }
    classpath.resolutionStrategy.eachDependency {
        val pin = pins[requested.module.toString()] ?: return@eachDependency
        val version = requested.version.orEmpty()
        val isDynamic = '+' in version || version.none(Char::isDigit)
        if (!isDynamic && isOlderVersion(version, than = pin)) {
            useVersion(pin)
            because("raised to the version catalog's `pinned` bundle")
        }
    }
}

/**
 * Version of each module (`group:name`) in the build's `pinned` bundles, once the catalogs are
 * readable. An entry without a version (a BOM supplies it) pins nothing.
 */
private fun Project.pinnedCatalogVersions(): Map<String, String> =
    extensions.findByType(VersionCatalogsExtension::class.java)?.flatMap { catalog ->
        catalog.bundleAliases.filter(::isPinnedBundleAlias)
            .flatMap { catalog.findBundle(it).orElse(null)?.get().orEmpty() }
    }.orEmpty()
        .mapNotNull { dep -> dep.pinnedVersion?.let { dep.module.toString() to it } }
        .toMap()

/**
 * The plain version of a catalog entry. A rich one (`{ strictly = "1.2" }`) prints as
 * `{strictly 1.2}`, which Gradle rejects as a version.
 */
internal val MinimalExternalModuleDependency.pinnedVersion: String?
    get() = versionConstraint
        .run { requiredVersion.ifEmpty { preferredVersion } }
        .ifEmpty { null }

/** A module's version on a classpath, and whether some dependency there asks for it `strictly`. */
internal class VersionInUse(val version: String, val isStrict: Boolean) : Serializable {
    private companion object {
        private const val serialVersionUID = 1L
    }
}

/** What an already resolved classpath holds, by module (`group:name`). */
internal fun Configuration.versionsInUse(): Map<String, VersionInUse> {
    val result = incoming.resolutionResult
    val strict = result.allDependencies.mapNotNullTo(HashSet()) { dependency ->
        (dependency.requested as? ModuleComponentSelector)
            ?.takeIf { it.versionConstraint.strictVersion.isNotEmpty() }
            ?.moduleIdentifier?.toString()
    }
    return result.allComponents.mapNotNull { it.moduleVersion }.associate {
        val module = it.module.toString()
        module to VersionInUse(it.version, isStrict = module in strict)
    }
}

/**
 * The `buildscript {}` block that raises every pinned module [inUse] holds at an older version, or
 * `null` when none is older. A constraint keeps a newer version a plugin may bring later, but fails
 * the build for a module asked for `strictly`; only `force` raises that one.
 */
internal fun raiseToPinsBlock(
    inUse: Map<String, VersionInUse>,
    pins: Map<String, String>,
): String? {
    val (strict, plain) = pins.entries
        .filter { (module, pin) -> inUse[module]?.let { isOlderVersion(it.version, pin) } == true }
        .sortedBy { it.key }
        .partition { inUse.getValue(it.key).isStrict }
    if (strict.isEmpty() && plain.isEmpty()) return null
    fun lines(entries: List<Map.Entry<String, String>>, call: String) =
        entries.joinToString("\n") { (module, pin) ->
            "        $call(\"$module:$pin\") // in use: ${inUse.getValue(module).version}"
        }
    return buildString {
        appendLine("buildscript {")
        if (plain.isNotEmpty()) {
            appendLine("    dependencies { constraints {")
            appendLine(lines(plain, "classpath"))
            appendLine("    } }")
        }
        if (strict.isNotEmpty()) {
            appendLine("    configurations.named(\"classpath\") {")
            appendLine(lines(strict, "resolutionStrategy.force"))
            appendLine("    }")
        }
        append("}")
    }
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
internal fun Project.reportOldPinnedModulesInSettings(inUse: Map<String, VersionInUse>) {
    val block = raiseToPinsBlock(inUse, pinnedCatalogVersions()) ?: return
    logger.warn(
        "w: Pinned versions can't change the settings build classpath: Gradle loads the plugins " +
            "applied in settings.gradle.kts before any pin applies, so these modules run at " +
            "older versions. Add to settings.gradle.kts, before its plugins {} block:\n" + block,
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
