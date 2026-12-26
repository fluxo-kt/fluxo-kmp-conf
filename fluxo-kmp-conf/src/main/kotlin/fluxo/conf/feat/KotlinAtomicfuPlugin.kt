package fluxo.conf.feat

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.gradle.plugin.JetBrainsSubpluginArtifact
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilerPluginSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.SubpluginArtifact
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption

/**
 * Adds the atomicfu compiler plugin of the build's own Kotlin to every compilation it transforms,
 * unless the module brings a plugin that does it.
 *
 * Kotlin's Gradle plugin for it (`org.jetbrains.kotlin.plugin.atomicfu`) does the same with its
 * switches on, but fluxo can't apply that one: a root script sets a module up before the module's
 * own `plugins {}` block runs, and a module that declares Kotlin's plugin there fails, as its
 * extension can't be added twice. Kotlin asks [isApplicable] only after the module's script, when
 * everything the module applies is known.
 *
 * @see org.jetbrains.kotlinx.atomicfu.gradle.AtomicfuKotlinGradleSubplugin
 */
internal class KotlinAtomicfuPlugin : KotlinCompilerPluginSupportPlugin {

    override fun isApplicable(kotlinCompilation: KotlinCompilation<*>): Boolean {
        val target = kotlinCompilation.target
        return target.platformType in TRANSFORMED_PLATFORMS &&
            !target.project.appliesSeparateAtomicfu() &&
            !target.project.appliesAtomicfuCompilerPluginTo(kotlinCompilation)
    }

    /** Kotlin's own Gradle plugin transforms only the platforms the module switched on in it. */
    private fun Project.appliesAtomicfuCompilerPluginTo(compilation: KotlinCompilation<*>) =
        plugins.any {
            it is KotlinCompilerPluginSupportPlugin && it !is KotlinAtomicfuPlugin &&
                it.getCompilerPluginId() == COMPILER_PLUGIN_ID && it.isApplicable(compilation)
        }

    override fun applyToCompilation(
        kotlinCompilation: KotlinCompilation<*>,
    ): Provider<List<SubpluginOption>> = kotlinCompilation.target.project.provider { emptyList() }

    override fun getCompilerPluginId(): String = COMPILER_PLUGIN_ID

    /** Without a version, Kotlin uses its own, which the compiler plugin has to match. */
    override fun getPluginArtifact(): SubpluginArtifact =
        JetBrainsSubpluginArtifact("kotlin-atomicfu-compiler-plugin-embeddable")
}

/** It does the whole job itself, with the library version and properties the module chose. */
internal fun Project.appliesSeparateAtomicfu(): Boolean =
    pluginManager.hasPlugin(KOTLINX_ATOMICFU_PLUGIN_ID)

internal const val KOTLINX_ATOMICFU_PLUGIN_ID = "org.jetbrains.kotlinx.atomicfu"

private const val COMPILER_PLUGIN_ID = "org.jetbrains.kotlinx.atomicfu"

/** Wasm is not among them in Kotlin's plugin either: there the library's own code runs. */
private val TRANSFORMED_PLATFORMS = arrayOf(
    KotlinPlatformType.jvm,
    KotlinPlatformType.androidJvm,
    KotlinPlatformType.js,
    KotlinPlatformType.native,
)
