package fluxo.conf.pub

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.dsl.FluxoPublicationConfig
import fluxo.conf.impl.withType
import fluxo.log.logDecision
import fluxo.log.w
import java.io.File
import java.util.concurrent.Callable
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.bundling.Zip

/*
 * Most licenses (MIT, BSD, Apache) require their text in every copy, and a published archive is a
 * copy. So the project's own license files go into every archive a module publishes, and the POM
 * names the license those files hold.
 *
 * Keep this file free of Kotlin Gradle plugin types: unit tests load it without that plugin.
 */

/**
 * The entries fluxo writes to `META-INF`. Only these two: the Android Gradle plugin leaves exactly
 * them out of an APK, while any other name present in two libraries fails the app's packaging.
 */
private val LICENSE_ENTRIES = listOf("LICENSE", "NOTICE")

private val LICENSE_FILE_SUFFIXES = listOf("", ".txt", ".md")

/** Published archives. JVM and JS ones are `Jar` tasks, native klibs and AARs plain `Zip` tasks. */
private val PUBLISHED_ARCHIVE_EXTENSIONS = setOf("jar", "klib", "aar")

internal const val APACHE_LICENSE_NAME = "The Apache License, Version 2.0"
internal const val APACHE_LICENSE_URL = "https://www.apache.org/licenses/LICENSE-2.0.txt"

private val APACHE_2 = Regex("""Apache License,?\s+Version 2\.0""", RegexOption.IGNORE_CASE)
private val UNPACKED_LICENSE_FILE = Regex("""LICEN[SC]E[-_].+""", RegexOption.IGNORE_CASE)
private val LICENSE_WORD = Regex("""\blicen[sc]e\b""", RegexOption.IGNORE_CASE)
private val LICENSE_VERSION_LINE = Regex("""version \d.*""", RegexOption.IGNORE_CASE)

/** A title is one short line; anything longer is already the license's text. */
private const val MAX_TITLE_LENGTH = 100

/** Enough for a title or the short Apache notice many projects keep as their whole `LICENSE`. */
private const val LICENSE_HEAD_LINES = 30


/** Entry name to file, the module's own file before the root project's. */
internal fun findLicenseFiles(moduleDir: File, rootDir: File): Map<String, File> =
    LICENSE_ENTRIES.mapNotNull { entry ->
        listOf(moduleDir, rootDir)
            .flatMap { dir -> LICENSE_FILE_SUFFIXES.map { dir.resolve(entry + it) } }
            .firstOrNull(File::isFile)
            ?.let { entry to it }
    }.toMap()

/**
 * License files of [dir] that no archive gets because of their name (`LICENSE-APACHE`). Templates
 * for source headers (`LICENSE_HEADER`) are no license texts.
 */
internal fun findUnpackedLicenseFiles(dir: File): List<String> = dir.list().orEmpty()
    .filter { name ->
        UNPACKED_LICENSE_FILE.matches(name) && !name.contains("header", ignoreCase = true)
    }
    .sorted()

/**
 * Reads the folder outside the configuration cache's own tracking: listed directly, every new file
 * in the root project (`build` on the first run) would discard the cache. Gradle runs this again on
 * each build and discards the cache only when the names it returns change.
 */
internal abstract class UnpackedLicenseFiles :
    ValueSource<List<String>, UnpackedLicenseFiles.Parameters> {

    internal interface Parameters : ValueSourceParameters {
        val dir: DirectoryProperty
    }

    override fun obtain(): List<String> = findUnpackedLicenseFiles(parameters.dir.get().asFile)
}

/**
 * The license's name as its own text states it, or `null` when the text starts without one.
 * The Apache license gets the name Maven Central's documentation gives it.
 */
internal fun licenseNameIn(text: String): String? {
    val head = text.lineSequence()
        .map { line -> line.trim { it.isWhitespace() || it in "#*=" } }
        .filter(String::isNotEmpty)
        .take(LICENSE_HEAD_LINES)
        .toList()
    val title = head.firstOrNull()?.takeIf {
        it.length <= MAX_TITLE_LENGTH &&
            LICENSE_WORD.containsMatchIn(it) &&
            !it.startsWith("Copyright", ignoreCase = true) &&
            !it.startsWith("Licensed", ignoreCase = true)
    }
    val isApacheTitle = title == null || title.startsWith("Apache License", ignoreCase = true)
    if (isApacheTitle && APACHE_2.containsMatchIn(head.joinToString(" "))) {
        return APACHE_LICENSE_NAME
    }
    // GPL-style licenses give the version on the line below the title.
    val version = head.getOrNull(1)?.takeIf(LICENSE_VERSION_LINE::matches)
    return listOfNotNull(title, version).joinToString(", ").ifEmpty { null }
}

/**
 * Fills the license fields the build left unset. [licenseText] and [licenseLink] are the project's
 * own license file; without one, a build that names no license gets Apache 2.0.
 */
internal fun FluxoPublicationConfig.withLicenseDefaults(
    licenseText: String?,
    licenseLink: String?,
): FluxoPublicationConfig {
    val name = licenseName
        ?: licenseText?.let { licenseNameIn(it) ?: "See the LICENSE file" }
        ?: APACHE_LICENSE_NAME
    val url = licenseUrl
        ?: APACHE_LICENSE_URL.takeIf { APACHE_2.containsMatchIn(name) }
        ?: licenseLink
    return copy(licenseName = name, licenseUrl = url)
}

/**
 * Packs the project's license files into every archive [project] publishes and returns [config]
 * with the POM's license filled from them.
 */
internal fun FluxoKmpConfContext.setupLicense(
    project: Project,
    config: FluxoPublicationConfig,
    githubProject: String?,
): FluxoPublicationConfig {
    val rootDir = project.isolated.rootProject.projectDirectory.asFile
    val files = findLicenseFiles(project.projectDir, rootDir)
    val license = files["LICENSE"]
    val licensePath = license?.relativeTo(rootDir)?.invariantSeparatorsPath

    val result = config.withLicenseDefaults(
        licenseText = license?.let {
            val file = project.layout.projectDirectory.file(it.path)
            project.providers.fileContents(file).asText.get()
        },
        licenseLink = githubProject?.takeIf { licensePath != null }
            ?.let { "https://github.com/$it/blob/${config.scmTag}/$licensePath" },
    )
    if (config.licenseName == null) {
        logDecision(
            project,
            setting = "publicationConfig.licenseName",
            value = result.licenseName,
            reason = licensePath?.let { "read from $it" } ?: "no LICENSE file",
            howToChange = "set it in `publicationConfig { }`",
        )
    }
    if (config.includeLicenseFiles && files.isNotEmpty()) {
        logDecision(
            project,
            setting = "license files in published archives",
            value = files.values.joinToString { it.relativeTo(rootDir).invariantSeparatorsPath },
            reason = "most licenses require their text in every copy",
            howToChange = "`publicationConfig { includeLicenseFiles = false }` turns it off",
        )
        project.packLicenseFiles(files)
    }
    if (config.includeLicenseFiles && firstInBuild("unpacked-licenses")) {
        project.warnAboutUnpackedLicenseFiles()
    }
    return result
}

private fun Project.warnAboutUnpackedLicenseFiles() {
    val rootDir = isolated.rootProject.projectDirectory
    val unpacked = providers.of(UnpackedLicenseFiles::class.java) {
        parameters.dir.set(rootDir)
    }.get()
    if (unpacked.isNotEmpty()) {
        logger.w(
            "$unpacked in the root project are not packed into the published archives: only " +
                "LICENSE and NOTICE are, because an Android app fails when two libraries hold " +
                "the same other file in META-INF. Put the main license into LICENSE and the " +
                "text of the others into NOTICE, or pack them yourself and set " +
                "`publicationConfig { includeLicenseFiles = false }`.",
        )
    }
}

private fun Project.packLicenseFiles(files: Map<String, File>) {
    val paths = files.keys.map { "META-INF/$it" }
    val own = files.values.toList()
    tasks.withType<Zip>().configureEach {
        val extension = archiveExtension
        for ((entry, file) in files) {
            // Lazy: Kotlin and AGP set the extension after this runs.
            val ifPublished = Callable {
                if (extension.orNull in PUBLISHED_ARCHIVE_EXTENSIONS) listOf(file) else emptyList()
            }
            from(ifPublished) {
                into("META-INF")
                rename { entry }
                // The build may already have packed one in `metaInf { }`, which is copied first.
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            }
        }
        // The build may also pack the same files itself after fluxo: an identical copy is left out.
        // Compared by content, because a `rename` of the build's own `from` runs after this.
        eachFile {
            if (own.any { it.length() == size && it.readBytes().contentEquals(file.readBytes()) }) {
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            } else if (path in paths && duplicatesStrategy == DuplicatesStrategy.INCLUDE) {
                // A fat jar keeps the licenses of the libraries inside it. Setting the default
                // value matters: Gradle fails on a duplicate whose strategy nobody set.
                duplicatesStrategy = DuplicatesStrategy.INCLUDE
            }
        }
    }
}
