package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import java.io.File
import java.util.concurrent.ConcurrentSkipListMap
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.work.DisableCachingByDefault

/**
 * Copies one module's SARIF reports of one tool into a folder the root's [MergeSarifTask] knows.
 *
 * Why a task between the two: only the module can list its Lint and Detekt tasks, since plugins
 * create them late and skipped variants must stay out, and only the root may change its own merge
 * task. The folder and this task's path are plain values both sides can know up front.
 */
@DisableCachingByDefault(because = "Only copies files")
internal abstract class CollectSarifReportsTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val input: ConfigurableFileCollection

    /** @see MergeSarifTask.strictInput */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val strictInput: ConfigurableFileCollection

    /** @see MergeSarifTask.playPermissionInput */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val playPermissionInput: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun collect() {
        val root = output.get().asFile
        root.deleteRecursively()
        root.mkdirs()
        copyInto(File(root, REPORTS_DIR), input)
        copyInto(File(root, STRICT_REPORTS_DIR), strictInput)
        copyInto(File(root, PLAY_REPORTS_DIR), playPermissionInput)
    }

    /** Numbered, because two tasks of one module can name their report files the same. */
    private fun copyInto(dir: File, reports: ConfigurableFileCollection) {
        reports.files.filter { it.isFile }.forEachIndexed { i, file ->
            file.copyTo(File(dir, "$i-${file.name}"))
        }
    }
}

/** What the modules contribute to one merged root report ([MergeSarifTask]). */
internal class MergedReportSources {
    /**
     * Path of each module's [CollectSarifReportsTask] → its output folder: a provider, so a build
     * directory the module sets later still counts.
     */
    val collected = ConcurrentSkipListMap<String, Provider<Directory>>()

    /** Each baseline file the root judges → the rules it must not hold. */
    val baselineRules = ConcurrentSkipListMap<String, List<String>>()
}

/** `null` when verification is off: the root then has no merged report to contribute to. */
internal fun Project.registerSarifCollector(
    name: String,
    ctx: FluxoKmpConfContext,
    sources: MergedReportSources,
): TaskProvider<CollectSarifReportsTask>? {
    if (ctx.testsDisabled) return null
    val dir = layout.buildDirectory.dir("fluxo/sarif/$name")
    val task = tasks.register(name, CollectSarifReportsTask::class.java) {
        description = "Hands this module's reports to the root's merged one (FluxoKMPConf task)."
        output.set(dir)
    }
    sources.collected[absoluteProjectPath(name)] = dir
    return task
}

/** Makes this root task read what every module collected, and run after they have. */
internal fun MergeSarifTask.readFrom(sources: MergedReportSources) {
    val project = project
    fun reports(dirName: String) = project.objects.fileCollection()
        .from(project.provider { sources.collected.values.map { it.get().dir(dirName) } })
        .asFileTree
    // Providers, evaluated while the task graph is built: modules configure after the root.
    dependsOn(project.provider { sources.collected.keys.toList() })
    input.from(reports(REPORTS_DIR))
    strictInput.from(reports(STRICT_REPORTS_DIR))
    playPermissionInput.from(reports(PLAY_REPORTS_DIR))
}

private const val REPORTS_DIR = "reports"
private const val STRICT_REPORTS_DIR = "strict"
private const val PLAY_REPORTS_DIR = "play"
