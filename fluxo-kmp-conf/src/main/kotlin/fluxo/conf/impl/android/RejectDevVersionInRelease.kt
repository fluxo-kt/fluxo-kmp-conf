package fluxo.conf.impl.android

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.GradleException
import org.gradle.api.Project

/**
 * Fails packaging of every non-debuggable application variant whose `versionName` names a
 * development build, so a `-SNAPSHOT` or `-dev` build can't be signed into an artifact a store
 * upload picks up. Release candidates pass: store testing tracks ship `-rc`/`-beta`/`-alpha`.
 *
 * Hooked on `package<V>` and `package<V>Bundle`, the tasks that exist on AGP 8 and 9 and run
 * before any APK or bundle is written (the empty-release-key guard in `SetupAndroidSigning.kt`
 * uses them for the same reason). Debuggable build types are read in `finalizeDsl`, after the
 * consumer's script set them. The version is read when packaging runs, because a consumer or
 * another plugin may still set it from `onVariants`.
 */
internal fun Project.rejectDevVersionInRelease() {
    val components = extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
        ?: return
    val debuggable = mutableSetOf<String>()
    components.finalizeDsl { android ->
        android.buildTypes.filter { it.isDebuggable }.mapTo(debuggable) { it.name }
    }
    components.onVariants { variant ->
        if (variant.buildType in debuggable) return@onVariants
        val versionName = variant.outputs.firstOrNull()?.versionName ?: return@onVariants
        val name = variant.name
        val v = name.replaceFirstChar(Char::titlecase)
        val guarded = setOf("package$v", "package${v}Bundle")
        tasks.matching { it.name in guarded }.configureEach {
            doFirst {
                val version = versionName.orNull.orEmpty()
                if (DEV_VERSION.containsMatchIn(version)) {
                    throw GradleException(
                        "'$name' is not debuggable but its versionName \"$version\" names a " +
                            "development build, so its artifact must not ship. Set a release " +
                            "versionName, or make the build type debuggable for local testing.",
                    )
                }
            }
        }
    }
}

/** `-SNAPSHOT` or `-dev` as a whole suffix part: `1.0-dev3` matches, `1.0-device` does not. */
private val DEV_VERSION = Regex("-(snapshot|dev)(?![a-z])", RegexOption.IGNORE_CASE)
