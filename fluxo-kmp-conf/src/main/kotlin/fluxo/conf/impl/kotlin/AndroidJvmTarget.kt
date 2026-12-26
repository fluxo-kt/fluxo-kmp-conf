package fluxo.conf.impl.kotlin

import com.android.build.api.dsl.CommonExtension
import com.android.build.gradle.internal.CompileOptions
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.log.logDecision
import kotlin.math.min
import org.gradle.api.JavaVersion
import org.gradle.api.plugins.JavaPluginExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions

/**
 * Gives the Android target of AGP's multiplatform plugin the JVM target every other Android module
 * has by default: the project's own Java toolchain, else AGP's default. AGP itself takes the JDK
 * running Gradle there, so the published bytecode depended on the machine, and an app on AGP's
 * default can't inline functions from a library built for a newer target.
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
    val default = agpDefaultJavaVersion().toString()
    val toolchain = project.extensions.findByType(JavaPluginExtension::class.java)?.toolchain
    val fromToolchain = toolchain?.languageVersion?.map {
        JvmTarget.fromTarget(min(it.asInt(), KOTLIN_MAX_JVM_TARGET).asJvmTargetVersion())
    }
    val target = JvmTarget.fromTarget(default)
    jvmTarget.convention(fromToolchain?.orElse(target) ?: project.provider { target })
    conf.ctx.logDecision(
        project,
        setting = "Android jvmTarget",
        value = "$default, or the version of your Java toolchain",
        reason = "AGP's default for every Android module",
        howToChange = "set jvmTarget in fkcSetup* or the version catalog",
    )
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
            "fkcSetup*, or `jvmTarget` to the lower version the error names. Otherwise raise " +
            "`jvmTarget` in '$module'.",
    )
}

internal fun agpDefaultJavaVersion(): JavaVersion = try {
    CompileOptions.DEFAULT_JAVA_VERSION
} catch (_: LinkageError) {
    // Internal to AGP; the value of AGP 9.
    JavaVersion.VERSION_11
}
