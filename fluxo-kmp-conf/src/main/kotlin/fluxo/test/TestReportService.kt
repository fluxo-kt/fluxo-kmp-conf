package fluxo.test

import fluxo.log.d
import fluxo.log.v
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.annotation.concurrent.ThreadSafe
import org.gradle.api.logging.Logger
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

@ThreadSafe
internal abstract class TestReportService :
    BuildService<TestReportService.Parameters>,
    AutoCloseable {

    private val results = Collections.synchronizedList(ArrayList<TestReportResult>())

    val testResults: Array<TestReportResult>
        get() = synchronized(results) { results.toTypedArray() }

    @Volatile
    internal var logger: Logger? = null


    fun registerTestResult(
        result: TestReportResult,
        logger: Logger? = null,
    ) {
        if (logger != null && this.logger == null) {
            this.logger = logger
        }
        results += result
    }

    /**
     * Test cases over the per-case time budget, per test task path. Kept here, not in a list the
     * task captures: a configuration-cache hit gives the listener and the task's `doLast`
     * separate copies of any captured object, so the budget would never fire.
     */
    private val overBudget = ConcurrentHashMap<String, MutableList<String>>()

    fun recordOverBudget(taskPath: String, case: String) {
        overBudget.computeIfAbsent(taskPath) { Collections.synchronizedList(ArrayList()) } += case
    }

    /** The task's over-budget cases, forgotten once read so a rerun starts clean. */
    fun takeOverBudget(taskPath: String): List<String> = overBudget.remove(taskPath).orEmpty()

    fun clear() {
        logger?.v("TestReportService clear")
        results.clear()
    }

    override fun close() {
        logger?.d("TestReportService close")

        clear()

        logger = null
    }


    interface Parameters : BuildServiceParameters

    internal companion object {
        internal const val NAME = "fluxoTestReportService"
    }
}
