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
 *
 * Both settings are read in AGP's callbacks, after the build script ran, so a declaration made
 * after `fkcSetup*()` (a later `fluxoConfiguration {}` block) still counts; read at setup time,
 * it was silently dropped.
 */
internal fun Project.addAndroidBuildConfigFields(
    fields: () -> Map<String, BuildConfigFieldSpec>,
    debugCommit: () -> Boolean,
) {
    val components = the<AndroidComponentsExtension<CommonExtension, *, *>>()
    components.finalizeDsl {
        if (fields().isNotEmpty() || debugCommit()) it.buildFeatures.buildConfig = true
    }
    // One lazy git call for every variant; a non-zero exit (no repository) yields no commit.
    // A missing `git` binary still fails the build: Gradle's exec offers no recoverable result.
    val commit = providers.exec {
        commandLine("git", "show", "-s", "--format=%h %ct", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim().split(' ') }
    components.onVariants { variant ->
        val declared = fields()
        val withCommit = debugCommit()
        // Checked first: merely reading `buildConfigFields` while the feature is off makes AGP
        // print a warning per variant, in every module that declares nothing.
        if (declared.isEmpty() && !withCommit) return@onVariants
        val target = variant.buildConfigFields ?: return@onVariants
        for ((name, spec) in declared) {
            val type = spec.type.javaType
            target.put(name, spec.value.map { field(type, it) })
        }
        if (withCommit) {
            // Store builds carry no source identity; only the debuggable ones resolve git.
            val source = if (variant.debuggable) commit else provider { emptyList() }
            val hash = source.map { c -> if (c.size == 2) c[0] else "" }
            val millis = source.map { c ->
                if (c.size == 2) c[1].toLong() * MILLIS_PER_SECOND else 0L
            }
            target.put(DEBUG_COMMIT_HASH, hash.map { field("String", it) })
            target.put(DEBUG_COMMIT_TIME, millis.map { field("long", it) })
        }
    }
}

private const val DEBUG_COMMIT_HASH = "DEBUG_COMMIT_HASH"
private const val DEBUG_COMMIT_TIME = "DEBUG_COMMIT_TIME"
private const val MILLIS_PER_SECOND = 1000L

private fun field(type: String, value: Any) = BuildConfigField(type, javaLiteral(value), null)
