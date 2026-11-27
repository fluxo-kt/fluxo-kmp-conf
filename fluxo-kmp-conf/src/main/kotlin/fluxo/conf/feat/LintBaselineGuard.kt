package fluxo.conf.feat

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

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

/**
 * Fails `check` when the module's Lint baseline holds an issue that must be fixed rather than
 * accepted ([lintBaselineFailure]). A module without a baseline passes.
 */
@DisableCachingByDefault(because = "Parsing one small XML file costs less than a cache lookup")
internal abstract class VerifyLintBaselineTask : DefaultTask() {

    /** The module's baseline; a file collection, so a missing one is an empty input. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val baseline: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        val file = baseline.files.singleOrNull { it.isFile } ?: return
        lintBaselineFailure(file)?.let { throw GradleException(it) }
    }

    internal companion object {
        internal const val NAME = "verifyLintBaseline"
    }
}
