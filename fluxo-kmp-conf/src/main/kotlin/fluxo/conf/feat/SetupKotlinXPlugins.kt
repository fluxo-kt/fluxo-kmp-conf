package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.deps.ApplyPluginResult
import fluxo.conf.deps.loadAndApplyPluginIfNotApplied
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.kotlin.KOTLIN_2_2
import fluxo.conf.impl.kotlin.KOTLIN_PLUGIN_VERSION
import fluxo.conf.impl.kotlin.KOTLIN_PLUGIN_VERSION_STRING
import fluxo.log.logDecision
import fluxo.vc.l
import fluxo.vc.v
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

/**
 * KotlinX tools whose compiler plugin Kotlin itself publishes with every version. Kotlin's own is
 * preferred: it always fits the compiler. A module that applies the older separate plugin keeps
 * it, so upgrading fluxo changes no build that works.
 */
internal fun KotlinProjectExtension.setupKotlinXPlugins(conf: FluxoConfigurationExtensionImpl) {
    val project = conf.project
    if (conf.setupKotlinXSerialization) {
        project.applyKotlinPlugin(conf.ctx, SERIALIZATION_PLUGIN_ID, SERIALIZATION_CLASS).orThrow()
    }
    if (conf.setupKotlinXAtomicfu) setupAtomicfu(conf)

    // Its Gradle plugin reads the root project, which only the root itself may do then, and
    // Gradle's own message names no way out.
    if (conf.separateAtomicfuFails()) {
        project.pluginManager.withPlugin(KOTLINX_ATOMICFU_PLUGIN_ID) {
            conf.ctx.buildEndReport.warnAggregated(KOTLINX_ATOMICFU_PLUGIN_ID, project.path) {
                "$KOTLINX_ATOMICFU_PLUGIN_ID doesn't support Isolated Projects, so this build " +
                    "fails in ${it.joinToString()}. Remove that plugin there and set " +
                    "setupKotlinXAtomicfu = true: fluxo then uses the atomicfu plugin of Kotlin."
            }
        }
    }
}

private fun FluxoConfigurationExtensionImpl.separateAtomicfuFails() =
    ctx.build.isIsolatedProjects && project.path != ":"

/**
 * Transforms atomicfu calls with the compiler plugin Kotlin ships, and adds the dependencies the
 * separate plugin would. Which plugin a module brings itself is known only after its script: when
 * the root script sets the module up, this runs before the module's own `plugins {}` block.
 */
private fun KotlinProjectExtension.setupAtomicfu(conf: FluxoConfigurationExtensionImpl) {
    val project = conf.project
    project.pluginManager.apply(KotlinAtomicfuPlugin::class.java)
    project.afterEvaluate {
        val isSeparate = appliesSeparateAtomicfu()
        conf.ctx.logDecision(
            project = this,
            setting = "atomicfu plugin",
            value = if (isSeparate) KOTLINX_ATOMICFU_PLUGIN_ID else "Kotlin's own",
            reason = if (isSeparate) "the module applies it" else "Kotlin ships it",
            howToChange = if (isSeparate) {
                "remove it from the module to use Kotlin's own"
            } else {
                "apply $KOTLINX_ATOMICFU_PLUGIN_ID in the module to use that one"
            },
        )
        if (!isSeparate) {
            addAtomicfuLibrary(conf)
        } else if (!conf.separateAtomicfuFails()) {
            // The option then does nothing. The Isolated Projects warning already says what to do.
            conf.warnAtomicfuOptionUnused()
        }
    }
}

private fun KotlinProjectExtension.addAtomicfuLibrary(conf: FluxoConfigurationExtensionImpl) {
    val library = "$ATOMICFU_LIBRARY:${conf.atomicfuVersion()}"
    if (this is KotlinMultiplatformExtension) {
        addAtomicfuLibrary(library)
    } else {
        // The compiler replaces every use on JVM and Android, so consumers don't need the library.
        val dependencies = conf.project.dependencies
        dependencies.add("compileOnly", library)
        dependencies.add("testImplementation", library)
    }
}

private fun FluxoConfigurationExtensionImpl.warnAtomicfuOptionUnused() =
    ctx.buildEndReport.warnAggregated("$KOTLINX_ATOMICFU_PLUGIN_ID kept", project.path) {
        "setupKotlinXAtomicfu = true does nothing in ${it.joinToString()}, which still applies " +
            "$KOTLINX_ATOMICFU_PLUGIN_ID. Remove that plugin there to use the atomicfu plugin " +
            "of Kotlin, or set setupKotlinXAtomicfu = false there to keep the separate one."
    }

/** The same scopes as the separate plugin's, so a published library's dependencies don't change. */
private fun KotlinMultiplatformExtension.addAtomicfuLibrary(library: String) {
    sourceSets.getByName("commonMain").dependencies { compileOnly(library) }
    sourceSets.getByName("commonTest").dependencies { implementation(library) }
    targets.configureEach {
        val platform = platformType
        if (platform !in KLIB_PLATFORMS) return@configureEach
        compilations.configureEach {
            defaultSourceSet.dependencies {
                // A klib keeps its references to the library, so its consumers need it (KT-64109).
                if (name != "test") api(library)
                // Holds the functions the JS transformation puts in place of the library's.
                if (platform == KotlinPlatformType.js) {
                    implementation("$ATOMICFU_JS_RUNTIME:$KOTLIN_PLUGIN_VERSION_STRING")
                }
            }
        }
    }
}

/**
 * The consumer's catalog decides, as a library or a version; fluxo's own is the default. Kotlin 2.1
 * gets an older one: it finds nothing in the klibs of newer versions, which need Kotlin 2.2.
 */
private fun FluxoConfigurationExtensionImpl.atomicfuVersion(): String {
    val libs = ctx.libs
    val names = arrayOf("kotlinx-atomicfu", "atomicfu")
    return libs.l(names, allowFallback = false)?.version
        ?: libs.v(names, allowFallback = false)
        ?: ATOMICFU_FOR_KOTLIN_2_1.takeIf { KOTLIN_PLUGIN_VERSION < KOTLIN_2_2 }
        ?: checkNotNull(libs.l(names)?.version) { "No atomicfu version in fluxo's own catalog" }
}

/** Applies a compiler plugin of Kotlin, at the version of the build's Kotlin: they must match. */
internal fun Project.applyKotlinPlugin(
    ctx: FluxoKmpConfContext,
    id: String,
    className: String,
): ApplyPluginResult = ctx.loadAndApplyPluginIfNotApplied(
    id = id,
    className = className,
    version = KOTLIN_PLUGIN_VERSION_STRING,
    project = this,
    // It registers no tasks, only compiler options, so the configuration cache stores it.
    loadedWorksWithCache = true,
)

private val KLIB_PLATFORMS =
    arrayOf(KotlinPlatformType.native, KotlinPlatformType.wasm, KotlinPlatformType.js)

private const val ATOMICFU_LIBRARY = "org.jetbrains.kotlinx:atomicfu"

/** The last version whose klibs Kotlin 2.1 reads (`abi_version` in the klib manifest). */
private const val ATOMICFU_FOR_KOTLIN_2_1 = "0.28.0"

private const val ATOMICFU_JS_RUNTIME = "org.jetbrains.kotlin:kotlinx-atomicfu-runtime"

private const val SERIALIZATION_PLUGIN_ID = "org.jetbrains.kotlin.plugin.serialization"

/** @see org.jetbrains.kotlinx.serialization.gradle.SerializationGradleSubplugin */
private const val SERIALIZATION_CLASS =
    "org.jetbrains.kotlinx.serialization.gradle.SerializationGradleSubplugin"
