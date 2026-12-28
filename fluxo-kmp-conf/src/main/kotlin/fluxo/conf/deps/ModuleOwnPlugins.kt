package fluxo.conf.deps

import org.gradle.api.Project
import org.gradle.api.internal.project.ProjectStateInternal

/**
 * Runs [action] when it is known which plugins the module applies itself. Use it for a choice that
 * depends on them, or for taking a name one of them registers (BCV and Vanniktech's publishing
 * fail on a task or publication FKC has already created).
 *
 * A root script (`subprojects { fkcSetup*() }`) sets a module up before the module's own
 * `plugins {}` block runs, so there [action] waits for the end of the module's script. Elsewhere it
 * runs at once, as a script may use the result right after its setup call.
 */
internal fun Project.onceOwnPluginsAreApplied(action: Project.() -> Unit) {
    if (areOwnPluginsKnown()) action() else afterEvaluate { action() }
}

/** `false` while the root script sets up a module whose own script has not started yet. */
internal fun Project.areOwnPluginsKnown(): Boolean {
    // Gradle has no public way to ask this.
    val state = state
    return state !is ProjectStateInternal || !state.isUnconfigured
}

/**
 * FKC runs in the root's class loader, so it can't use a plugin only the module declares. Without
 * this message the build shows just the name of a class of that plugin.
 */
internal fun Project.hiddenPluginMessage(id: String, job: String, otherwise: String = "") =
    "FluxoKMPConf can't $job of '$path': only that module has $id on its build " +
        "classpath, where FluxoKMPConf can't see it. ${otherwise}To use it, also add " +
        "`id(\"$id\") version \"<the same version>\" apply false` to the `plugins {}` block " +
        "of the root build script."
