package fluxo.conf.impl.android

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import fluxo.conf.feat.CollectSarifReportsTask
import fluxo.conf.feat.PlayDeclaredPermissionsTask
import org.gradle.api.Project
import org.gradle.api.tasks.TaskProvider

/**
 * Registers [PlayDeclaredPermissionsTask] for each non-debuggable variant of an app module and
 * feeds its report to the root verdict ([lintReports]) and `check`.
 *
 * Non-debuggable variants, not the verified ones: Play only receives non-debuggable builds, whose
 * merged manifest can differ from debug's (debug-only SDKs add permissions, release-only ones add
 * others), and `noVerificationBuildTypes` exists to skip compiling, which a manifest merge needs
 * none of. Debuggability is read from the DSL, as the variant API doesn't expose it on every
 * supported AGP.
 */
internal fun Project.setupPlayPermissionsCheck(
    declared: Set<String>,
    lintReports: TaskProvider<CollectSarifReportsTask>?,
) {
    val components = extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
        ?: return
    val debuggable = HashSet<String>()
    components.finalizeDsl { dsl: ApplicationExtension ->
        dsl.buildTypes.filter { it.isDebuggable }.mapTo(debuggable) { it.name }
    }
    components.onVariants { variant ->
        if (variant.buildType in debuggable) return@onVariants
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val task = tasks.register(
            "verifyPlayPermissions$name",
            PlayDeclaredPermissionsTask::class.java,
        ) {
            group = "verification"
            description = "Fails the build for permissions Play accepts only when declared."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            this.declared.set(declared)
            report.set(layout.buildDirectory.file("reports/play/permissions$name.sarif"))
        }
        tasks.named("check").configure { dependsOn(task) }
        lintReports?.configure {
            input.from(task.flatMap { it.report })
            playPermissionInput.from(task.flatMap { it.report })
        }
    }
}
