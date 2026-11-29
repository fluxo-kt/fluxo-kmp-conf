package fluxo.conf.feat

import fluxo.conf.data.BuildConstants.BUILD_CONFIG_PLUGIN_ID
import fluxo.conf.dsl.impl.BuildConfigFieldSpec
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.log.FluxoProblem
import fluxo.log.reportProblem
import java.lang.reflect.InvocationTargetException
import org.gradle.api.Project
import org.gradle.api.provider.Provider

/**
 * Routes a Kotlin/JVM or KMP module's `buildConfigField` declarations to the build-config
 * generator the module applies (Android modules use Android's own `BuildConfig` instead).
 * fluxo never applies or versions a generator itself: the module picks one in `plugins {}`, and
 * fluxo feeds it, so one declaration works whichever generator a project standardised on.
 *
 * A field nothing generates is a misconfiguration the build would otherwise report only as an
 * unresolved reference somewhere in app code, so it gets a warning naming the plugin line.
 */
internal fun FluxoConfigurationExtensionImpl.setupGeneratedBuildConfig() {
    if (mode == ConfigurationType.ANDROID_APP || mode == ConfigurationType.ANDROID_LIB) return
    val fields = buildConfigFields
    if (fields.isEmpty()) return
    val project = project
    var routed = false
    project.pluginManager.withPlugin(BUILD_CONFIG_PLUGIN_ID) {
        routed = true
        project.addGmazzoBuildConfigFields(fields)
    }
    // afterEvaluate only to see a generator applied after `fkcSetup*()`; it decides nothing but
    // the warning. Removable once Gradle can report "plugin never applied" lazily.
    project.afterEvaluate {
        if (!routed) {
            reportProblem(
                FluxoProblem.SETUP_STEP_SKIPPED,
                message = "'$path' declares buildConfigField ${fields.keys}, but no " +
                    "build-config generator is applied, so nothing generates them.",
                fix = "Add `id(\"$BUILD_CONFIG_PLUGIN_ID\") version \"<version>\"` to the " +
                    "module's `plugins {}` block.",
            )
        }
    }
}

/**
 * gmazzo's `buildConfigField(Class, String, Provider)`, called by reflection on purpose: a
 * plugin a subproject applies lives in that project's class loader, which fluxo's (the root's)
 * cannot see, so a typed call fails with `NoClassDefFoundError` (see
 * `markAsMustRunAfterBuildConfigTasks`). This public overload takes only JDK and Gradle types,
 * keeps the value lazy, and treats a `String` of type `String` as a literal (its
 * `buildConfigField(String, String, Provider)` would read it as a code expression).
 */
private fun Project.addGmazzoBuildConfigFields(fields: Map<String, BuildConfigFieldSpec>) {
    val extension = extensions.getByName(GMAZZO_EXTENSION_NAME)
    val add = try {
        extension.javaClass.getMethod(
            "buildConfigField",
            Class::class.java,
            String::class.java,
            Provider::class.java,
        )
    } catch (_: NoSuchMethodException) {
        reportProblem(
            FluxoProblem.TOOL_TOO_OLD,
            message = "This '$BUILD_CONFIG_PLUGIN_ID' version has no lazy typed " +
                "buildConfigField, so fluxo can't add ${fields.keys} to '$path'.",
            fix = "Use a current '$BUILD_CONFIG_PLUGIN_ID' version.",
        )
        return
    }
    for ((name, spec) in fields) {
        try {
            add.invoke(extension, spec.type.kClass.javaObjectType, name, spec.value)
        } catch (e: InvocationTargetException) {
            // The plugin's own error (a duplicate field name) is the useful one.
            throw e.cause ?: e
        }
    }
}

/** @see com.github.gmazzo.buildconfig.BuildConfigPlugin */
private const val GMAZZO_EXTENSION_NAME = "buildConfig"
