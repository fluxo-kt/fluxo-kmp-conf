package fluxo.conf.impl.android

import com.android.build.api.dsl.CommonExtension
import fluxo.log.w
import org.gradle.api.Project

/**
 * Development docs (agent guides, readmes) never serve an Android module's users.
 *
 * Java-resource packaging excludes don't reach Android resources or assets, which AAPT reads
 * from its own ignore list; an `AGENTS.md` in `src/main/res` would otherwise be fed to the
 * resource merger. Host unit tests keep them: neither list touches the test classpath.
 */
internal val DEVELOPMENT_DOC_FILES = listOf("AGENTS.md", "CLAUDE.md", "README.md", "readme.md")

/**
 * Adds [DEVELOPMENT_DOC_FILES] to AAPT's ignore list.
 *
 * Any explicit ignore pattern replaces AAPT's defaults (hidden files, VCS dirs, `*~`), so an
 * empty list is first filled with AGP's own defaults, read from the consumer's AGP. That class
 * lives in AGP's runtime-only `sdk-common`, so it's loaded through the extension's class loader;
 * when that fails the list stays untouched (docs may then reach the merger) and a warning says so,
 * since a hand-kept copy of the defaults would rot with every AGP release.
 */
internal fun CommonExtension.ignoreDevelopmentDocs(project: Project) {
    val patterns = androidResources.ignoreAssetsPatterns
    if (patterns.isEmpty()) {
        val defaults = agpDefaultAaptIgnore(javaClass.classLoader, project)
        if (defaults == null) {
            project.logger.w(
                "Android: AGP's default AAPT ignore patterns can't be read, so development " +
                    "docs (${DEVELOPMENT_DOC_FILES.joinToString()}) in res/assets aren't " +
                    "excluded. Set androidResources.ignoreAssetsPatterns in android {} to " +
                    "exclude them.",
            )
            return
        }
        patterns += defaults
    }
    patterns += DEVELOPMENT_DOC_FILES.map { "!<file>$it" }
}

@Suppress("TooGenericExceptionCaught")
private fun agpDefaultAaptIgnore(loader: ClassLoader?, project: Project): List<String>? = try {
    val pkg = "com.android.ide.common.resources"
    val ignoreClass = Class.forName("$pkg.AndroidAaptIgnore", false, loader)
    // ANDROID_AAPT_IGNORE overrides the defaults in AGP itself; honour it the same way.
    val env = project.providers.environmentVariable("ANDROID_AAPT_IGNORE").orNull
    val ignore = ignoreClass.getConstructor(String::class.java).newInstance(env)
    val filter = Class.forName("$pkg.PatternBasedFileFilter", false, loader)
        .getConstructor(ignoreClass).newInstance(ignore)
    (filter.javaClass.getMethod("getAaptStyleIgnoredPattern").invoke(filter) as String)
        .split(':')
        .filter { it.isNotEmpty() }
} catch (e: Exception) {
    project.logger.debug("AGP default AAPT ignore lookup failed", e)
    null
} catch (e: LinkageError) {
    project.logger.debug("AGP default AAPT ignore lookup failed", e)
    null
}
