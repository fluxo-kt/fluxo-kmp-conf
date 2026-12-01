package fluxo.conf

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Writes the Detekt defaults before consumer config on both engine versions.
 *
 * A task output keeps the file available on configuration-cache hits after a clean.
 */
@CacheableTask
internal abstract class DetektDefaultsTask : DefaultTask() {

    @get:Input
    abstract val hasLibrariesRules: Property<Boolean>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun write() {
        val content = buildString {
            // Work markers record open issues. Their presence must never fail a build.
            append("style:\n  ForbiddenComment:\n    active: false\n")
            if (hasLibrariesRules.get()) {
                // Public declarations are expected in a published library.
                append("libraries:\n  LibraryEntitiesShouldNotBePublic:\n    active: false\n")
            }
        }
        outputFile.get().asFile.writeText(content)
    }

    internal companion object {
        internal const val TASK_NAME = "fluxoDetektDefaults"
    }
}
