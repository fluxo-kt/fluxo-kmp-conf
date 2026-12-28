package fluxo.conf.feat

import fluxo.conf.data.BuildConstants.BUILD_CONFIG_PLUGIN_ID
import fluxo.conf.dsl.impl.BuildConfigFieldSpec
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.log.FluxoProblem
import fluxo.log.reportProblem
import java.lang.reflect.InvocationTargetException
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider

/**
 * Routes a Kotlin/JVM or KMP module's `buildConfigField` declarations to the build-config
 * generator the module applies (Android modules use Android's own `BuildConfig` instead).
 * FKC never applies or versions a generator itself: the module picks one in `plugins {}`, and
 * FKC feeds it, so one declaration works whichever generator a project standardised on.
 *
 * A field nothing generates is a misconfiguration the build would otherwise report only as an
 * unresolved reference somewhere in app code, so it gets a warning naming the plugin line.
 */
internal fun FluxoConfigurationExtensionImpl.setupGeneratedBuildConfig() {
    if (mode == ConfigurationType.ANDROID_APP || mode == ConfigurationType.ANDROID_LIB) return
    // BuildKonfig merges in its own `afterEvaluate`, registered when its plugin was applied, so
    // before any of ours: it can only get the fields declared by the end of `fkcSetup*()`.
    val early = buildConfigFields
    val project = project
    if (early.isNotEmpty()) {
        project.pluginManager.withPlugin(BUILDKONFIG_PLUGIN_ID) {
            project.addBuildKonfigFields(early, defaultPackage = androidNamespace)
        }
    }
    // afterEvaluate, the first point after the whole script: gmazzo takes fields lazily until its
    // task is realised, so it gets every declaration, a later `fluxoConfiguration {}` included.
    // Removable once the DSL offers a lazy hook for "the consumer finished declaring fields".
    project.afterEvaluate {
        val fields = buildConfigFields
        if (fields.isEmpty()) return@afterEvaluate
        val gmazzo = pluginManager.hasPlugin(BUILD_CONFIG_PLUGIN_ID)
        val buildKonfig = pluginManager.hasPlugin(BUILDKONFIG_PLUGIN_ID)
        if (gmazzo) addGmazzoBuildConfigFields(fields)
        val late = fields.filter { (name, spec) -> early[name] !== spec }.keys
        if (buildKonfig && late.isNotEmpty()) {
            reportProblem(
                FluxoProblem.SETUP_STEP_SKIPPED,
                message = "'$path' declares buildConfigField $late after `fkcSetup*()` ran, " +
                    "after BuildKonfig took its fields, so BuildKonfig does not generate them.",
                fix = "Move them into the module's `fkcSetup*` config block or a parent project.",
            )
        }
        if (!gmazzo && !buildKonfig) {
            reportProblem(
                FluxoProblem.SETUP_STEP_SKIPPED,
                message = "'$path' declares buildConfigField ${fields.keys}, but no " +
                    "build-config generator is applied, so nothing generates them.",
                fix = "Add `id(\"$BUILD_CONFIG_PLUGIN_ID\") version \"<version>\"` or " +
                    "`id(\"$BUILDKONFIG_PLUGIN_ID\") version \"<version>\"` to the module's " +
                    "`plugins {}` block.",
            )
        }
    }
}

/**
 * gmazzo's `buildConfigField(Class, String, Provider)`, called by reflection on purpose: a
 * plugin a subproject applies lives in that project's class loader, which FKC's (the root's)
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
                "buildConfigField, so FluxoKMPConf can't add ${fields.keys} to '$path'.",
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

/**
 * BuildKonfig's `defaultConfigs { buildConfigField(FieldSpec.Type, name, value) }`, by
 * reflection for the class-loader reason above. BuildKonfig takes plain strings and merges them
 * in its own `afterEvaluate`, so values resolve now, at configuration; this runs from
 * `fkcSetup*()`, before that merge. `packageName` is required by BuildKonfig and gets the
 * module's namespace as a convention (a `Property` from BuildKonfig 0.20; older versions keep
 * the consumer's own setting).
 */
private fun Project.addBuildKonfigFields(
    fields: Map<String, BuildConfigFieldSpec>,
    defaultPackage: String,
) {
    val extension = extensions.getByName(BUILDKONFIG_EXTENSION_NAME)
    val ext = extension.javaClass
    @Suppress("UNCHECKED_CAST")
    (ext.getMethod("getPackageName").invoke(extension) as? Property<String>)
        ?.convention(defaultPackage)
    val typeClass = ext.classLoader.loadClass(BUILDKONFIG_FIELD_TYPE_CLASS)
    val action = Action<Any> {
        val add = javaClass.getMethod(
            "buildConfigField",
            typeClass,
            String::class.java,
            String::class.java,
        )
        for ((name, spec) in fields) {
            val type = typeClass.enumConstants
                .firstOrNull { (it as Enum<*>).name == spec.type.name }
                ?: error(
                    "This BuildKonfig version has no field type ${spec.type.name}, so " +
                        "FluxoKMPConf can't add buildConfigField \"$name\" to '$path'.",
                )
            add.invoke(this, type, name, spec.value.get().toString())
        }
    }
    ext.getMethod("defaultConfigs", Action::class.java).invoke(extension, action)
}

private const val BUILDKONFIG_PLUGIN_ID = "com.codingfeline.buildkonfig"
private const val BUILDKONFIG_EXTENSION_NAME = "buildkonfig"
private const val BUILDKONFIG_FIELD_TYPE_CLASS =
    "com.codingfeline.buildkonfig.compiler.FieldSpec\$Type"
