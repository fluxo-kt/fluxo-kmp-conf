package fluxo.conf

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Produces Detekt config layers on demand, including after a clean with configuration caching.
 *
 * Rule pack defaults precede consumer config. The work-note policy follows it.
 */
@CacheableTask
internal abstract class DetektConfigTask : DefaultTask() {

    /** Settings of the rule packs FKC adds; Detekt fails on those of a pack it lacks. */
    @get:Input
    @get:Optional
    abstract val rulePackSettings: Property<String>

    @get:OutputFile
    @get:Optional
    abstract val rulePackDefaults: RegularFileProperty

    @get:OutputFile
    abstract val workNotePolicy: RegularFileProperty

    @TaskAction
    fun write() {
        rulePackDefaults.orNull?.asFile?.writeText(rulePackSettings.get())
        // Keeping an open-work note must never make analysis fail.
        workNotePolicy.get().asFile.writeText("style:\n  ForbiddenComment:\n    active: false\n")
    }

    internal companion object {
        internal const val TASK_NAME = "fluxoDetektConfig"
    }
}
