package fluxo.conf.impl.android

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.BuildConfigField
import fluxo.conf.dsl.impl.BuildConfigFieldSpec
import fluxo.conf.feat.javaLiteral
import fluxo.conf.impl.the
import org.gradle.api.Project

/**
 * Puts the module's `buildConfigField` declarations into Android's `BuildConfig` of every
 * variant, through the variant API so each value stays lazy until `generateBuildConfig` runs.
 *
 * The `buildConfig` feature is turned on in `finalizeDsl`, which runs before AGP creates the
 * variants: `Variant.buildConfigFields` is null while the feature is off, and the variant API
 * fields are invisible to the DSL check in `setupFinalizeAndroidDsl`. A variant-API field
 * replaces a DSL field of the same name.
 */
internal fun Project.addAndroidBuildConfigFields(fields: Map<String, BuildConfigFieldSpec>) {
    if (fields.isEmpty()) return
    val components = the<AndroidComponentsExtension<CommonExtension, *, *>>()
    components.finalizeDsl { it.buildFeatures.buildConfig = true }
    components.onVariants { variant ->
        val target = variant.buildConfigFields ?: return@onVariants
        for ((name, spec) in fields) {
            val type = spec.type.javaType
            target.put(name, spec.value.map { BuildConfigField(type, javaLiteral(it), null) })
        }
    }
}
