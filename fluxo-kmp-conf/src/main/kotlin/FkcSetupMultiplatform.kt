@file:Suppress("LongParameterList", "MaxLineLength", "DuplicatedCode")
@file:JvmName("Fkc")
@file:JvmMultifileClass

import com.android.build.api.dsl.CommonExtension
import fluxo.conf.dsl.FluxoConfigurationExtension
import fluxo.conf.dsl.container.KmpConfigurationContainerDsl
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.container.impl.KotlinSupport
import fluxo.conf.dsl.container.impl.kotlinSupport
import fluxo.conf.dsl.fluxoConfiguration
import fluxo.conf.impl.kotlin.KOTLIN_PLUGIN_VERSION_STRING
import fluxo.conf.impl.kotlin.appleSimulatorPlatform
import fluxo.conf.impl.kotlin.isSimulatorTestTask
import fluxo.conf.impl.kotlin.simctlReportsRuntime
import fluxo.conf.impl.withType
import java.util.concurrent.ConcurrentHashMap
import org.gradle.api.Project
import org.gradle.api.logging.Logging
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.ExecutionTaskHolder
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTargetWithTests
import org.jetbrains.kotlin.gradle.plugin.mpp.TestExecutable

public typealias AndroidCommonExtension = CommonExtension

public typealias MultiplatformConfigurator = KotlinMultiplatformExtension.() -> Unit

/**
 * Lazily configures a Kotlin Multiplatform module (Gradle [Project]).
 *
 * @receiver The [Project] to configure.
 *
 * @param config Configuration block for the [FluxoConfigurationExtension]. The last
 *  parameter in every `fkcSetup*` function, so a trailing lambda configures fluxo.
 *
 * @param namespace The Android namespace to use for the project.
 * @param enableBuildConfig Whether to enable the BuildConfig generation.
 * @param setupCompose Whether to set up Compose in this module (auto-detected if already applied).
 * @param optIns List of the Kotlin opt-ins to add in the project.
 *
 * @param android Configuration block for the Android target [AndroidCommonExtension].
 * @param kmp Configuration block for the lazy KMP targets [KmpConfigurationContainerDsl].
 * @param kotlin Configuration block for the [KotlinMultiplatformExtension].
 *
 * @see fluxo.conf.dsl.FluxoConfigurationExtension.androidNamespace
 * @see fluxo.conf.dsl.FluxoConfigurationExtension.enableBuildConfig
 * @see fluxo.conf.dsl.FluxoConfigurationExtension.enableCompose
 * @see fluxo.conf.dsl.FluxoConfigurationExtension.optIns
 */
@JvmName("setupMultiplatform")
public fun Project.fkcSetupMultiplatform(
    namespace: String? = null,
    enableBuildConfig: Boolean? = null,
    setupCompose: Boolean? = null,
    optIns: List<String>? = null,
    android: (AndroidCommonExtension.() -> Unit)? = null,
    kmp: (KmpConfigurationContainerDsl.() -> Unit)? = null,
    kotlin: (KotlinMultiplatformExtension.() -> Unit)? = null,
    config: (FluxoConfigurationExtension.() -> Unit)? = null,
) {
    val project = this
    project.fluxoConfiguration {
        namespace?.let { this.androidNamespace = it }
        setupCompose?.let { this.enableCompose = it }
        enableBuildConfig?.let { this.enableBuildConfig = it }

        if (!optIns.isNullOrEmpty()) {
            this.optIns += optIns
        }

        config?.invoke(this)

        asKmp {
            kmp?.invoke(this)

            kotlin?.let { kotlinMultiplatform(it) }

            if (android != null) {
                onAndroidTarget {
                    onAndroidExtension(android)
                }
            }
        }
    }
}


/**
 * Adds a second debug test binary and run (`<target>BackgroundTest`) to every Kotlin/Native target
 * with tests, compiled with `-trw` so the tests run on a worker thread: it catches code that only
 * works on the main thread or on thread-local state, at about double the native link and test time.
 * Safe to call more than once. fluxo calls it for modules with `backgroundNativeTests = true`.
 *
 * @see <a href="https://kotlinlang.org/docs/compiler-reference.html#generate-worker-test-runner-trw">-trw</a>
 */
public fun KotlinMultiplatformExtension.setupBackgroundNativeTests() {
    targets.withType<KotlinNativeTargetWithTests<*>> {
        val background = "background"
        if (testRuns.findByName(background) != null) return@withType
        binaries {
            test(background, listOf(DEBUG)) {
                freeCompilerArgs += "-trw"
            }
        }
        testRuns.create(background) {
            setExecutionSourceFrom(binaries.getTest(background, DEBUG))
        }
    }
}

/**
 * Skips Apple test tasks (compile, link, run, background run) this host cannot execute: every Apple
 * target's when Xcode is missing (a Command Line Tools-only Mac, where the K/N linker's
 * `xcrun xcodebuild` fails, so `check` would fail on the machine, not the code), and a simulator
 * target's when no simulator runtime for its platform is installed. Main-code compilation and
 * publishing are untouched. A skip is warned once per build, since a quiet skip reads as a pass.
 */
internal fun KotlinMultiplatformExtension.skipAppleTestsHostCannotRun() {
    targets.withType<KotlinNativeTargetWithTests<*>> {
        val targetName = name
        // By the compiler's own target, never the target's name: a consumer may name a target
        // anything (`macosArm64("native")`), and a newer Kotlin's Apple family needs no change here.
        val konan = konanTarget
        if (!konan.family.isAppleFamily) return@withType
        val targetId = targetName.replaceFirstChar { it.uppercase() }
        project.tasks.configureEach {
            if (isSimulatorTestTask(name, targetName, targetId)) {
                onlyIf("full Xcode (xcrun xcodebuild) for $targetName tests") { hasXcode() }
                onlyIf("available simulator runtime for $targetName") {
                    hasRunnableAppleSimulatorRuntime(konan.name)
                }
            }
        }
    }
}

// Probed once per build JVM: Xcode can't appear mid-build, and the probe is a slow external process.
// It runs the exact command the K/N linker fails on, rather than reading `xcode-select -p`, so a
// broken Xcode selection is caught too. Gradle's logger, not a captured `Project`: `onlyIf` actions
// must stay configuration-cache safe.
private val xcodeAvailable: Boolean by lazy {
    val ok = runCatching {
        ProcessBuilder("xcrun", "xcodebuild", "-version")
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
            .waitFor() == 0
    }.getOrDefault(false)
    if (!ok) {
        Logging.getLogger("fluxo-kmp-conf").warn(
            "w: Apple test tasks are SKIPPED: this host has no full Xcode (`xcrun xcodebuild` " +
                "fails; `xcode-select -p` likely names CommandLineTools). Apple tests did not " +
                "run here; install Xcode or rely on a macOS CI runner for them.",
        )
    }
    ok
}

private fun hasXcode(): Boolean = xcodeAvailable

// Probed once per platform per build: `simctl` is a slow external process and runtime availability
// can't change mid-build. Pure task/platform/output logic lives in `AppleSimulatorProbe.kt`.
private val appleSimulatorRuntimeCache = ConcurrentHashMap<String, Boolean>()

private fun hasRunnableAppleSimulatorRuntime(konanTargetName: String): Boolean {
    val platform = appleSimulatorPlatform(konanTargetName) ?: return true
    // `computeIfAbsent`, not `getOrPut`: the latter is get-then-put and would fork `simctl` more than
    // once per platform under concurrent native-test configuration; this guarantees a single probe.
    return appleSimulatorRuntimeCache.computeIfAbsent(platform) {
        val output = runCatching {
            ProcessBuilder("xcrun", "simctl", "list", "runtimes", "available", "--json")
                .redirectErrorStream(true)
                .start()
                .inputStream
                .bufferedReader()
                .use { it.readText() }
        }.getOrDefault("")
        simctlReportsRuntime(output, platform)
    }
}


/**
 * KGP disables each native test run this host can't execute (`KotlinNativeTestRunFactories`: a
 * host run off its own OS and CPU, a simulator run off a Mac with the same CPU, so every x64 test
 * on an arm64 Mac), yet `check` still links the run's test binary, which nothing then runs. Skip a
 * test binary's link when no run using it is enabled. Read from KGP's own verdict, never a host
 * table or a task-name pattern; the test compilation still runs, so test code keeps compiling.
 * A run whose source or task can't be read counts as using its binary: linking is the safe side.
 */
internal fun KotlinMultiplatformExtension.skipTestLinksNoRunUses() {
    targets.withType<KotlinNativeTargetWithTests<*>> {
        val runs = testRuns
        binaries.withType<TestExecutable>().configureEach {
            val binary = this
            linkTaskProvider.configure {
                val used = runs.any { run ->
                    val source = runCatching { run.executionSource.binary }.getOrNull()
                    val task = (run as? ExecutionTaskHolder<*>)?.executionTask?.get()
                    (source == null || source === binary) && task?.enabled != false
                }
                if (!used) onlyIf("a test run on this host uses this test binary") { false }
            }
        }
    }
}

// region Old darwin compat helpers

/**
 *
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetContainerWithNativeShortcuts.ios
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetContainerWithNativeShortcuts.createIntermediateSourceSet
 */
public fun KotlinMultiplatformExtension.iosCompat(
    x64: String? = DEFAULT_TARGET_NAME,
    arm64: String? = DEFAULT_TARGET_NAME,
    simulatorArm64: String? = DEFAULT_TARGET_NAME,
) {
    enableTarget(
        KmpTargetCode.IOS_X64,
        name = x64,
        enableDefault = { iosX64() },
        enableNamed = { iosX64(it) },
    )
    enableTarget(
        KmpTargetCode.IOS_ARM64,
        name = arm64,
        enableDefault = { iosArm64() },
        enableNamed = { iosArm64(it) },
    )
    enableTarget(
        KmpTargetCode.IOS_SIMULATOR_ARM64,
        name = simulatorArm64,
        enableDefault = { iosSimulatorArm64() },
        enableNamed = { iosSimulatorArm64(it) },
    )
}

/**
 *
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetContainerWithNativeShortcuts.watchos
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetContainerWithNativeShortcuts.createIntermediateSourceSet
 */
public fun KotlinMultiplatformExtension.watchosCompat(
    x64: String? = DEFAULT_TARGET_NAME,
    arm32: String? = DEFAULT_TARGET_NAME,
    arm64: String? = DEFAULT_TARGET_NAME,
    simulatorArm64: String? = DEFAULT_TARGET_NAME,
) {
    // Deprecated upstream (Kotlin native tier 3; ERROR level from Kotlin 2.5), but still a working
    // target on older KGP and when asked for: the method exists at runtime on every KGP line.
    @Suppress("DEPRECATION", "DEPRECATION_ERROR")
    enableTarget(
        KmpTargetCode.WATCHOS_X64,
        name = x64,
        enableDefault = { watchosX64() },
        enableNamed = { watchosX64(it) },
    )
    // Deprecated at ERROR level from Kotlin 2.5, still a working target (see `WATCHOS_X64` above).
    @Suppress("DEPRECATION", "DEPRECATION_ERROR")
    enableTarget(
        KmpTargetCode.WATCHOS_ARM32,
        name = arm32,
        enableDefault = { watchosArm32() },
        enableNamed = { watchosArm32(it) },
    )
    enableTarget(
        KmpTargetCode.WATCHOS_ARM64,
        name = arm64,
        enableDefault = { watchosArm64() },
        enableNamed = { watchosArm64(it) },
    )
    enableTarget(
        KmpTargetCode.WATCHOS_SIMULATOR_ARM64,
        name = simulatorArm64,
        enableDefault = { watchosSimulatorArm64() },
        enableNamed = { watchosSimulatorArm64(it) },
    )
}

/**
 *
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetContainerWithNativeShortcuts.tvos
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetContainerWithNativeShortcuts.createIntermediateSourceSet
 */
public fun KotlinMultiplatformExtension.tvosCompat(
    x64: String? = DEFAULT_TARGET_NAME,
    arm64: String? = DEFAULT_TARGET_NAME,
    simulatorArm64: String? = DEFAULT_TARGET_NAME,
) {
    // Deprecated upstream (Kotlin native tier 3; ERROR level from Kotlin 2.5), but still a working
    // target on older KGP and when asked for: the method exists at runtime on every KGP line.
    @Suppress("DEPRECATION", "DEPRECATION_ERROR")
    enableTarget(
        KmpTargetCode.TVOS_X64,
        name = x64,
        enableDefault = { tvosX64() },
        enableNamed = { tvosX64(it) },
    )
    enableTarget(
        KmpTargetCode.TVOS_ARM64,
        name = arm64,
        enableDefault = { tvosArm64() },
        enableNamed = { tvosArm64(it) },
    )
    enableTarget(
        KmpTargetCode.TVOS_SIMULATOR_ARM64,
        name = simulatorArm64,
        enableDefault = { tvosSimulatorArm64() },
        enableNamed = { tvosSimulatorArm64(it) },
    )
}

/**
 *
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetContainerWithNativeShortcuts.createIntermediateSourceSet
 */
public fun KotlinMultiplatformExtension.macosCompat(
    x64: String? = DEFAULT_TARGET_NAME,
    arm64: String? = DEFAULT_TARGET_NAME,
) {
    // Deprecated upstream (Kotlin native tier 3; ERROR level from Kotlin 2.5), but still a working
    // target on older KGP and when asked for: the method exists at runtime on every KGP line.
    @Suppress("DEPRECATION", "DEPRECATION_ERROR")
    enableTarget(
        KmpTargetCode.MACOS_X64,
        name = x64,
        enableDefault = { macosX64() },
        enableNamed = { macosX64(it) },
    )
    enableTarget(
        KmpTargetCode.MACOS_ARM64,
        name = arm64,
        enableDefault = { macosArm64() },
        enableNamed = { macosArm64(it) },
    )
}

/**
 * Kotlin deletes the DSL method of a target it removes (watchosArm32 in 2.5), and calling it then
 * fails with NoSuchMethodError; a target it no longer tolerates fails the build too. So such a
 * target is skipped when [name] is the default, and an explicit [name] fails with the reason;
 * [code] identifies the target in the consumer's Kotlin.
 */
private fun KotlinMultiplatformExtension.enableTarget(
    code: KmpTargetCode,
    name: String?,
    enableDefault: KotlinMultiplatformExtension.() -> Unit,
    enableNamed: KotlinMultiplatformExtension.(String) -> Unit,
) {
    if (name != null && code.kotlinSupport() == KotlinSupport.UNSUPPORTED) {
        require(name == DEFAULT_TARGET_NAME) {
            "Kotlin " + KOTLIN_PLUGIN_VERSION_STRING + " no longer supports the " +
                code.name.lowercase() + " target (requested as '" + name + "'). " +
                "Pass null for it, or build with an older Kotlin."
        }
        return
    }
    if (name != null) {
        if (name == DEFAULT_TARGET_NAME) {
            enableDefault()
        } else {
            enableNamed(name)
        }
    }
}

private const val DEFAULT_TARGET_NAME = ".DEFAULT_TARGET_NAME"

// endregion
