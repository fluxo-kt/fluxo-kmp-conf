package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Each build must ask anew whether Apple tests can run here, and say so when it skips them: the
 * answer once lived as long as the Gradle daemon, so after one build without Xcode every later
 * build skipped its Apple tests without a word, even with Xcode selected.
 *
 * A fake `xcrun` first on the `PATH` answers for the host, so the case needs no Mac. Plain tasks
 * named like Kotlin's Apple test tasks stand in for them, so nothing is compiled or linked. All
 * builds must share one daemon, or a stale answer could not show: a JVM flag only this case uses
 * keeps other cases' daemons out, and the printed process id proves it.
 */
internal fun runAppleTestToolsCase(row: Map<String, String>, tempDir: Path) {
    val projectDir = tempDir.resolve("${row.getValue("id")}-apple-tools")
    val bin = projectDir.resolve("fake-bin").createDirectories()
    val daemons = mutableSetOf<String>()

    fun build(xcode: Boolean, runtimes: String): String {
        val xcrun = bin.resolve("xcrun")
        xcrun.writeText(
            """
            #!/bin/sh
            if [ "${'$'}1" = simctl ]; then echo '$runtimes'; exit 0; fi
            exit ${if (xcode) 0 else 1}
            """.trimIndent() + "\n",
        )
        check(xcrun.toFile().setExecutable(true)) { "Can't make $xcrun executable" }
        val output = runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-kmp-apple-tools",
            projectDir = projectDir,
            tasks = listOf("macosArm64BackgroundTest", "iosSimulatorArm64BackgroundTest", "daemon"),
            arguments = listOf("-PKMP_TARGETS_ALL=true"),
            assertTasksSucceed = false,
            environment = mapOf("PATH" to "$bin:${System.getenv("PATH")}"),
            writeProject = { writeAppleToolsProject(it, row.getValue("kgpVersion")) },
        ).output
        daemons += output.substringAfter(DAEMON_MARKER).substringBefore('\n')
        return output
    }

    fun String.expect(macosRuns: Boolean, iosRuns: Boolean) {
        val noXcode = !macosRuns
        val noRuntime = macosRuns && !iosRuns
        val facts = mapOf(
            "RAN macosArm64BackgroundTest" to macosRuns,
            "RAN iosSimulatorArm64BackgroundTest" to iosRuns,
            "w: Apple test tasks are SKIPPED" to noXcode,
            "w: iOS simulator test tasks are SKIPPED" to noRuntime,
        )
        val wrong = facts.filter { (text, expected) -> (text in this) != expected }
        check(wrong.isEmpty()) { "Expected in the output (true) or not (false): $wrong\n$this" }
    }

    val ios = """{"runtimes":[{"platform":"iOS"}]}"""
    // Only builds sharing one daemon can show a stale answer, and Gradle stops an idle daemon when
    // the machine runs short of memory, so a sequence that lost its daemon starts again.
    repeat(SAME_DAEMON_ATTEMPTS) {
        daemons.clear()
        build(xcode = false, runtimes = "{}").expect(macosRuns = false, iosRuns = false)
        build(xcode = false, runtimes = "{}").expect(macosRuns = false, iosRuns = false)
        build(xcode = true, runtimes = "{}").expect(macosRuns = true, iosRuns = false)
        build(xcode = true, runtimes = ios).expect(macosRuns = true, iosRuns = true)
        if (daemons.size == 1) return
    }
    error("Several daemons in every attempt, so these builds prove nothing: $daemons")
}

private fun writeAppleToolsProject(projectDir: Path, kgp: String) {
    // Starts with the runner's own line, so `pinInnerJdk` finds it and adds no second one.
    projectDir.resolve("gradle.properties").writeText("$COMPAT_DAEMON_JVM_ARGS -Dfluxo.apple=1\n")
    projectDir.resolve("build.gradle.kts").writeText(
        """
        plugins {
            id("org.jetbrains.kotlin.multiplatform") version "$kgp"
            id("${pluginId()}") version "${pluginVersion()}"
        }

        fkcSetupMultiplatform(
            config = {
                setupVerification = false
                enablePublication = false
                enableGradleDoctor = false
                setupCoroutines = false
            },
            kmp = {
                macosArm64()
                iosSimulatorArm64()
            },
        )

        for (target in listOf("macosArm64", "iosSimulatorArm64")) {
            tasks.register(target + "BackgroundTest") {
                doLast { println("RAN " + this.name) }
            }
        }
        tasks.register("daemon") {
            doLast { println("$DAEMON_MARKER" + ProcessHandle.current().pid()) }
        }
        """.trimIndent(),
    )
}

private const val SAME_DAEMON_ATTEMPTS = 3
private const val DAEMON_MARKER = "FLUXO_COMPAT_DAEMON="
