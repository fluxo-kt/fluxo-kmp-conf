package fluxo.conf.feat

import com.diffplug.gradle.spotless.FormatExtension
import com.diffplug.gradle.spotless.SpotlessExtension
import com.diffplug.gradle.spotless.SpotlessPlugin
import com.diffplug.spotless.SpotlessCache
import com.diffplug.spotless.kotlin.DiktatStep
import com.diffplug.spotless.kotlin.KtLintStep
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.impl.configureExtension
import fluxo.conf.impl.isRootProject
import fluxo.log.FluxoProblem
import fluxo.log.l
import fluxo.log.reportProblem
import fluxo.vc.v
import org.gradle.api.Project
import org.gradle.api.file.FileContents

// TODO: Git pre-commit hook
//  https://medium.com/@mmessell/apply-spotless-formatting-with-git-pre-commit-hook-1c484ea68c34
//  https://detekt.dev/docs/gettingstarted/git-pre-commit-hook

@Suppress("CyclomaticComplexMethod", "LongMethod")
internal fun Project.setupSpotless(
    ctx: FluxoKmpConfContext,
    enableDiktat: Boolean = false,
) {
    logger.l("setup Spotless")

    // The bundled Spotless is published as preferred, so an older one the consumer declares wins.
    // The formats below need Spotless 7.0+ API; before it, task creation failed with a
    // NoSuchMethodError, so Spotless is skipped there with one warning.
    val hasSpotless7Api = runCatching {
        FormatExtension::class.java.getMethod("leadingTabsToSpaces", Int::class.javaPrimitiveType)
    }.isSuccess
    if (!hasSpotless7Api) {
        if (ctx.firstInBuild("spotless-too-old")) {
            reportProblem(
                FluxoProblem.TOOL_TOO_OLD,
                "Spotless on the build classpath is older than 7.0, which FluxoKMPConf's " +
                    "formatting setup needs, so Spotless is not set up.",
                fix = "Declare Spotless 7.0 or newer, or remove your Spotless version to use " +
                    "the bundled one.",
            )
        }
        return
    }

    // SpotlessPlugin is always available in the classpath as it's a dependency.
    pluginManager.apply(SpotlessPlugin::class.java)

    // Predeclared steps must match the format steps exactly, or the configuration cache fails
    // ("Add a step with [ktlint-cli:<version>] into the `spotlessPredeclare` block").
    val ktlintVersion = ctx.libs.v("ktlint") ?: KtLintStep.defaultVersion()

    @Suppress("SpreadOperator", "MagicNumber")
    configureExtension<SpotlessExtension>("spotless") {
        // https://github.com/search?l=Kotlin&q=spotless+language%3AKotlin&type=Code
        // https://github.com/open-telemetry/opentelemetry-java-instrumentation/blob/c60d0a2/conventions/src/main/kotlin/otel.spotless-conventions.gradle.kts

        // optional: limit format enforcement to the files changed by this feature branch only
        // ratchetFrom = "origin/dev"

        // TODO: read base settings from .editorconfig ?

        // Excludes go into the target tree, so Gradle skips an excluded directory unread.
        // `targetExclude(String)` would build a second tree listing every file under `.gradle/`,
        // `build/` and `node_modules/` just to subtract it; Spotless 7 hashes that tree for the
        // configuration cache, which fails on Windows on Gradle's locked `checksums.lock`.
        // A FileCollection target also loses Spotless's own `.git`/build-dir excludes for `**/`
        // string targets, so SPOTLESS_EXCLUDED_DIRS repeats them.
        fun FormatExtension.targetTree(vararg includes: String) = target(
            fileTree(projectDir) {
                include(*includes)
                exclude(*SPOTLESS_EXCLUDED_DIRS)
                // Skipped unread, like the names above: Gradle asks about the directory first.
                exclude { it.isDirectory && isToolDirectory(it.name) }
            },
        )

        fun FormatExtension.defaultFormatSettings(numSpacesPerTab: Int = 4) {
            trimTrailingWhitespace()
            leadingTabsToSpaces(numSpacesPerTab)
            endWithNewline()
        }

        // Spotless rejects a path to a missing file, which failed `check` in every build without
        // a root `.editorconfig`; null keeps ktlint's own defaults.
        val editorConfig = isolated.rootProject.projectDirectory.file(".editorconfig")
        val editorConfigPath = editorConfig.asFile.takeIf { it.isFile }
        dropFormatterCachesOnEdit(providers.fileContents(editorConfig))
        kotlin {
            targetTree("**/*.kt", "**/*.kts")

            // TODO: Use ktlint directly?
            // https://github.com/search?q=setEditorConfigPath+path%3A*.kt&type=code
            try {
                ktlint(ktlintVersion)
            } catch (e: Throwable) {
                logger.warn("ktlint version error: $e", e)
                ktlint()
            }.setEditorConfigPath(editorConfigPath)

            if (enableDiktat) {
                try {
                    val v = ctx.libs.v("diktat") ?: DiktatStep.defaultVersionDiktat()
                    diktat(v)
                } catch (e: Throwable) {
                    logger.warn("diktat version error: $e", e)
                    diktat()
                }
            }

            // TODO: Licenses
            // licenseHeader("/* (C)$YEAR */")
        }
        kotlinGradle {
            try {
                ktlint(ktlintVersion)
            } catch (e: Throwable) {
                logger.warn("ktlint version error: $e", e)
                ktlint()
            }.setEditorConfigPath(editorConfigPath)

            if (enableDiktat) {
                try {
                    val v = ctx.libs.v("diktat") ?: DiktatStep.defaultVersionDiktat()
                    diktat(v)
                } catch (e: Throwable) {
                    logger.warn("diktat version error: $e", e)
                    diktat()
                }
            }
        }

        // TODO: Only if java plugin is enabled?
        java {
            targetTree("**/*.java")
            googleJavaFormat().aosp()
            defaultFormatSettings()
        }

        json {
            targetTree("**/*.json")
            gson().indentWithSpaces(2).sortByKeys()
        }
        format("misc") {
            targetTree(
                "**/*.css",
                "**/*.dockerfile",
                "**/*.gradle",
                "**/*.htm",
                "**/*.html",
                "**/*.md",
                "**/*.pro",
                "**/*.sh",
                "**/*.xml",
                "**/*.yml",
                "**/gradle.properties",
                "*.md",
                "*.yml",
                ".dockerignore",
                ".editorconfig",
                ".gitattributes",
                ".gitconfig",
                ".gitignore",
            )
            defaultFormatSettings(numSpacesPerTab = 2)
        }

        // TODO: Freshmark
        // https://github.com/diffplug/spotless/tree/main/plugin-gradle#freshmark
        // https://github.com/diffplug/freshmark
    }

    // Only for a consumer who predeclares formatters: Spotless then refuses, in every module, any
    // formatter missing from that root block, so FKC's own must be in it. FKC never turns
    // predeclaring on itself. Spotless resolves the predeclared jars while Gradle stores the
    // root's helper task in the configuration cache, and a module's Spotless task stored earlier
    // finds none and fails the build ("Add a step with […] into the `spotlessPredeclare` block").
    // It also ties every module's task to a root task, which Isolated Projects forbid. Without it
    // each module resolves its formatters from its own repositories.
    // Both signs are needed: Spotless 7.2 always has the task and creates the block only when
    // predeclaring is on, and Spotless 8.10 does the reverse.
    val predeclares = extensions.findByName(SPOTLESS_PREDECLARE_EXT) != null &&
        tasks.names.any { it.startsWith(SPOTLESS_PREDECLARED_TASK) }
    if (isRootProject && predeclares) {
        configureExtension<SpotlessExtension>(SPOTLESS_PREDECLARE_EXT) {
            kotlin {
                if (runCatching { ktlint(ktlintVersion) }.isFailure) ktlint()
                if (enableDiktat) {
                    diktat()
                }
            }
            kotlinGradle {
                if (runCatching { ktlint(ktlintVersion) }.isFailure) ktlint()
                if (enableDiktat) {
                    diktat()
                }
            }
            java {
                googleJavaFormat()
            }
            json {
                gson()
            }
            yaml {
                jackson()
            }
            format("markdown") {
                prettier()
            }
        }
    }
}

/**
 * Makes an `.editorconfig` edit reach the next build. ktlint keeps the parsed file in a static
 * field, and Spotless keeps ktlint's class loader for the life of the Gradle daemon, so without
 * dropping that loader even a new configuration formats by the old rules. `clearOnce` does
 * nothing while the content is unchanged. Reading the content here also makes it an input of the
 * configuration cache, whichever way the consumer's Spotless reads the file.
 */
private fun dropFormatterCachesOnEdit(editorConfig: FileContents) {
    SpotlessCache.clearOnce(editorConfig.asText.getOrElse(""))
}

// No trailing slash: the pattern then matches the directory itself, so the walk prunes it
// instead of listing its content.
private val SPOTLESS_EXCLUDED_DIRS = arrayOf(
    "**/_",
    "**/build",
    "**/generated",
    "**/node_modules",
    "**/resources",
)

private const val SPOTLESS_PREDECLARE_EXT = "spotlessPredeclare"

/**
 * Registered on the root: by newer Spotless once a consumer predeclares formatters, by older ones
 * always. It gets a suffix when a composite build holds two copies of Spotless.
 *
 * @see com.diffplug.gradle.spotless.RegisterDependenciesTask
 */
private const val SPOTLESS_PREDECLARED_TASK = "spotlessInternalRegisterDependencies"

/**
 * Tools keep their state in dot-directories (`.gradle`, `.idea`, an editor's or an agent's own),
 * usually git-ignored, and any of them may write a file `check` would then fail on. No list of
 * their names stays complete, so all are skipped but those holding a project's CI configuration.
 *
 * Kotlin 2.4.20+ also generates Swift packages into `.swiftpm-locks` on macOS: with the
 * configuration cache off, Gradle fails a Spotless task that reads where another project's task
 * writes ("Current thread does not hold the state lock for project").
 */
private fun isToolDirectory(name: String) = name.startsWith(".") && name !in CI_CONFIG_DIRS

private val CI_CONFIG_DIRS = setOf(".github", ".gitlab", ".circleci")
