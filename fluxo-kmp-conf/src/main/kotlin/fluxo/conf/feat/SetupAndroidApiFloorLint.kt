package fluxo.conf.feat

import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSetContainer

/**
 * Runs Android Lint's `NewApi` on a Kotlin/JVM module whose code ships inside Android apps
 * (`verifyAndroidApiFloor`): a JDK method Android added above minSdk (`ByteBuffer.slice(int,int)`,
 * API 34) compiles against the build JDK and then crashes on older devices.
 *
 * The standalone `com.android.lint` plugin can't: it models every non-Android module as a Java
 * library, and `ApiDetector` checks nothing without an Android project (lint 32.2 source). The
 * Lint CLI's project-descriptor mode (the one Bazel drives) can: a `<module android="true">` with
 * a `<uses-sdk>` manifest makes it an Android project at our minSdk, judged against the
 * api-versions database of `compile-sdk-version`. Its SARIF joins the root `mergeLintSarif`, so
 * a finding fails the build with every other Lint verdict, at the end.
 *
 * Not desugaring-aware: a backported API (`java.time`, `Base64` below 26) reads as a finding;
 * accept such a call with `@SuppressLint("NewApi")`.
 */
internal fun Project.setupAndroidApiFloorLint(conf: FluxoConfigurationExtensionImpl) {
    val minSdk = conf.androidMinSdk.toString()
    val compileSdk = conf.androidCompileSdk.toString()
    val lintClasspath = configurations.register("fluxoApiFloorLint") {
        isCanBeConsumed = false
    }
    dependencies.add(lintClasspath.name, "com.android.tools.lint:lint:${lintCliVersion()}")

    val moduleName = path
    val sources = extensions.getByType(SourceSetContainer::class.java).getByName("main")
        .allSource.matching { include("**/*.kt", "**/*.java") }
    // A plain file collection: the configuration cache can't store a `Configuration` the task
    // action reads, while this keeps its files and the build dependency on producing them.
    val compileClasspath = objects.fileCollection().from(configurations.named("compileClasspath"))
    val workDir = layout.buildDirectory.dir("fluxo/apiFloorLint").get().asFile
    val sarif = File(workDir, "lint-results.sarif")
    val sdkHome = providers.environmentVariable("ANDROID_HOME")
        .orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
    val lintReports = conf.ctx.lintReports

    val task = tasks.register("apiFloorLint", JavaExec::class.java) {
        group = "verification"
        description =
            "Runs Android Lint NewApi on this JVM module at minSdk $minSdk (FluxoKMPConf task)."
        classpath(lintClasspath)
        mainClass.set("com.android.tools.lint.Main")
        inputs.files(sources, compileClasspath)
        inputs.property("sdkHome", sdkHome).optional(true)
        outputs.file(sarif)
        val descriptor = File(workDir, "project.xml")
        args("--project", descriptor.path, "--check", "NewApi", "--quiet", "--sarif", sarif.path)
        // Without the root verdict, this task is the only place to fail.
        if (lintReports == null) args("--exitcode")
        doFirst {
            sdkHome.orNull?.let { args("--sdk-home", it) }
            workDir.mkdirs()
            val manifest = File(workDir, "AndroidManifest.xml")
            manifest.writeText(
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" " +
                    "package=\"fluxo.apifloor\"><uses-sdk android:minSdkVersion=\"$minSdk\"/>" +
                    "</manifest>\n",
            )
            val text = apiFloorDescriptor(
                module = moduleName,
                compileSdk = compileSdk,
                manifest = manifest,
                sources = sources.files,
                classpath = compileClasspath.files,
            )
            descriptor.writeText(text)
        }
    }
    lintReports?.configure {
        input.from(task.map { sarif })
        dependsOn(task)
    }
    tasks.named("check") { dependsOn(task) }
}

/**
 * Lint's project descriptor. `<src>` lists files, never a directory: a directory entry is one
 * analysis path, not recursed, and the module would scan nothing. The legacy
 * `com.google.android:android` stub is left off the classpath: its stale `java.*` copies lack the
 * newer members `NewApi` must resolve.
 */
internal fun apiFloorDescriptor(
    module: String,
    compileSdk: String,
    manifest: File,
    sources: Collection<File>,
    classpath: Collection<File>,
): String = buildString {
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
    append("<project>\n  <module name=\"${esc(module)}\" android=\"true\" library=\"true\" ")
    append("compile-sdk-version=\"android-$compileSdk\">\n")
    append("    <manifest file=\"${esc(manifest.path)}\"/>\n")
    sources.sorted().forEach { append("    <src file=\"${esc(it.path)}\"/>\n") }
    classpath
        .filter { it.exists() && "/com.google.android/android/" !in it.invariantSeparatorsPath }
        .forEach { append("    <classpath file=\"${esc(it.path)}\"/>\n") }
    append("  </module>\n</project>\n")
}

/**
 * The Lint version the build's AGP runs (`ANDROID_TOOLS_BASE_VERSION`), or the one AGP's
 * `android.experimental.lint.version` override names, in AGP terms, as AGP reads it (+23 major).
 */
private fun Project.lintCliVersion(): String {
    val override = providers.gradleProperty("android.experimental.lint.version").orNull?.trim()
    if (!override.isNullOrEmpty()) {
        val major = override.substringBefore('.')
        return "${major.toInt() + LINT_MAJOR_OFFSET}${override.removePrefix(major)}"
    }
    return try {
        Class.forName("com.android.Version", false, buildscript.classLoader)
            .getField("ANDROID_TOOLS_BASE_VERSION").get(null) as String
    } catch (_: ReflectiveOperationException) {
        throw GradleException(
            "verifyAndroidApiFloor in $path needs the Android Gradle Plugin on the build " +
                "classpath: Lint runs at the version AGP bundles. Declare it in the root " +
                "`plugins {}` block, e.g. `alias(libs.plugins.android.lib) apply false`.",
        )
    }
}

private const val LINT_MAJOR_OFFSET = 23
