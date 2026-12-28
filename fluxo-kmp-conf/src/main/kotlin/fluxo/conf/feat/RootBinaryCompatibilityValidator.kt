package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.dsl.BinaryCompatibilityValidatorConfig
import fluxo.log.FluxoProblem
import fluxo.log.reportProblem
import kotlinx.validation.ApiValidationExtension
import org.gradle.api.Project

/** BCV applied in the root sets up every other module itself, without applying BCV to it. */
internal fun Project.isCheckedByRootBcv(ctx: FluxoKmpConfContext): Boolean =
    ctx.build.rootAppliesBcv && !pluginManager.hasPlugin(KOTLINX_BCV_PLUGIN_ID)

/** BCV in the root reads one `apiValidation {}` block for all modules: the root's own. */
internal fun Project.warnAboutSettingsRootBcvIgnores(
    config: BinaryCompatibilityValidatorConfig?,
    ctx: FluxoKmpConfContext,
) {
    if (config == null) return
    val defaults = BinaryCompatibilityValidatorConfig()
    val ignored = listOfNotNull(
        "ignoredPackages".takeIf { config.ignoredPackages != defaults.ignoredPackages },
        "nonPublicMarkers".takeIf { config.nonPublicMarkers != defaults.nonPublicMarkers },
        "ignoredClasses".takeIf { config.ignoredClasses != defaults.ignoredClasses },
        "klibValidationEnabled".takeIf { !config.klibValidationEnabled },
        "klibSignatureVersion".takeIf { config.klibSignatureVersion != null },
    ).joinToString()
    // Modules inherit these settings, so one place to fix would otherwise warn in each of them.
    if (ignored.isEmpty() || !ctx.build.firstInBuild("root-bcv-ignores:$ignored")) return
    reportProblem(
        FluxoProblem.SETUP_STEP_SKIPPED,
        "FluxoKMPConf's `apiValidation { }` settings have no effect in '$path': $ignored. The " +
            "root project applies BCV, which checks every module with the root's own settings.",
        fix = "Set them in the `apiValidation { }` block of the root build script, or remove " +
            "BCV from the root to use the API checks of Kotlin 2.2+.",
    )
}

/** Modules decide by it whether BCV already checks them. */
internal fun FluxoKmpConfContext.recordRootBinaryCompatibilityValidator() =
    project.pluginManager.withPlugin(KOTLINX_BCV_PLUGIN_ID) {
        build.rootAppliesBcv = true
        // The root script sets it after applying BCV; modules are evaluated after the root.
        project.afterEvaluate {
            build.rootDisablesBcv =
                extensions.getByType(ApiValidationExtension::class.java).validationDisabled
        }
    }
