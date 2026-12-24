package fluxo.conf.impl.kotlin

import java.util.concurrent.ConcurrentHashMap
import org.gradle.api.Project
import org.gradle.api.logging.Logging
import org.gradle.api.provider.Provider
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

/**
 * Tells whether this host has what Apple tests need: a full Xcode, and a simulator runtime for a
 * simulator's platform. Warns about each missing one, since a quiet skip reads as a pass.
 *
 * A build service because the answers must live exactly one build. The probes are slow external
 * processes, so tasks share one answer; but a top-level value outlives the build in the Gradle
 * daemon, where one build without Xcode made every later build skip its Apple tests without a
 * warning, even after Xcode was selected.
 */
internal abstract class AppleTestTools : BuildService<BuildServiceParameters.None> {

    private val simulatorRuntimes = ConcurrentHashMap<String, Boolean>()

    /**
     * Whether the exact command the Kotlin/Native linker runs works, rather than what
     * `xcode-select -p` prints, so a broken Xcode selection is caught too.
     */
    val hasXcode: Boolean by lazy {
        val ok = runCatching {
            ProcessBuilder("xcrun", "xcodebuild", "-version")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
                .waitFor() == 0
        }.getOrDefault(false)
        if (!ok) {
            warnSkipped(
                "Apple test tasks are SKIPPED: this host has no full Xcode (`xcrun xcodebuild` " +
                    "fails; `xcode-select -p` likely names CommandLineTools). Apple tests did " +
                    "not run here; install Xcode or rely on a macOS CI runner for them.",
            )
        }
        ok
    }

    /** Whether the simulator [konanTargetName] needs can run; `true` when it needs none. */
    fun hasSimulatorRuntime(konanTargetName: String): Boolean {
        val platform = appleSimulatorPlatform(konanTargetName) ?: return true
        // `computeIfAbsent`, not `getOrPut`: the latter may run the slow probe more than once
        // when several test tasks start together.
        return simulatorRuntimes.computeIfAbsent(platform) {
            val output = runCatching {
                ProcessBuilder("xcrun", "simctl", "list", "runtimes", "available", "--json")
                    .redirectErrorStream(true)
                    .start()
                    .inputStream
                    .bufferedReader()
                    .use { it.readText() }
            }.getOrDefault("")
            val ok = simctlReportsRuntime(output, platform)
            if (!ok) {
                warnSkipped(
                    "$platform simulator test tasks are SKIPPED: this host has no $platform " +
                        "simulator runtime, so those tests did not run here. Install one with " +
                        "`xcodebuild -downloadPlatform $platform`.",
                )
            }
            ok
        }
    }

    private fun warnSkipped(message: String) =
        Logging.getLogger("fluxo-kmp-conf").warn("w: $message")

    companion object {
        fun of(project: Project): Provider<AppleTestTools> =
            project.gradle.sharedServices.registerIfAbsent(
                "fluxoAppleTestTools",
                AppleTestTools::class.java,
            ) {}
    }
}
