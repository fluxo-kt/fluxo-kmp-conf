package fluxo.conf.impl.android

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.GradleException
import org.gradle.api.Project

/**
 * Fails packaging of every shipping application variant whose `versionName` names a development
 * build, so a `-SNAPSHOT` or `-dev` build can't be signed into an artifact a store accepts.
 * Release candidates pass: store testing tracks ship `-rc`/`-beta`/`-alpha`.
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
internal fun Project.rejectDevVersionInRelease() {
    val components = extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
        ?: return
    var shipping = false
    components.finalizeDsl { android ->
        shipping = android.buildTypes.findByName(RELEASE)?.isDebuggable == false
    }
    components.onVariants { variant ->
        if (!shipping || variant.buildType != RELEASE) return@onVariants
        val versionName = variant.outputs.firstOrNull()?.versionName ?: return@onVariants
        val name = variant.name
        val v = name.replaceFirstChar(Char::titlecase)
        val guarded = setOf("package$v", "package${v}Bundle")
        tasks.matching { it.name in guarded }.configureEach {
            doFirst {
                val version = versionName.orNull.orEmpty()
                // Any `-dev…` part counts (`-dev3`, `-develop`): a development build name is
                // what matters, and no release names itself `-device`.
                val dev = version.contains("-snapshot", ignoreCase = true) ||
                    version.contains("-dev", ignoreCase = true)
                if (dev) {
                    throw GradleException(
                        "'$name' is a store build, but its versionName \"$version\" names " +
                            "a development build, so its artifact must not ship. Set a release " +
                            "versionName.",
                    )
                }
            }
        }
    }
}
