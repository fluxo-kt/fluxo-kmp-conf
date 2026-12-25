package fluxo.conf.feat

import fluxo.conf.detektBaselineFailure
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Merges every module's SARIF report of one tool (Android Lint, or Detekt of either line) into
 * one root report, so CI and code-scanning consumers read a single file.
 *
 * Not Detekt's `ReportMergeTask`: it keeps the first report's rule list and moves every result
 * under it, but Lint lists per report only the rules that fired and numbers them there
 * (`ruleIndex`), so merged results of other modules pointed at the wrong rule. It also exists
 * in two incompatible packages, one per Detekt line, while modules of one build may run either.
 *
 * Reports that don't exist are skipped: a task disabled for a `KMP_TARGETS`-filtered target, or
 * a consumer's `sarif.required = false`, writes none.
 *
 * For Lint it is also the build's one Lint verdict. Every module's Lint runs with
 * `abortOnError = false` and only reports, so no module stops the build and hides the others;
 * this task, last in `check`, then fails once listing everything to fix: calls above a module's
 * minSdk (`NewApi`, [failOnNewApi]; they crash on older devices), every finding of modules with
 * `failOnLintIssues` ([strictInput]), and every baseline hiding an issue that must be fixed
 * ([baselines]). A finding Lint's own switches keep out of the report (`lint.xml`, a
 * baseline entry) never reaches it.
 *
 * Every module's report uses the root project as `%SRCROOT%` (Lint measured on AGP 9.4.1;
 * fluxo sets Detekt's `basePath` to the root), with root-relative paths, so results move
 * between runs unchanged.
 */
@CacheableTask
internal abstract class MergeSarifTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val input: ConfigurableFileCollection

    @get:OutputFile
    abstract val output: RegularFileProperty

    @get:Input
    abstract val failOnNewApi: Property<Boolean>

    /** Lint reports of modules with `failOnLintIssues`: any finding in them fails the build. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val strictInput: ConfigurableFileCollection

    /** [PlayDeclaredPermissionsTask] reports: each finding fails the build with its own fix. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val playPermissionInput: ConfigurableFileCollection

    /** Lint baselines of modules with `verifyLintBaseline` ([lintBaselineFailure]). */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val baselines: ConfigurableFileCollection

    /** Each Lint baseline's path → its `lintRulesNeverBaselined` ([lintBaselineFailure]). */
    @get:Input
    abstract val lintBaselineRules: MapProperty<String, List<String>>

    /** Detekt baselines of modules declaring `detektRulesNeverBaselined`, tracked for changes. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val detektBaselines: ConfigurableFileCollection

    /** Each such baseline's path → the rules it must not hold ([detektBaselineFailure]). */
    @get:Input
    abstract val detektBaselineRules: MapProperty<String, List<String>>

    @TaskAction
    fun merge() {
        val reports = input.files.parse()
        val out = output.get().asFile
        if (reports.isNotEmpty()) {
            out.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(mergeSarif(reports))))
        }
        // One failure listing every problem of the build, so it is fixed in one round.
        val failures = buildList {
            val newApi = if (failOnNewApi.get()) findings(reports, NEW_API) else emptyList()
            if (newApi.isNotEmpty()) add(newApiFailure(newApi))
            val skip = if (failOnNewApi.get()) NEW_API else null
            val strict = strictLintFindings(strictInput.files.parse(), skip)
            if (strict.isNotEmpty()) add(lintIssuesFailure(strict))
            val playReports = playPermissionInput.files.parse()
            val play = findings(playReports, ruleId = null, skip = null) { true }
            if (play.isNotEmpty()) add(playPermissionsFailure(play))
            val lintRules = lintBaselineRules.get()
            baselines.files.filter { it.isFile }.mapNotNullTo(this) {
                lintBaselineFailure(it, lintRules[it.path].orEmpty().toSet())
            }
            for ((path, rules) in detektBaselineRules.get()) {
                val file = File(path).takeIf { it.isFile } ?: continue
                detektBaselineFailure(file, rules.toSet())?.let(::add)
            }
        }
        if (failures.isNotEmpty()) {
            throw GradleException(failures.joinToString("\n\n", postfix = "\nMerged report: $out"))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Iterable<File>.parse() =
        filter { it.isFile }.sorted().map { JsonSlurper().parse(it) as MutableMap<String, Any?> }
}

private const val NEW_API = "NewApi"

private typealias Json = MutableMap<String, Any?>

// SARIF read by JsonSlurper: objects are maps, arrays are lists; a missing key reads as absent.
@Suppress("UNCHECKED_CAST")
private fun Json.obj(key: String) = this[key] as Json?

@Suppress("UNCHECKED_CAST")
private fun Json.list(key: String) = this[key] as List<Json>? ?: emptyList()

private val Json.runs get() = list("runs")
private val Json.results get() = list("results")
private val Json.driver get() = obj("tool")?.obj("driver")

/**
 * One run holding every result. Rules are the union by id, in first-seen order, and each
 * result's `ruleIndex` is renumbered into it. The first report supplies everything else (tool,
 * `%SRCROOT%`), which is the same in every report of one tool in one build.
 */
internal fun mergeSarif(reports: List<Json>): Json {
    val ruleIndex = LinkedHashMap<String, Int>()
    val rules = ArrayList<Json>()
    val results = ArrayList<Json>()
    for (run in reports.flatMap { it.runs }) {
        for (rule in run.driver?.list("rules").orEmpty()) {
            val id = rule["id"] as String
            if (id !in ruleIndex) {
                rules.add(rule)
                ruleIndex[id] = rules.lastIndex
            }
        }
        for (result in run.results) {
            val index = ruleIndex[result["ruleId"]]
            if (index != null) result["ruleIndex"] = index else result.remove("ruleIndex")
            results += result
        }
    }
    val merged = reports[0]
    val run = merged.runs[0]
    run["results"] = results
    run.driver?.set("rules", rules)
    merged["runs"] = listOf(run)
    return merged
}

/**
 * The Lint findings that fail `check`. Informational issues (SARIF `note`/`none`) are reports.
 * Upstream-version issues ([LINT_UPSTREAM_VERSION_IDS]) never fail it, whatever severity reaches
 * the report: they turn red the day a dependency releases, with no change in the code, so a gate
 * counting them fails builds nobody broke. A Lint run that misses fluxo's informational setting
 * (a consumer `lint.xml`, a Lint path that reads none) still only reports them.
 */
internal fun strictLintFindings(reports: List<Json>, skip: String?): List<String> =
    findings(reports, ruleId = null, skip = skip) {
        it["level"] != "note" && it["level"] != "none" && it["ruleId"] !in LINT_UPSTREAM_VERSION_IDS
    }

/**
 * `path:line: message` of each [ruleId] result (every result when `null`), once: debug and
 * release report the same call. Results of other rules than [ruleId] carry the rule id first.
 */
internal fun findings(
    reports: List<Json>,
    ruleId: String?,
    skip: String? = null,
    keep: (Json) -> Boolean = { true },
): List<String> = reports.flatMap { it.runs }.flatMap { it.results }
    .filter { (ruleId == null || it["ruleId"] == ruleId) && it["ruleId"] != skip && keep(it) }
    .map { result ->
        val location = result.list("locations").firstOrNull()?.obj("physicalLocation")
        val path = location?.obj("artifactLocation")?.get("uri") ?: "?"
        val line = location?.obj("region")?.get("startLine") ?: "?"
        val rule = if (ruleId == null) "${result["ruleId"]}: " else ""
        "$rule$path:$line: ${result.obj("message")?.get("text")?.toString().orEmpty()}"
    }
    .distinct()

private fun playPermissionsFailure(findings: List<String>): String = buildString {
    appendLine("Google Play accepts these permissions only with a Play Console declaration:")
    findings.forEach { appendLine("  $it") }
    append("Each line names the policy page and the fix; the variant task in the path wrote it.")
}

private fun lintIssuesFailure(findings: List<String>): String = buildString {
    val issues = if (findings.size == 1) "1 issue" else "${findings.size} issues"
    appendLine("Android Lint found $issues not in the modules' baselines:")
    findings.forEach { appendLine("  $it") }
    append("Fix each one in the code or resource it names.")
}

private fun newApiFailure(findings: List<String>): String {
    val calls = if (findings.size == 1) "1 call" else "${findings.size} calls"
    return buildString {
        appendLine("Android Lint found $calls above minSdk ($NEW_API); they crash on old devices:")
        findings.forEach { appendLine("  $it") }
        append("Fix: guard the call (`if (Build.VERSION.SDK_INT >= N)`, `@RequiresApi(N)`), ")
        append("use a compat API, or raise minSdk.")
    }
}
