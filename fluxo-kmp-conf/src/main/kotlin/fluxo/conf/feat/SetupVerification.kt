@file:Suppress("ktPropBy", "UnstableApiUsage")

package fluxo.conf.feat

import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.HasUnitTestBuilder
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.deps.onceOwnPluginsAreApplied
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.android.ANDROID_APP_PLUGIN_ID
import fluxo.conf.impl.android.ANDROID_LIB_PLUGIN_ID
import fluxo.conf.impl.android.hasAndroidKmpLibPlugin
import fluxo.conf.impl.android.hasAndroidLibPlugin
import fluxo.conf.impl.android.setupPlayPermissionsCheck
import fluxo.conf.impl.android.withKmpAndroidLibPlugin
import fluxo.conf.impl.isRootProject
import fluxo.conf.impl.namedCompat
import fluxo.conf.impl.withAnyPlugin
import fluxo.log.FluxoProblem
import fluxo.log.reportProblem
import org.gradle.api.Project
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME

// TODO: Test separate ktlint setup with gradle plugin

internal fun FluxoKmpConfContext.setupVerificationRoot() {
    val mergeLint = registerLintMergeRootTask()
    val mergeDetekt = registerDetektMergeRootTask()
    project.tasks.namedCompat { it == CHECK_TASK_NAME }
        .configureEach { dependsOn(mergeDetekt, mergeLint) }
}

internal fun Project.setupVerification(conf: FluxoConfigurationExtensionImpl) {
    val ctx = conf.ctx
    val testsDisabled = !conf.setupVerification || ctx.testsDisabled

    val ignoredBuildTypes = conf.noVerificationBuildTypes
    val ignoredFlavors = conf.noVerificationFlavors
    if (conf.enableDetekt) {
        setupDetekt(conf, ignoredBuildTypes, ignoredFlavors, testsDisabled)
    }
    warnOnModuleDetektConfigThatNeverRuns(conf)

    setupAndroidVerification(conf, testsDisabled)

    // Its own opt-in, so it must work without `setupVerification`: set alone, it'd do nothing.
    val isJvm = conf.mode == ConfigurationType.KOTLIN_JVM
    if (!ctx.testsDisabled && conf.verifyAndroidApiFloor && isJvm) {
        setupAndroidApiFloorLint(conf)
    }

    warnOnAndroidApiFloorThatNeverRuns(conf)

    if (testsDisabled) {
        return
    }

    if (!isRootProject && conf.enableSpotless) {
        setupSpotless(ctx)
    }

    when (conf.mode) {
        ConfigurationType.KOTLIN_MULTIPLATFORM,
        ConfigurationType.KOTLIN_JVM,
        ConfigurationType.GRADLE_PLUGIN,
        ConfigurationType.IDEA_PLUGIN,
        -> {
            val enableGenericAndroidLint = conf.enableGenericAndroidLint

            // If KMP has an Android target, Lint will be setup by the Android plugin.
            val isNotKmpWithAndroid = conf.mode != ConfigurationType.KOTLIN_MULTIPLATFORM ||
                !conf.ctx.isTargetEnabled(KmpTargetCode.ANDROID)

            // FIXME: Setup Android Lint for non-Android targets in KMP
            if (enableGenericAndroidLint && isNotKmpWithAndroid) {
                setupAndroidLintPluginWithNoAndroid(conf)
            }
        }

        else -> {
            // Do nothing
        }
    }
}

private fun Project.setupAndroidVerification(
    conf: FluxoConfigurationExtensionImpl,
    testsDisabled: Boolean,
) {
    val ctx = conf.ctx
    val ignoredBuildTypes = conf.noVerificationBuildTypes
    val ignoredFlavors = conf.noVerificationFlavors
    // The AGP-9 KMP+Android plugin (`com.android.kotlin.multiplatform.library`) does NOT
    // register a top-level `android` Gradle extension — `setupAndroidLint` configures lint via
    // that extension's `lint` block, so it's only valid for legacy `com.android.{library,
    // application}`. `setupKmpAndroidLint` handles the KMP+Android case.
    withAnyPlugin(ANDROID_LIB_PLUGIN_ID, ANDROID_APP_PLUGIN_ID) {
        setupAndroidLint(conf, ignoredBuildTypes, ignoredFlavors, testsDisabled)
        if (!testsDisabled) runAndroidTestSuitesFromCheck(ignoredBuildTypes + ignoredFlavors)
        disableUnitTestsOfFlavors(ignoredFlavors)
    }
    // Judges what ships to Play, so it needs only verification on, never a compile.
    if (!testsDisabled && conf.verifyPlayPermissions) {
        withAnyPlugin(ANDROID_APP_PLUGIN_ID) {
            setupPlayPermissionsCheck(conf.playDeclaredPermissions, ctx.lintReports)
        }
    }
    withKmpAndroidLibPlugin(ctx) {
        setupKmpAndroidLint(conf, ignoredBuildTypes, ignoredFlavors, testsDisabled)
    }
}

/**
 * A flavour in `noVerificationFlavors` gets no unit-test component, so a plain `test` neither
 * compiles nor runs its tests; `check` already leaves them out. Such a flavour is usually another
 * flavour's sources with a dev tweak (a raised minSdk), where its tests re-run the same sources
 * under the wrong settings (Robolectric's oldest SDK follows the variant's minSdk). Build types
 * stay: `release`-like ones hold real code, and their test tasks may be called by name.
 * `HasUnitTestBuilder.enableUnitTest` is the form AGP 8.4 through 9 share; AGP 9 hides only the
 * older `VariantBuilder.enableUnitTest`.
 */
private fun Project.disableUnitTestsOfFlavors(flavors: List<String>) {
    if (flavors.isEmpty()) return
    val components = extensions.findByType(AndroidComponentsExtension::class.java) ?: return
    components.beforeVariants { variant ->
        if (variant.productFlavors.any { (_, flavor) -> flavor in flavors }) {
            (variant as? HasUnitTestBuilder)?.enableUnitTest = false
        }
    }
}

/** Only a value set on the module itself: an inherited one covers the JVM modules beside it. */
private fun Project.warnOnAndroidApiFloorThatNeverRuns(conf: FluxoConfigurationExtensionImpl) {
    if (conf.verifyAndroidApiFloorProp.orNull != true ||
        conf.mode != ConfigurationType.KOTLIN_MULTIPLATFORM
    ) {
        return
    }
    onceOwnPluginsAreApplied {
        if (hasAndroidKmpLibPlugin || hasAndroidLibPlugin) return@onceOwnPluginsAreApplied
        reportProblem(
            FluxoProblem.SETUP_STEP_SKIPPED,
            "`verifyAndroidApiFloor` has no effect in '$path': it checks Kotlin/JVM modules only.",
            fix = "Add an Android target, which Android Lint checks, or remove the setting.",
        )
    }
}
