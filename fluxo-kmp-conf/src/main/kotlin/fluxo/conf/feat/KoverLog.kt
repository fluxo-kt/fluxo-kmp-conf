package fluxo.conf.feat

import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.w3c.dom.Element

/**
 * `koverLog` for builds using Kover's aggregated settings plugin
 * (`org.jetbrains.kotlinx.kover.aggregation`), which registers `koverXmlReport` on the root but
 * no log report. Per-project Kover's `koverLog` prints the totals into the build log, where CI
 * logs and baseline scripts show them; moving to the settings plugin would otherwise silently
 * drop that line, and scripts calling `koverLog` would fail on a missing task.
 *
 * fluxo has no Kover dependency: the task reads the XML Kover writes (JaCoCo format), from the
 * path its settings plugin uses (`build/reports/kover/report.xml`, `KoverPaths.xmlReportPath`).
 * A build that registers its own `koverLog` keeps it.
 */
internal fun Project.registerKoverLogForAggregatedKover() = afterEvaluate {
    val names = tasks.names
    if (KOVER_XML_REPORT !in names || KOVER_LOG in names) return@afterEvaluate
    tasks.register(KOVER_LOG, KoverLogTask::class.java) {
        group = "verification"
        description = "Prints the aggregated Kover line and branch coverage."
        dependsOn(KOVER_XML_REPORT)
        report.set(layout.buildDirectory.file("reports/kover/report.xml"))
    }
}

@DisableCachingByDefault(because = "Prints to the log only")
internal abstract class KoverLogTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val report: RegularFileProperty

    @TaskAction
    fun print() {
        val factory = DocumentBuilderFactory.newInstance().apply {
            // The report declares the JaCoCo DTD; loading it would go to the network.
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val root = factory.newDocumentBuilder().parse(report.get().asFile).documentElement
        // Root-level counters hold the totals; nested ones belong to packages and classes.
        val totals = root.childNodes.let { nodes -> (0 until nodes.length).map(nodes::item) }
            .filterIsInstance<Element>()
            .filter { it.tagName == "counter" }
            .associate { it.getAttribute("type") to it }
        val line = totals["LINE"]?.let(::percent) ?: "n/a"
        val branch = totals["BRANCH"]?.let(::percent) ?: "n/a"
        logger.lifecycle("Kover coverage: lines $line, branches $branch")
    }

    private fun percent(counter: Element): String {
        val covered = counter.getAttribute("covered").toLong()
        val total = covered + counter.getAttribute("missed").toLong()
        if (total == 0L) return "n/a"
        val share = covered * PERCENT / total
        return "%.2f%% (%d/%d)".format(Locale.ROOT, share, covered, total)
    }
}

private const val KOVER_XML_REPORT = "koverXmlReport"
private const val KOVER_LOG = "koverLog"

private const val PERCENT = 100.0
