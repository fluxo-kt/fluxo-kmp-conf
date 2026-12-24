// Runs only once `com.android.kotlin.multiplatform.library` is applied: fluxo's AGP 9 route
// (AGP 8 KMP modules use the legacy Android plugins). The oldest supported AGP lacks this API.
@file:VersionGated

package fluxo.conf.feat

import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import com.android.build.api.dsl.Lint
import fluxo.annotation.VersionGated
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.android.AgpVersion
import fluxo.conf.impl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/**
 * Applies fluxo's Lint settings to the module's Android target, through the one `lint` block its
 * AGP reads: the top-level one from AGP 9.6 ([AgpVersion.AGP_9_6]), the target's own before that.
 *
 * On 9.6 a module without `com.android.lint` has no top-level block and no Lint tasks for its main
 * code, so there is nothing to configure.
 */
internal fun KotlinMultiplatformExtension.configureKmpAndroidLint(
    conf: FluxoConfigurationExtensionImpl,
    disableLint: Boolean,
    reBaseline: Boolean,
) {
    val configureLint: Lint.() -> Unit = {
        configureAndroidLintExtension(
            conf = conf,
            disableLint = disableLint,
            reBaseline = reBaseline,
        )
    }
    val agp = AgpVersion.current(conf.project)
    if (agp != null && agp >= AgpVersion.AGP_9_6) {
        conf.project.extensions.findByType(Lint::class.java)?.configureLint()
        return
    }
    targets.withType<KotlinMultiplatformAndroidLibraryTarget>().configureEach {
        lint.configureLint()
    }
}
