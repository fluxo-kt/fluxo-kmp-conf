package fluxo.conf.impl.android

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.GradleException
import org.gradle.api.Project

/**
 * Fails packaging of every shipping application variant while it would ship something it must
 * not: a `versionName` that names a development build (`-SNAPSHOT`, `-dev`; when
 * [rejectDevVersion]), or any of the consumer's active [blockers] (QA switches, a version rule of
 * its own). Release candidates pass the version check: store testing tracks ship
 * `-rc`/`-beta`/`-alpha`.
 *
 * Shipping means AGP's `release` build type while it is not debuggable (stores reject
 * debuggable builds). Neither non-debuggable nor release-key signing marks a store build: apps
 * keep minified QA types signed with the debug key, and internal benchmark types signed with the
 * release key, and both carry the development version between releases.
 *
 * Hooked on `package<V>` and `package<V>Bundle`, the tasks that exist on AGP 8 and 9 and run
 * before any APK or bundle is written. The build type is read in `finalizeDsl`, after the
 * consumer's script set it. The version is read when packaging runs, because a consumer or
 * another plugin may still set it from `onVariants`.
 */
internal fun Project.guardReleasePackaging(
    rejectDevVersion: () -> Boolean,
    blockers: () -> List<String>,
) {
    val components = extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
        ?: return
    var shipping = false
    components.finalizeDsl { android ->
        shipping = android.buildTypes.findByName(RELEASE)?.isDebuggable == false
    }
    components.onVariants { variant ->
        if (!shipping || variant.buildType != RELEASE) return@onVariants
        // Read here, after the script: a blocker declared after `fkcSetup*()` still counts.
        // Plain values only, as the task action is serialised by the configuration cache.
        val reject = rejectDevVersion()
        val blockerList = blockers()
        if (!reject && blockerList.isEmpty()) return@onVariants
        val versionName = variant.outputs.firstOrNull()?.versionName
        val name = variant.name
        val guarded = packagingTaskNames(name)
        tasks.matching { it.name in guarded }.configureEach {
            doFirst {
                // Every problem in one failure: fixing one only to meet the next costs a build.
                val problems = blockerList.toMutableList()
                val version = versionName?.orNull.orEmpty()
                // Any `-dev…` part counts (`-dev3`, `-develop`): a development build name is
                // what matters, and no release names itself `-device`.
                val isDev = version.contains("-snapshot", ignoreCase = true) ||
                    version.contains("-dev", ignoreCase = true)
                if (reject && isDev) {
                    problems += "versionName \"$version\" names a development build " +
                        "(set a release versionName)"
                }
                if (problems.isNotEmpty()) {
                    throw GradleException(
                        "'$name' is a store build, so its artifact must not ship with: " +
                            problems.joinToString("; ") + ". Fix each before building it.",
                    )
                }
            }
        }
    }
}
