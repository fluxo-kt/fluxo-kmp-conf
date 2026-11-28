package fluxo.conf.feat

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Element

// This file references no AGP or KGP type, so its unit tests load it without the
// `compileOnly` tool jars (see "Pure-Kotlin symbols" in AGENTS.md).

/**
 * Lint issues that compile and then fail on some device, API level or locale. A baseline entry
 * hides them for good: AGP applies `lint-baseline.xml` to every issue, with no per-issue opt-out,
 * so one `updateLintBaseline` after such a regression ships it silently. Fix them at the call
 * site, or accept one call with `@SuppressLint`/`@RequiresApi`, which stays visible in the code.
 */
private val CRASH_CLASS = setOf(
    // Throws NoSuchMethodError/NoClassDefFoundError below the member's API level.
    "NewApi",
    // Assigns null through a non-null LiveData type argument: an NPE in the observer.
    "NullSafeMutableLiveData",
    // Another library group's @RestrictTo internals carry no compatibility promise.
    "RestrictedApi",
    // Broken format arguments crash or drop content in the affected translation.
    "StringFormatInvalid",
    "StringFormatMatches",
    "StringFormatCount",
)

/**
 * Issues whose message names the newest version upstream has published. Lint matches baseline
 * entries by message and tolerates no digit drift (lint-api `LintBaseline.stringsEquivalent`),
 * so the entry stops matching on the day upstream releases and the build fails with no change in
 * the code. Fluxo already disables them while re-baselining; this catches older baselines.
 */
internal val LINT_UPSTREAM_VERSION_IDS = setOf(
    "GradleDependency",
    "NewerVersionAvailable",
    "AndroidGradlePluginVersion",
)

/** A baselined gap shows that language's users text in another language in the middle of theirs. */
private val TRANSLATION_GAP = setOf("MissingTranslation", "ExtraTranslation", "MissingQuantity")

/** Issue ids declared in a Lint baseline. A DOCTYPE is rejected: Lint writes none. */
internal fun lintBaselineIssueIds(file: File): List<String> {
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }
    val issues = factory.newDocumentBuilder().parse(file).getElementsByTagName("issue")
    return (0 until issues.length).map { issues.item(it).attributes.getNamedItem("id").nodeValue }
}

/**
 * Removes from a freshly written baseline every issue that must be fixed rather than accepted
 * (runtime failures, translation gaps), so `updateLintBaseline` can never bury one: the live
 * Lint run keeps failing on it. Upstream-version issues are not touched here: fluxo disables
 * them while re-baselining, so they never reach the file. A baseline left empty is deleted, as
 * Lint itself does when it finds nothing.
 */
internal fun dropNeverBaselined(file: File, extra: Set<String> = emptySet()) {
    if (!file.isFile) return
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }
    val doc = factory.newDocumentBuilder().parse(file)
    val issues = doc.getElementsByTagName("issue")
    val never = CRASH_CLASS + TRANSLATION_GAP + extra
    val dropped = (0 until issues.length).map { issues.item(it) }
        .filter { it.attributes.getNamedItem("id").nodeValue in never }
    dropped.forEach { it.parentNode.removeChild(it) }
    when {
        dropped.isEmpty() -> Unit

        doc.getElementsByTagName("issue").length == 0 -> file.delete()

        else -> TransformerFactory.newInstance().newTransformer()
            .transform(DOMSource(doc), StreamResult(file))
    }
}

/**
 * Writes to [output] the union of the per-variant Lint baselines in [parts], then drops the
 * issues that must be fixed ([dropNeverBaselined]) when [dropNeverBaseline] is set. No issue
 * left deletes [output]: a module without debt keeps no baseline.
 *
 * The union is of multisets: each issue (id, message, every location) is kept as many times as
 * the variant that reported it most. A finding in shared sources appears once per variant and
 * must stay one entry, but Lint can report one issue twice within a variant (two references on
 * one line), and a baseline one entry short fails `check` on code nobody touched.
 */
internal fun mergeLintBaselines(
    parts: List<File>,
    output: File,
    dropNeverBaseline: Boolean,
    extra: Set<String> = emptySet(),
) {
    val builder = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder()
    val exemplars = LinkedHashMap<String, Element>()
    val counts = HashMap<String, Int>()
    var format: String? = null
    for (part in parts) {
        val root = builder.parse(part).documentElement
        if (format == null && root.hasAttribute("format")) format = root.getAttribute("format")
        val issues = root.getElementsByTagName("issue")
        val perPart = (0 until issues.length).map { issues.item(it) as Element }
            .groupBy { issueIdentity(it) }
        for ((identity, same) in perPart) {
            exemplars.putIfAbsent(identity, same[0])
            counts[identity] = maxOf(counts[identity] ?: 0, same.size)
        }
    }
    if (exemplars.isEmpty()) {
        output.delete()
        return
    }
    val doc = builder.newDocument()
    val root = doc.appendChild(doc.createElement("issues")) as Element
    // `format` is the schema Lint reads back; its `by` (tool version) would churn on every bump.
    format?.let { root.setAttribute("format", it) }
    for ((identity, issue) in exemplars.entries.sortedBy { it.key }) {
        repeat(counts.getValue(identity)) { root.appendChild(doc.importNode(issue, true)) }
    }
    TransformerFactory.newInstance().newTransformer().apply {
        setOutputProperty(OutputKeys.INDENT, "yes")
    }.transform(DOMSource(doc), StreamResult(output))
    if (dropNeverBaseline) dropNeverBaselined(output, extra)
}

/** Id, message and every location in order: two findings may differ only in a secondary one. */
private fun issueIdentity(issue: Element): String {
    val locations = issue.getElementsByTagName("location")
    return (0 until locations.length).joinToString(
        separator = "|",
        prefix = "${issue.getAttribute("id")}\u001F${issue.getAttribute("message")}\u001F",
    ) {
        val location = locations.item(it) as Element
        "${location.getAttribute("file")}:${location.getAttribute("line")}:" +
            location.getAttribute("column")
    }
}

/** Why [file] must not be committed as it is, one fix per class of issue; `null` when it may. */
internal fun lintBaselineFailure(file: File, extra: Set<String> = emptySet()): String? {
    val ids = lintBaselineIssueIds(file).toSet()
    val builtIn = CRASH_CLASS + LINT_UPSTREAM_VERSION_IDS + TRANSLATION_GAP
    val declared = ids.intersect(extra - builtIn).sorted()
    val crash = ids.intersect(CRASH_CLASS).sorted()
    val upstream = ids.intersect(LINT_UPSTREAM_VERSION_IDS).sorted()
    val gaps = ids.intersect(TRANSLATION_GAP).sorted()
    if (listOf(crash, upstream, gaps, declared).all { it.isEmpty() }) return null
    return buildString {
        append("Lint baseline ").append(file).append(" hides issues a baseline must not hold:\n")
        if (crash.isNotEmpty()) {
            append("  - ").append(crash).append(": they fail at runtime on some devices or ")
            append("locales. Fix the code or resource (for NewApi: an SDK_INT check or a compat ")
            append("call), then delete the entries.\n")
        }
        if (upstream.isNotEmpty()) {
            append("  - ").append(upstream).append(": the message names upstream's newest ")
            append("version, so the entry stops matching when upstream releases. Delete the ")
            append("entries; set `<issue id=\"…\" severity=\"ignore\"/>` in lint.xml to silence ")
            append("them.\n")
        }
        if (declared.isNotEmpty()) {
            append("  - ").append(declared).append(": the project declared these never ")
            append("baselined (lintRulesNeverBaselined). Fix each finding, then delete the ")
            append("entries.\n")
        }
        if (gaps.isNotEmpty()) {
            append("  - ").append(gaps).append(": translate the string or mark it ")
            append("`translatable=\"false\"`, then delete the entries.\n")
        }
    }
}

