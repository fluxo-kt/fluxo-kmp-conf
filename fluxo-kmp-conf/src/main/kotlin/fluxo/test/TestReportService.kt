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
     * Test cases over the per-case time limit, from every test task of the build. Kept in this
     * build service, not in a list a task captures: a configuration-cache hit gives the test
     * listener and the reporting task separate copies of any captured object, so nothing would
     * ever be reported. [TestReportsMergeTask] reports them all once, after every test task.
     */
    private val overBudget = Collections.synchronizedList(ArrayList<String>())

    private val jvmsSeen = ConcurrentHashMap.newKeySet<String>()

    /** Whether this is the first finished case of the test JVM named by [jvm]. */
    fun firstCaseOf(jvm: String): Boolean = jvmsSeen.add(jvm)

    fun recordOverBudget(case: String) {
        overBudget += case
    }

    /** Every over-budget case recorded so far, forgotten once read so a rerun starts clean. */
    fun takeOverBudget(): List<String> = synchronized(overBudget) {
        overBudget.toList().also { overBudget.clear() }
    }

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
