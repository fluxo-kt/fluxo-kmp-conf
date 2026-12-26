package fluxo.conf.impl.kotlin

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.CompileOptions
import com.android.build.gradle.internal.CompileOptions as AgpCompileOptions
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.android.AgpVersion
import fluxo.log.logDecision
import kotlin.math.min
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.gradle.dsl.HasConfigurableKotlinCompilerOptions
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget

/**
 * Gives the Android target of AGP's multiplatform plugin the JVM target every other Android module
 * has by default: the project's own Java toolchain, else [androidDefaultJavaVersion]. AGP itself
 * takes the JDK running Gradle there, so the published bytecode depended on the machine, and an app
 * on that default can't inline functions from a library built for a newer target.
 *
 * A convention on the target, where AGP puts its own: a value set in `kotlin {}` still wins, and
 * AGP gives javac the same one. Other Android modules have `compileOptions`
 * ([followAndroidJavaTarget]).
 */
internal fun KotlinJvmCompilerOptions.useAgpDefaultJvmTarget(
    conf: FluxoConfigurationExtensionImpl,
) {
    val project = conf.project
    if (conf.kotlinConfig.jvmTargetExplicit ||
        project.extensions.findByType(CommonExtension::class.java) != null
    ) {
        return
    }
    jvmTarget.convention(project.androidJvmTarget())
    conf.ctx.logDecision(
        project,
        setting = "Android jvmTarget",
        value = "${androidDefaultJavaVersion()}, or the version of your Java toolchain",
        reason = "what other Android modules use; AGP takes the JDK running Gradle",
        howToChange = "set jvmTarget in fkcSetup* or the version catalog",
    )
}

private fun Project.androidJvmTarget(): Provider<JvmTarget> =
    javaToolchainTarget().orElse(JvmTarget.fromTarget(androidDefaultJavaVersion().toString()))

private fun Project.javaToolchainTarget(): Provider<JvmTarget> =
    extensions.findByType(JavaPluginExtension::class.java)?.toolchain?.languageVersion?.map {
        JvmTarget.fromTarget(min(it.asInt(), KOTLIN_MAX_JVM_TARGET).asJvmTargetVersion())
    } ?: provider { null }

/**
 * The JVM target of one compilation of AGP's multiplatform plugin when the module sets none. Main
 * code follows its target ([useAgpDefaultJvmTarget]). Before AGP 8.12 the target has no compiler
 * options, so the value goes on the compilation, where AGP 8.8 has set Java 8.
 *
 * Tests get the target JVM tests have (17), because test libraries are built for it (JUnit 6) and
 * tests don't ship. Never below the main code's, which tests inline from, nor above what the
 * project's Java toolchain can build. AGP gives javac the same one. Other Android modules have one
 * `compileOptions` for both.
 */
internal fun KotlinJvmCompilerOptions.useAndroidJvmTarget(
    target: KotlinTarget,
    kc: KotlinConfig,
    isTest: Boolean,
) {
    val project = target.project
    if (project.extensions.findByType(CommonExtension::class.java) != null) return
    val targetOptions = (target as? HasConfigurableKotlinCompilerOptions<*>)?.compilerOptions
        as? KotlinJvmCompilerOptions
    val main = targetOptions?.jvmTarget ?: project.androidJvmTarget()
    val default = JvmTarget.fromTarget(kc.jvmTestTarget ?: kc.jvmTarget)
    val tests = project.javaToolchainTarget().map { minOf(it, default) }.orElse(default)
    val own = if (isTest) main.zip(tests) { a, b -> maxOf(a, b) } else main
    val agp = AgpVersion.current(project)
    when {
        agp != null && agp < AgpVersion.AGP_8_9 -> jvmTarget.set(own)
        isTest || targetOptions == null -> jvmTarget.convention(own)
    }
}

/**
 * Kotlin's own error names the two targets but not where to change them. Raising the Android
 * module instead would only move the error to the apps that use it.
 */
internal fun FluxoConfigurationExtensionImpl.hintInlineIntoAndroid(taskName: String) {
    val module = project.path
    ctx.buildEndReport.hintOnFailure(
        taskPath = if (module == ":") ":$taskName" else "$module:$taskName",
        hint = "w: If '$module' failed with \"Cannot inline bytecode built with JVM target\", " +
            "a library it uses is built for a newer Java than this Android module. If that " +
            "library is a module of this build, set `verifyAndroidApiFloor = true` in its " +
            "fkcSetupKotlin, or `jvmTarget` to the lower version the error names. Otherwise " +
            "raise `jvmTarget` in '$module'.",
    )
}

/**
 * Makes ordinary Android modules on AGP 8 follow [androidDefaultJavaVersion] too. Left at AGP 8's
 * own Java 8, they could not inline functions from this build's multiplatform Android libraries. A
 * Java version or toolchain the module sets stays. Call it from `finalizeDsl`, after the script.
 */
internal fun Project.raiseUnsetAndroidJavaVersion(options: CompileOptions) {
    if (AgpVersion.isAgp9OrLater(this) || javaToolchainTarget().isPresent) return
    // AGP offers no public way to ask: its own getters throw until it has filled in the default.
    val isUnset = arrayOf("get_sourceCompatibility", "get_targetCompatibility").all {
        AgpCompileOptions::class.java.getDeclaredMethod(it)
            .apply { isAccessible = true }
            .invoke(options) == null
    }
    if (isUnset) {
        options.sourceCompatibility = androidDefaultJavaVersion()
        options.targetCompatibility = androidDefaultJavaVersion()
    }
}

/**
 * AGP's default for Android modules, but at least 11: AGP 8 still defaults to 8, where code can't
 * inline functions from AndroidX, which is built for 11.
 */
internal fun androidDefaultJavaVersion(): JavaVersion = try {
    maxOf(AgpCompileOptions.DEFAULT_JAVA_VERSION, JavaVersion.VERSION_11)
} catch (_: LinkageError) {
    // The class is internal to AGP, so a later AGP may drop it.
    JavaVersion.VERSION_11
}
