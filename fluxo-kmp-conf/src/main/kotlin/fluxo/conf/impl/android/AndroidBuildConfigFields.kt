package fluxo.conf.impl.android

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.BuildConfigField
import fluxo.conf.feat.buildConfigTypeOf
import fluxo.conf.feat.javaLiteral
import fluxo.conf.impl.the
import org.gradle.api.Project
import org.gradle.api.provider.Provider

/**
 * Puts the module's `buildConfigField` declarations into Android's `BuildConfig` of every
 * variant, through the variant API so each value stays lazy until `generateBuildConfig` runs.
 *
 * The `buildConfig` feature is turned on in `finalizeDsl`, which runs before AGP creates the
 * variants: `Variant.buildConfigFields` is null while the feature is off, and the variant API
 * fields are invisible to the DSL check in `setupFinalizeAndroidDsl`. A variant-API field
 * replaces a DSL field of the same name.
 */
internal fun Project.addAndroidBuildConfigFields(fields: Map<String, Provider<out Any>>) {
    if (fields.isEmpty()) return
    val components = the<AndroidComponentsExtension<CommonExtension, *, *>>()
    components.finalizeDsl { it.buildFeatures.buildConfig = true }
    components.onVariants { variant ->
        val target = variant.buildConfigFields ?: return@onVariants
        for ((name, value) in fields) {
            target.put(name, value.map { v -> androidField(name, v) })
        }
    }
}

private fun androidField(name: String, value: Any) =
    BuildConfigField(buildConfigTypeOf(name, value).javaType, javaLiteral(value), comment = null)
