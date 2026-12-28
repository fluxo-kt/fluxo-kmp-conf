package fluxo.conf.feat

import fluxo.annotation.AllowedGradleApi
import fluxo.annotation.VersionGated
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.impl.kotlin.KOTLIN_2_2
import fluxo.conf.impl.kotlin.KOTLIN_2_5
import fluxo.conf.impl.kotlin.KOTLIN_PLUGIN_VERSION_STRING
import fluxo.log.l
import org.gradle.api.Project
import org.gradle.api.artifacts.repositories.ArtifactRepository
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimeEnvSpec
import org.jetbrains.kotlin.konan.target.Architecture
import org.jetbrains.kotlin.konan.target.Family
import org.jetbrains.kotlin.konan.target.HostManager

/**
 * While Gradle writes dependency verification metadata, also resolves the Kotlin/Native, Node.js,
 * Binaryen and Wasmtime archives of every OTHER host, so the metadata pins them too.
 *
 * Why: those toolchains are downloaded as host-specific archives, so a regeneration on one OS
 * records only that host's archives, and strict verification then fails on every other OS a
 * project's CI runs. Resolving the other hosts' archives through Gradle during the write records
 * their real checksums, instead of hand-copied hashes from upstream SHASUMS files on every bump.
 * Running only inside `--write-verification-metadata` builds costs ordinary builds nothing and
 * needs no task the consumer must remember to pass in the same invocation.
 *
 * Each project reads only its own env specs (no cross-project access): with Kotlin 2.1 the
 * Node.js spec lives on the root, from 2.2 on each project applying JS or Wasm targets; Kotlin/
 * Native archives come from each project with native targets. Resolution happens after the
 * project is evaluated, when the build script has set the toolchain versions.
 */
internal fun Project.resolveCrossHostToolchainsWhenWritingMetadata(ctx: FluxoKmpConfContext) {
    if (gradle.startParameter.writeDependencyVerifications.isEmpty()) return
    // Called from both the root and the Kotlin module setup; one resolution per project.
    val marker = "fluxo.crossHostToolchains"
    val extra = extensions.extraProperties
    if (extra.has(marker)) return
    extra.set(marker, true)
    afterEvaluate { resolveCrossHostToolchains(ctx) }
}

private fun Project.resolveCrossHostToolchains(ctx: FluxoKmpConfContext) {
    val wasm = ctx.kotlinPluginVersion >= KOTLIN_2_2
    val nodeVersions = buildSet {
        extensions.findByType(NodeJsEnvSpec::class.java)?.version?.orNull?.let(::add)
        if (wasm) wasmNodeVersion()?.let(::add)
    }
    val binaryenVersions = if (wasm) setOfNotNull(binaryenVersion()) else emptySet()
    val wasmtime = if (ctx.kotlinPluginVersion >= KOTLIN_2_5) wasmtimeVersion() else null

    @AllowedGradleApi("Downloading is this function's whole job")
    fun resolve(coordinates: List<String>): Int {
        val conf = configurations.detachedConfiguration().apply { isTransitive = false }
        coordinates.mapTo(conf.dependencies) { dependencies.create(it) }
        return conf.resolve().size
    }

    // Kotlin/Native prebuilt archives come from the build's own repositories (Maven Central).
    // Resolved BEFORE the temporary repositories below: a project-level repository makes Gradle
    // ignore the settings repositories for this project.
    // Only a project with native targets: a JVM or Android build must not fetch every host's
    // Kotlin/Native archives. Several such projects resolve the same coordinates, which Gradle
    // serves cached.
    val hasNative = extensions.findByType(KotlinMultiplatformExtension::class.java)
        ?.targets?.any { it is KotlinNativeTarget } == true
    val konan = if (!hasNative) {
        0
    } else {
        val v = KOTLIN_PLUGIN_VERSION_STRING
        resolve(konanHosts().map { "org.jetbrains.kotlin:kotlin-native-prebuilt:$v:$it" })
    }
    if (nodeVersions.isEmpty() && binaryenVersions.isEmpty() && wasmtime == null) {
        if (konan > 0) logger.l("Resolved $konan Kotlin/Native archives for verification metadata")
        return
    }

    val temporary = addToolchainRepositories()
    try {
        // One configuration per version: within one configuration, conflict resolution keeps
        // only the highest version of a module and skips the others (JS and Wasm can pin
        // different Node versions).
        val node = nodeVersions.sumOf { v ->
            resolve(NODE_PLATFORMS.map { "org.nodejs:node:$v:$it" })
        }
        val binaryen = binaryenVersions.sumOf { v ->
            resolve(BINARYEN_PLATFORMS.map { "com.github.webassembly:binaryen:$v:$it@tar.gz" })
        }
        val wasmtimes = wasmtime?.let { v ->
            resolve(WASMTIME_PLATFORMS.map { "bytecodealliance.wasmtime:wasmtime:$v:$it" })
        }
        logger.l(
            "Resolved cross-host toolchain archives for verification metadata: Kotlin/Native " +
                "$konan, Node.js $node $nodeVersions, Binaryen $binaryen $binaryenVersions, " +
                "Wasmtime ${wasmtimes ?: 0} ${listOfNotNull(wasmtime)}",
        )
    } finally {
        repositories.removeAll(temporary.toSet())
    }
}

/** The same repository layouts KGP uses for its own downloads; the caller removes them again. */
private fun Project.addToolchainRepositories(): List<ArtifactRepository> = listOf(
    repositories.ivy {
        setUrl("https://nodejs.org/dist")
        patternLayout { artifact("v[revision]/[artifact](-v[revision]-[classifier]).[ext]") }
        metadataSources { artifact() }
        content { includeModule("org.nodejs", "node") }
    },
    repositories.ivy {
        setUrl("https://github.com/WebAssembly/binaryen/releases/download")
        patternLayout {
            artifact("version_[revision]/binaryen-version_[revision]-[classifier].[ext]")
        }
        metadataSources { artifact() }
        content { includeModule("com.github.webassembly", "binaryen") }
    },
    repositories.ivy {
        setUrl("https://github.com/bytecodealliance/wasmtime/releases/download")
        patternLayout { artifact("v[revision]/[artifact]-v[revision]-[classifier].[ext]") }
        metadataSources { artifact() }
        content { includeModule("bytecodealliance.wasmtime", "wasmtime") }
    },
)

@VersionGated
private fun Project.wasmNodeVersion(): String? =
    extensions.findByType(WasmNodeJsEnvSpec::class.java)?.version?.orNull

@VersionGated
@OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
private fun Project.binaryenVersion(): String? =
    extensions.findByType(BinaryenEnvSpec::class.java)?.version?.orNull

@VersionGated
@OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
private fun Project.wasmtimeVersion(): String? =
    extensions.findByType(WasmtimeEnvSpec::class.java)?.version?.orNull

/**
 * The Kotlin/Native prebuilt archives (`<os>-<arch>@<ext>` classifiers) of every host the
 * consumer's Kotlin supports, read from its own `HostManager`, never from a table: Kotlin 2.5.0
 * dropped Intel macOS as a host and publishes no `macos-x86_64` archive (its `enabledByHost` lists
 * linux_x64, mingw_x64 and macos_arm64; 2.4.21 also lists macos_x64), so a fixed list failed the
 * whole metadata write with "Could not find kotlin-native-prebuilt-2.5.0-macos-x86_64.tar.gz".
 * Only the archive naming is mapped here; a host with an unknown name is logged and skipped.
 */
private fun Project.konanHosts(): List<String> =
    HostManager().enabledByHost.keys.mapNotNull { host ->
        val os = when (host.family) {
            Family.OSX -> "macos"
            Family.LINUX -> "linux"
            Family.MINGW -> "windows"
            else -> null
        }
        val arch = when (host.architecture) {
            Architecture.X64 -> "x86_64"
            Architecture.ARM64 -> "aarch64"
            else -> null
        }
        if (os == null || arch == null) {
            logger.l("Kotlin/Native host $host has no known archive name, so it is not pinned")
            return@mapNotNull null
        }
        "$os-$arch@" + if (host.family == Family.MINGW) "zip" else "tar.gz"
    }.sorted()

private val NODE_PLATFORMS = listOf(
    "darwin-arm64@tar.gz",
    "darwin-x64@tar.gz",
    "linux-arm64@tar.gz",
    "linux-x64@tar.gz",
    "win-x64@zip",
)

private val BINARYEN_PLATFORMS = listOf(
    "aarch64-linux",
    "arm64-macos",
    "arm64-windows",
    "x86_64-linux",
    "x86_64-macos",
    "x86_64-windows",
)

private val WASMTIME_PLATFORMS = listOf(
    "aarch64-linux@tar.xz",
    "aarch64-macos@tar.xz",
    "aarch64-windows@zip",
    "x86_64-linux@tar.xz",
    "x86_64-macos@tar.xz",
    "x86_64-windows@zip",
)
