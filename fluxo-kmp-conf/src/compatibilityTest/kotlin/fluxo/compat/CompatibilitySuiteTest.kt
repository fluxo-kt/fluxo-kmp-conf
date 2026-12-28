package fluxo.compat

import java.io.File
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.streams.asStream
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.measureTime
import org.junit.jupiter.api.DynamicContainer
import org.junit.jupiter.api.DynamicContainer.dynamicContainer
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.parallel.ExecutionMode.CONCURRENT
import org.junit.jupiter.api.parallel.ExecutionMode.SAME_THREAD

/**
 * Runs every compatibility case. The slots work side by side, and each takes its next case from
 * [CaseQueue] only when its last one is done, which JUnit allows by reading a container's children
 * lazily. So nothing but the queue decides what runs where, and no case is reported as running
 * while it only waits.
 */
internal class CompatibilitySuiteTest {

    @TestFactory
    fun slots(): List<DynamicContainer> {
        val timesFile = SLOT_HOMES.first().resolve("case-seconds.tsv")
        val selected = selectedCases(allCases(newCompatProjectsDir()))
        val queue = CaseQueue(selected, readTimes(timesFile))
        val times = ConcurrentHashMap<String, Double>()
        return SLOT_HOMES.take(selected.size).mapIndexed { index, home ->
            var toolchain: String? = null
            val cases = generateSequence {
                val next = queue.next(toolchain)
                toolchain = next?.toolchain
                // Only a full run shows how the cases compare; the last slot to finish writes all.
                if (next == null && isFullRun) writeTimes(timesFile, times)
                next
            }
            dynamicContainer {
                it.displayName("slot ${index + 1}")
                    .executionMode(CONCURRENT)
                    .childExecutionMode(SAME_THREAD)
                    .children(cases.map { case -> case.asTest(home, times) }.asStream())
            }
        }
    }

    private fun CompatCase.asTest(home: File, times: MutableMap<String, Double>): DynamicTest =
        dynamicTest(name) {
            homeOfSlot.set(home)
            times[name] = measureTime(run).toDouble(SECONDS)
        }

    /** A killed run may leave a cut line; it only costs a worse order, so it must not fail. */
    private fun readTimes(file: File): Map<String, Double> =
        file.takeIf(File::isFile)?.readLines().orEmpty().associate {
            it.substringAfter('\t') to (it.substringBefore('\t').toDoubleOrNull() ?: 0.0)
        }

    @Synchronized
    private fun writeTimes(file: File, times: Map<String, Double>) =
        file.writeText(times.entries.joinToString("\n") { (name, seconds) -> "$seconds\t$name" })
}

private fun allCases(dir: Path): List<CompatCase> = buildList {
    fun cases(vararg fixtures: String, of: (Map<String, String>) -> RowCases) {
        for (row in selectedRows(*fixtures)) {
            of(row).mapTo(this) { (case, run) -> CompatCase(row, case, run) }
        }
    }
    cases("kotlin-jvm") { kotlinJvmConsumerCases(it, dir) }
    cases("kmp") { kmpConsumerCases(it, dir) }
    cases("kmp-common") { listOf("lifecycle" to { runKmpCommonOnlyConsumer(it, dir) }) }
    cases("gradle-plugin") { gradlePluginCases(it, dir) }
    cases("compose-desktop", "compose-desktop-preapplied") {
        listOf("lifecycle" to { runComposeDesktopConsumer(it, dir) })
    }
    cases("compose-kmp-agp8", "compose-kmp-agp9") {
        listOf("lifecycle" to { runComposeKmpAndroidConsumer(it, dir) })
    }
    cases("android-lib-agp8", "android-lib-agp9") { androidLibraryCases(it, dir) }
    cases("android-lib-agp8", "android-lib-agp9") { androidAppCases(it, dir) }
    cases("android-kmp-agp8") { agp8KmpCases(it, dir) }
    cases("android-kmp-agp9") { agp9KmpCases(it, dir) }
}
