package fluxo.conf.feat

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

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
private val UPSTREAM_VERSION = setOf(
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
internal fun dropNeverBaselined(file: File) {
    if (!file.isFile) return
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }
    val doc = factory.newDocumentBuilder().parse(file)
    val issues = doc.getElementsByTagName("issue")
    val dropped = (0 until issues.length).map { issues.item(it) }
        .filter { it.attributes.getNamedItem("id").nodeValue in CRASH_CLASS + TRANSLATION_GAP }
    dropped.forEach { it.parentNode.removeChild(it) }
    when {
        dropped.isEmpty() -> Unit

        doc.getElementsByTagName("issue").length == 0 -> file.delete()

        else -> TransformerFactory.newInstance().newTransformer()
            .transform(DOMSource(doc), StreamResult(file))
    }
}

/** Why [file] must not be committed as it is, one fix per class of issue; `null` when it may. */
internal fun lintBaselineFailure(file: File): String? {
    val ids = lintBaselineIssueIds(file).toSet()
    val crash = ids.intersect(CRASH_CLASS).sorted()
    val upstream = ids.intersect(UPSTREAM_VERSION).sorted()
    val gaps = ids.intersect(TRANSLATION_GAP).sorted()
    if (crash.isEmpty() && upstream.isEmpty() && gaps.isEmpty()) return null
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
        if (gaps.isNotEmpty()) {
            append("  - ").append(gaps).append(": translate the string or mark it ")
            append("`translatable=\"false\"`, then delete the entries.\n")
        }
    }
}

