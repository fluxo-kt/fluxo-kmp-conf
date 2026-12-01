package fluxo.conf

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Produces Detekt config layers on demand, including after a clean with configuration caching.
 *
 * Library defaults precede consumer config. The work-note policy follows it.
 */
@CacheableTask
internal abstract class DetektConfigTask : DefaultTask() {

    @get:Input
    val hasLibraryDefaults: Boolean get() = libraryDefaults.isPresent

    @get:OutputFile
    @get:Optional
    abstract val libraryDefaults: RegularFileProperty

    @get:OutputFile
    abstract val workNotePolicy: RegularFileProperty

    @TaskAction
    fun write() {
        // Public declarations are expected in a published library.
        libraryDefaults.orNull?.asFile?.writeText(
            "libraries:\n  LibraryEntitiesShouldNotBePublic:\n    active: false\n",
        )
        // Keeping an open-work note must never make analysis fail.
        workNotePolicy.get().asFile.writeText("style:\n  ForbiddenComment:\n    active: false\n")
    }

    internal companion object {
        internal const val TASK_NAME = "fluxoDetektConfig"
    }
}
