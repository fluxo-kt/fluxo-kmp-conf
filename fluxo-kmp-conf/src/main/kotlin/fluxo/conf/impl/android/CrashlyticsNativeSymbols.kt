package fluxo.conf.impl.android

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.Project

/**
 * Uploads Crashlytics native (NDK) symbols whenever a variant that enables them is packaged.
 *
 * The Crashlytics plugin (3.x) hooks its mapping upload onto `minify<V>WithR8` itself, but
 * registers `uploadCrashlyticsSymbolFile<V>` (only where `nativeSymbolUploadEnabled` is on)
 * without wiring it into any build task, so a plain `bundleRelease` ships an app whose native
 * crashes arrive unsymbolicated. Finalising `package<V>` and `package<V>Bundle` mirrors the
 * mapping upload: every artifact of the variant gets its symbols. Matched by name because fluxo
 * takes no Crashlytics dependency and the task exists only where the consumer enabled it.
 */
internal fun Project.uploadCrashlyticsNativeSymbolsWithPackaging() {
    pluginManager.withPlugin("com.google.firebase.crashlytics") {
        val components = extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
            ?: return@withPlugin
        components.onVariants { variant ->
            val v = variant.name.replaceFirstChar(Char::titlecase)
            val upload = "uploadCrashlyticsSymbolFile$v"
            val packaging = setOf("package$v", "package${v}Bundle")
            tasks.matching { it.name in packaging }.configureEach {
                finalizedBy(tasks.matching { it.name == upload })
            }
        }
    }
}
