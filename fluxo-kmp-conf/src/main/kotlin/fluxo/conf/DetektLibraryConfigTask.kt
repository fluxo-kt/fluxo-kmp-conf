package fluxo.conf

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Writes the Detekt config fluxo puts first for a module that gets Detekt's `libraries` pack.
 *
 * Detekt's default config keeps `LibraryEntitiesShouldNotBePublic` active, which flags every
 * public declaration, so a published library got one finding per public API symbol and each
 * consumer had to switch it off or baseline it. Detekt merges config files so that a later file
 * wins (`CompositeConfig(next, previous)`), so this file goes first and any consumer config can
 * still turn the rule back on. A task output, not a file written while configuring: a
 * configuration-cache hit skips configuration, and after a clean the file would be missing.
 */
@CacheableTask
internal abstract class DetektLibraryConfigTask : DefaultTask() {

    @get:Input
    val content: String = CONTENT

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun write() {
        outputFile.get().asFile.writeText(content)
    }

    internal companion object {
        internal const val TASK_NAME = "fluxoDetektLibraryConfig"

        private const val CONTENT =
            "libraries:\n  LibraryEntitiesShouldNotBePublic:\n    active: false\n"
    }
}
