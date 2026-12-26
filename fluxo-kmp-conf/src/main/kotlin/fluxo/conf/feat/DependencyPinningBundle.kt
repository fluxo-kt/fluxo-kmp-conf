package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.impl.isRootProject
import fluxo.conf.impl.kotlin.KOTLIN_PLUGIN_VERSION_STRING
import fluxo.conf.impl.logDependency
import fluxo.log.d
import fluxo.log.l
import fluxo.log.v
import fluxo.settings.isPinnedBundleAlias
import fluxo.settings.pinnedVersion
import fluxo.settings.raiseToPinsBlock
import fluxo.settings.versionsInUse
import fluxo.vc.b
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ModuleIdentifier
import org.gradle.api.logging.Logger

/** Pair is (version, reason) */
internal typealias PinnedDependencies = Map<ModuleIdentifier, Pair<String, String>>


/** Reads the pins once, on the root; [pinDependencies] then applies them in each module. */
internal fun FluxoKmpConfContext.prepareDependencyPinningBundle() {
    val libs = libs.gradle ?: return
    val p = project

    val pinnedDeps = HashMap<ModuleIdentifier, Pair<String, String>>()

    // KGP doesn't depend on the `kotlin-compiler-embeddable` dependency
    // starting from Kotlin 2.1.0
    // Other plugins can bring incompatible versions of the compiler.
    // https://kotlinlang.slack.com/archives/C0KLZSCHF/p1729256644747559?thread_ts=1729151089.194689&cid=C0KLZSCHF
    val compilerEmbeddable = object : ModuleIdentifier {
        override fun getGroup() = "org.jetbrains.kotlin"
        override fun getName() = "kotlin-compiler-embeddable"
    }
    val version = KOTLIN_PLUGIN_VERSION_STRING
    pinnedDeps[compilerEmbeddable] = Pair(version, "Pinned to Kotlin plugin version")

    val bundleAliases = libs.bundleAliases
    if (bundleAliases.isNotEmpty()) {
        for (alias in bundleAliases) {
            collectPinnedDependencies(alias, p.logger, pinnedDeps)
        }
    }
    if (pinnedDeps.isEmpty()) {
        p.logger.d("No dependencies pinned by version catalog bundles")
        return
    }

    // Gradle resolves and loads the root build-script classpath before any plugin applies, so a
    // pin registered there now changes no loaded class; it only made later re-resolutions
    // (`buildEnvironment`, dependency-guard's classpath report) show versions that never ran.
    // The settings plugin pins the root classpath before it resolves
    // (`pinRootClasspathFromCatalogs`);
    // without it, the root's mismatches are reported with the fix. Subprojects resolve their
    // build-script classpath after this point, so their pins work.
    reportUnpinnableRootClasspath(pinnedDeps, root = p)
    build.pinnedDependencies = pinnedDeps
}

internal fun FluxoKmpConfContext.pinDependencies() {
    val pinnedDeps = build.pinnedDependencies
    if (pinnedDeps.isEmpty()) return
    if (!project.isRootProject) {
        project.buildscript.configurations.configureEach {
            pinDependencies(pinnedDeps, project, conf = this)
        }
    }
    project.configurations.configureEach {
        pinDependencies(pinnedDeps, project, conf = this)
    }
}

/**
 * One build-end warning with the `buildscript` block that raises every pinned module the root build
 * classpath holds at an OLDER version, before Gradle resolves it. Pins are mostly security
 * minimums, so an older jar is the risk, while a newer jar already in use needs no action.
 * Reads the classpath Gradle already resolved for the root build script, so it costs no resolution.
 */
private fun FluxoKmpConfContext.reportUnpinnableRootClasspath(
    pinnedDeps: PinnedDependencies,
    root: Project,
) {
    val classpath = root.buildscript.configurations.findByName(CLASSPATH) ?: return
    val pins = pinnedDeps.entries.associate { (module, pin) ->
        "${module.group}:${module.name}" to pin.first
    }
    val block = raiseToPinsBlock(classpath.versionsInUse(), pins) ?: return
    buildEndReport.warn {
        "Pinned versions can't change the root build classpath: Gradle loads it before " +
            "any project plugin runs, so these modules run at older versions. Apply the " +
            "settings plugin (id(\"io.github.fluxo-kt.fluxo-kmp-conf.settings\") in " +
            "settings.gradle.kts), which pins it in time, or add to the root " +
            "build.gradle.kts:\n" + block
    }
}

private fun pinDependencies(pinnedDeps: PinnedDependencies, project: Project, conf: Configuration) {
    val path = project.path + "::${conf.name}"
    conf.resolutionStrategy.eachDependency d@{
        val module = requested.module
        val (version, reason) = pinnedDeps[module] ?: return@d
        if (DEBUG_PINS) {
            project.logger.v("Pinning ${requested.module} to $version in $path")
        }
        useVersion(version)
        because(reason)
    }
}


private fun FluxoKmpConfContext.collectPinnedDependencies(
    alias: String,
    logger: Logger,
    pinnedDeps: MutableMap<ModuleIdentifier, Pair<String, String>>,
) {
    if (!isPinnedBundleAlias(alias)) return

    val bundle = libs.b(alias)?.get()
    if (bundle.isNullOrEmpty()) {
        return
    }
    logger.l("Pinning ${bundle.size} dependencies from version catalog bundle '$alias'")

    val reason = "$PIN_REASON from bundle '$alias'"
    for (dep in bundle) {
        // An entry without a version (a BOM supplies it) pins nothing.
        val version = dep.pinnedVersion ?: continue
        logger.logDependency("pinned", dep)
        pinnedDeps[dep.module] = Pair(version, reason)
    }
}

private const val DEBUG_PINS = false

private const val CLASSPATH = "classpath"

private const val PIN_REASON = "Pinned due to security recommendations or other considerations"
