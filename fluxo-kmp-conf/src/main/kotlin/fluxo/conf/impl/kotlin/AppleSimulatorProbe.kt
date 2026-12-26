package fluxo.conf.impl.kotlin

import java.io.File

/*
 * Pure logic for the Apple-simulator availability gate, kept apart from `AppleTestTools` and
 * `FkcSetupMultiplatform.kt` so it is unit-testable: the latter references
 * `org.jetbrains.kotlin.gradle.*` (`compileOnly`), whose file-class `<clinit>` would
 * `NoClassDefFoundError` under test. Keeping this surface KGP-free
 * (zero such imports) keeps it testable without a Gradle project or a real `xcrun`.
 */

/** Task-name shapes that execute on an Apple simulator for [targetName] (id = capitalized name). */
internal fun isSimulatorTestTask(taskName: String, targetName: String, targetId: String): Boolean =
    taskName == "${targetName}Test" ||
        taskName == "${targetName}BackgroundTest" ||
        taskName == "compileTestKotlin$targetId" ||
        (taskName.startsWith("link") && taskName.endsWith("Test$targetId"))

/** Where an Xcode app keeps the tools `xcode-select` and `DEVELOPER_DIR` point at. */
internal const val DEVELOPER_DIR = "Contents/Developer"

/**
 * Why Apple tests are skipped and what to do. An Xcode can be installed (oldest first in
 * [installed]) while the Command Line Tools are selected, and "install Xcode" is then wrong advice.
 */
internal fun noUsableXcodeWarning(installed: List<File>): String {
    val xcode = installed.lastOrNull()
    val fix = when (xcode) {
        null -> "Install Xcode, or rely on a macOS CI runner for them."

        else -> {
            val tools = xcode.resolve(DEVELOPER_DIR).invariantSeparatorsPath
            "$xcode is installed: set DEVELOPER_DIR='$tools' for this build, or select it for " +
                "every build with `sudo xcode-select -s '$xcode'`. If it is selected already, " +
                "`xcrun xcodebuild -version` prints what is wrong."
        }
    }
    return "Apple test tasks are SKIPPED, so Apple tests did not run here: " +
        "`xcrun xcodebuild` fails, and Kotlin/Native needs it. $fix"
}

/**
 * The `simctl` runtime platform a Kotlin/Native target needs, by its `KonanTarget.name`
 * (`ios_simulator_arm64`), or `null` when it runs on the host (Linux/macOS/mingw) or a physical
 * device and so needs no simulator probe. The compiler's name, never the consumer's target name,
 * which can be anything. `ios_x64`/`tvos_x64`/`watchos_x64` are the legacy x86_64 *simulator*
 * targets, hence grouped with the `*_simulator_*` ones; `ios_arm64` & friends are devices.
 */
internal fun appleSimulatorPlatform(konanName: String): String? = when {
    konanName.startsWith("ios_simulator") || konanName == "ios_x64" -> "iOS"
    konanName.startsWith("tvos_simulator") || konanName == "tvos_x64" -> "tvOS"
    konanName.startsWith("watchos_simulator") || konanName == "watchos_x64" -> "watchOS"
    else -> null
}

/**
 * True when `xcrun simctl list runtimes available --json` [output] reports a runtime for the
 * [platform].
 *
 * Whitespace-insensitive on purpose: Apple pretty-prints (`"platform" : "iOS"`), but the spacing is
 * not contractual — a raw substring match on it silently breaks (simulator tests skipped, a false
 * green) the day the format compacts. Normalizing whitespace before matching the `"platform":"<p>"`
 * field tolerates both pretty and compact JSON. The closing quote anchors the match so `iOS` cannot
 * partial-hit `iOS-17-0`; the `available` subcommand already filters to installed+usable runtimes.
 */
internal fun simctlReportsRuntime(output: String, platform: String): Boolean =
    output.filterNot(Char::isWhitespace).contains("\"platform\":\"$platform\"")
