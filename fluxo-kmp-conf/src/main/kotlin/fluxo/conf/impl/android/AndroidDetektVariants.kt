package fluxo.conf.impl.android

import com.android.build.api.variant.AndroidComponentsExtension
import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import fluxo.conf.impl.disableTask
import org.gradle.api.Project

/**
 * Disables Detekt 2's tasks for the Android variants in `noVerificationBuildTypes` /
 * `noVerificationFlavors`, with their unit and device test components.
 *
 * Detekt 2 registers a task for every variant and applies its own `ignoredBuildTypes` /
 * `ignoredFlavors` only to its `detektMain`/`detektTest` aggregates (2.0.0-alpha.6
 * `DetektAndroidCompilations`), so fluxo's `detektAll` and `check`, which take every task, would
 * still compile and analyse each skipped variant. A disabled task also drops out of the baseline
 * merge and the root SARIF verdict. Test components are matched by name: their names extend their
 * variant's (`minimalRelease` → `minimalReleaseUnitTest`), which holds on every supported AGP.
 */
internal fun Project.disableSkippedAndroidDetektVariants(
    ignoredBuildTypes: List<String>,
    ignoredFlavors: List<String>,
) {
    if (ignoredBuildTypes.isEmpty() && ignoredFlavors.isEmpty()) return
    val components = extensions.findByType(AndroidComponentsExtension::class.java) ?: return
    val skipped = mutableListOf<String>()
    components.onVariants { v ->
        if (v.buildType in ignoredBuildTypes || v.flavorName in ignoredFlavors) {
            skipped += v.name.replaceFirstChar { it.uppercase() }
        }
    }
    val reason = "its variant is in noVerificationBuildTypes or noVerificationFlavors"
    // Source-set tasks stay: they are how a skipped variant's own code is still analysed.
    val isSkipped = { taskName: String, prefix: String ->
        val component = taskName.removePrefix(prefix)
        !component.endsWith("SourceSet") && skipped.any { component.startsWith(it) }
    }
    tasks.withType(Detekt::class.java).configureEach {
        if (isSkipped(name, "detekt")) disableTask(reason)
    }
    tasks.withType(DetektCreateBaselineTask::class.java).configureEach {
        if (isSkipped(name, "detektBaseline")) disableTask(reason)
    }
}

/**
 * AGP's boot classpath (`android.jar` and its optional libraries), or `null` outside an Android
 * module. The Kotlin compile task gets it apart from its `libraries`, so a Detekt classpath built
 * from `libraries` alone resolves no `android.*` type: every framework call becomes an error type,
 * and type-resolved rules then report false findings on valid code (`ViewParent` cast to
 * `ViewGroup` "cannot succeed", code after such a call "unreachable").
 */
internal fun Project.androidBootClasspath(): Any? =
    extensions.findByType(AndroidComponentsExtension::class.java)?.sdkComponents?.bootClasspath
