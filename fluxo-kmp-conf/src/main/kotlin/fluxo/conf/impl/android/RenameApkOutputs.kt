package fluxo.conf.impl.android

import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.BuiltArtifact
import com.android.build.api.variant.VariantOutputConfiguration.OutputType
import fluxo.conf.impl.registerCompat
import fluxo.conf.impl.the
import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.gradle.workers.WorkAction
import org.gradle.workers.WorkParameters
import org.gradle.workers.WorkerExecutor

/**
 * Names every APK `{applicationId}-{versionName}-{versionCode}[-split].apk`, so a file copied
 * out of `build/` still says which app, release and split it is (AGP's `app-release.apk` doesn't).
 *
 * Through AGP's artifact API (`toTransformMany` on [SingleArtifact.APK]), so install, bundle and
 * signing tasks consume the renamed files; the version comes from each built artifact, which is
 * exact per variant and per split.
 */
internal fun Project.renameApkOutputs() {
    the(ApplicationAndroidComponentsExtension::class).onVariants { variant ->
        val name = "rename${variant.name.replaceFirstChar(Char::titlecase)}ApkOutputs"
        val task = tasks.registerCompat<RenameApkOutputsTask>(name) {
            applicationId.set(variant.applicationId)
        }
        val request = variant.artifacts.use(task)
            .wiredWithDirectories(
                RenameApkOutputsTask::inputApkDirectory,
                RenameApkOutputsTask::outputApkDirectory,
            )
            .toTransformMany(SingleArtifact.APK)
        task.configure { transformationRequest.set(request) }
    }
}

// Caching would be unsound and no cheaper: the AGP transformation request that decides the output
// names is not a tracked input, and restoring the cached APKs costs as much as copying them.
@DisableCachingByDefault(because = "Copies APKs; a cache entry would cost as much as the copy")
internal abstract class RenameApkOutputsTask @Inject constructor(
    private val workers: WorkerExecutor,
) : DefaultTask() {

    @get:Input
    abstract val applicationId: Property<String>

    @get:Internal
    abstract val transformationRequest:
        Property<ArtifactTransformationRequest<RenameApkOutputsTask>>

    // Relative: AGP finds each APK through output-metadata.json by its name inside this directory.
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputApkDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputApkDirectory: DirectoryProperty

    @TaskAction
    fun rename() {
        deleteStaleApks()
        val appId = applicationId.get()
        val outDir = outputApkDirectory.get().asFile
        transformationRequest.get().submit(
            this,
            workers.noIsolation(),
            RenameApkWorkAction::class.java,
        ) { artifact, _, parameters ->
            val renamed = outDir.resolve(apkFileName(appId, artifact))
            parameters.inputApkFile.set(File(artifact.outputFile))
            parameters.outputApkFile.set(renamed)
            renamed
        }
    }

    /** A variant's output dir keeps APKs of earlier version names unless they're removed. */
    private fun deleteStaleApks() {
        val input = inputApkDirectory.get().asFile.toPath().normalize()
        val output = outputApkDirectory.get().asFile.toPath().normalize()
        if (input == output) return
        output.toFile().listFiles()?.forEach { file ->
            if (file.isFile && (file.extension == "apk" || file.name.endsWith(".apk.idsig"))) {
                file.delete()
            }
        }
    }
}

internal interface RenameApkParameters : WorkParameters {
    val inputApkFile: RegularFileProperty
    val outputApkFile: RegularFileProperty
}

internal abstract class RenameApkWorkAction : WorkAction<RenameApkParameters> {
    override fun execute() {
        val input = parameters.inputApkFile.get().asFile
        val output = parameters.outputApkFile.get().asFile
        output.parentFile.mkdirs()
        input.copyTo(output, overwrite = true)
        // An APK Signature Scheme v4 file must keep its APK's name for incremental installs.
        val idsig = input.resolveSibling("${input.name}.idsig")
        if (idsig.isFile) {
            idsig.copyTo(output.resolveSibling("${output.name}.idsig"), overwrite = true)
        }
    }
}

private fun apkFileName(applicationId: String, artifact: BuiltArtifact): String = buildString {
    append(applicationId)
    // A version name is free text ("2.0 beta", "1.0/rc"): unsafe characters would break the path.
    artifact.versionName?.takeIf { it.isNotEmpty() }?.let { append('-').append(safe(it)) }
    artifact.versionCode?.let { append('-').append(it) }
    when (artifact.outputType) {
        OutputType.SINGLE -> {}

        OutputType.UNIVERSAL -> append("-universal")

        OutputType.ONE_OF_MANY ->
            artifact.filters
                .sortedBy { "${it.filterType}:${it.identifier}" }
                .forEach { f ->
                    append('-').append(f.filterType.name.lowercase())
                    append('-').append(safe(f.identifier))
                }
    }
    append(".apk")
}

private fun safe(value: String): String =
    value.map { if (it.isLetterOrDigit() || it in SAFE_PUNCTUATION) it else '_' }.joinToString("")

private const val SAFE_PUNCTUATION = "._-"
