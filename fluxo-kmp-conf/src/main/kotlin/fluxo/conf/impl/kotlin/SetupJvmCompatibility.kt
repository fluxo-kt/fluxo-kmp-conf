package fluxo.conf.impl.kotlin

import com.android.build.api.dsl.CommonExtension
import fluxo.conf.impl.android.ANDROID_EXT_NAME
import fluxo.conf.impl.configureExtensionIfAvailable
import kotlin.math.max
import kotlin.math.min
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinJvmAndroidCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinJvmCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinWithJavaCompilation

@Suppress("ReturnCount")
internal fun KotlinProjectExtension.setupJvmCompatibility(project: Project, kc: KotlinConfig) {
    val effectiveJvmTarget = kc.jvmTarget
    if (kc.jvmToolchain) {
        // Kotlin set up toolchain for java automatically
        jvmToolchain(kc.jvmTargetInt)

        // Gradle Java toolchain support is available from AGP 7.4.0.
        //  https://issuetracker.google.com/issues/194113162
        // Nevertheless,
        // because of the issue (https://issuetracker.google.com/issues/260059413),
        //  AGP didn't set targetCompatibility to be equal to the toolchain's JDK until
        //  the version 8.1.0-alpha09.
        // If you use versions less than 8.1.0-alpha09, configure targetCompatibility
        // manually via compileOptions.
        // https://kotlinlang.org/docs/gradle-configure-project.html#gradle-java-toolchains-support
    } else {
        // Java
        project.configureExtensionIfAvailable({ JavaPluginExtension::class }) {
            effectiveJvmTarget.asJavaVersion().let { v ->
                sourceCompatibility = v
                targetCompatibility = v
            }
        }
        // Global Java tasks configuration isn't applied (project.tasks.withType<JavaCompile>())
        // as more fine-grained configuration is preferred.
    }

    // Android.
    // Use the modern `com.android.build.api.dsl.CommonExtension` rather than the legacy
    // `com.android.build.gradle.TestedExtension`: under AGP 9 the runtime extension instance
    // (`com.android.build.gradle.internal.dsl.LibraryExtensionImpl`) no longer implements
    // `TestedExtension`, so a name-keyed unchecked cast to it explodes with
    // `ClassCastException`. `CommonExtension` is the stable parent of both
    // `LibraryExtension` and `BaseAppModuleExtension` across AGP 8 and 9 and exposes
    // `compileOptions` directly.
    // Unset, Android has its own default ([raiseUnsetAndroidJavaVersion]).
    if (!kc.jvmTargetExplicit) return
    project.configureExtensionIfAvailable<CommonExtension>(ANDROID_EXT_NAME) {
        // AGP 9 dropped the action-form `compileOptions { }` helper from `CommonExtension`
        // — only the getter survives — so configure via the property directly. Behaviour is
        // identical: still sets sourceCompatibility + targetCompatibility on the per-extension
        // singleton CompileOptions instance.
        val v = effectiveJvmTarget.asJavaVersion()
        compileOptions.sourceCompatibility = v
        compileOptions.targetCompatibility = v
        // The legacy `android.kotlinOptions` extension was removed in AGP 9 +
        // Kotlin 2.2 — JVM target now flows through each Kotlin compilation's
        // `compilerOptions` (configured per-compilation in `setupTargets`),
        // and Android source/target compatibility is set above via
        // `compileOptions`. Nothing to do here.
    }
}

/**
 * An Android module without an explicit target follows its `compileOptions`, and Kotlin must match
 * them: AGP 9's built-in Kotlin aligns itself, but KGP on the AGP 8 path defaults to the build
 * JDK and its JVM-target validation then fails the build ('compileDebugJavaWithJavac' (1.8) vs
 * 'compileDebugKotlin' (17)). Lazy, so `compileOptions` written after `fkcSetup*()` still count.
 * Found by type, not by name: on the AGP 9 KMP path `android` is not a `CommonExtension`; its
 * target is set by [useAgpDefaultJvmTarget].
 */
internal fun KotlinJvmCompilerOptions.followAndroidJavaTarget(project: Project) {
    project.configureExtensionIfAvailable({ CommonExtension::class }) {
        val options = compileOptions
        jvmTarget.set(
            project.provider { JvmTarget.fromTarget(options.targetCompatibility.toString()) },
        )
    }
}

internal fun KotlinJvmCompilerOptions.setupJvmCompatibility(jvmTarget: String) {
    this.jvmTarget.set(JvmTarget.fromTarget(jvmTarget))
}

internal fun KCompilation.setupJvmCompatibility(jvmTarget: String) {
    javaCompileTaskProviderCompat?.configure {
        sourceCompatibility = jvmTarget
        targetCompatibility = jvmTarget
    }
}


/** @see org.jetbrains.kotlin.gradle.plugin.findJavaTaskForKotlinCompilation */
internal val KotlinCompilation<*>.javaCompileTaskProviderCompat: TaskProvider<out JavaCompile>?
    get() = when (this) {
        is KotlinJvmAndroidCompilation -> compileJavaTaskProvider
        is KotlinWithJavaCompilation<*, *> -> compileJavaTaskProvider
        // nullable for Kotlin-only JVM target in KMP-module
        is KotlinJvmCompilation -> compileJavaTaskProvider
        else -> null
    }


internal const val JRE_1_8 = 8

internal const val JRE_1_9 = 9

internal const val JRE_11 = 11

internal const val JRE_17 = 17

internal const val JRE_21 = 21

internal const val JRE_23 = 23

// https://www.oracle.com/java/technologies/downloads/
private const val LTS_JDK_VERSION = JRE_21

/**
 * StringConcatFactory from JRE 9+ isn't supported on Android without desugaring.
 *
 * AGP uses -XDstringConcat=inline javac flag
 *  to avoid generating class files with StringConcatFactory.
 * Similar Kotlin compiler options are required.
 *
 * See: [b/250197571](https://issuetracker.google.com/issues/250197571),
 * [b/285090974](https://issuetracker.google.com/issues/285090974),
 * [kotlinx.serialization#2145](https://github.com/Kotlin/kotlinx.serialization/issues/2145)
 */
internal const val ANDROID_SAFE_JVM_TARGET = JRE_1_8

internal val JRE_VERSION_STRING: String = run {
    try {
        // For 9+
        Runtime.version().toString()
    } catch (_: Throwable) {
        System.getProperty("java.version")
    }
}

internal val JRE_VERSION: Int = run {
    try {
        // For 9+
        Runtime.version().version().first()
    } catch (_: Throwable) {
        System.getProperty("java.version").asJvmMajorVersion()
    }
}


/**
 * The highest JVM target the consumer's Kotlin compiles to, read from its own `JvmTarget` enum, so
 * a newer Kotlin raises it with no change here; a hand-kept Kotlin→JVM table capped every Kotlin
 * newer than the table and needed a release per Kotlin minor. `values()` exists on the whole
 * supported range (KGP 2.1.21 ends at 23, KGP 2.4.20 at 26). The enum comes from the consumer's
 * KGP, whose class loader also loads this class, so one value per loader is exact.
 */
internal val KOTLIN_MAX_JVM_TARGET: Int by lazy {
    JvmTarget.values().maxOf { it.target.asJvmMajorVersion() }
}

private fun lastKnownJdkVersion(setupToolchain: Boolean): Int =
    if (setupToolchain) max(JRE_VERSION, LTS_JDK_VERSION) else JRE_VERSION

internal fun lastSupportedJvmMajorVersion(setupToolchain: Boolean): Int =
    min(lastKnownJdkVersion(setupToolchain), KOTLIN_MAX_JVM_TARGET)


/**
 * Keywords ask for "the newest that works", so they are capped at [KOTLIN_MAX_JVM_TARGET]; an
 * explicit number above it fails, because quietly compiling to a lower target than the one
 * written would ship bytecode the author did not ask for.
 */
internal fun String.toJvmMajorVersion(setupToolchain: Boolean = false): Int = when {
    isBlank() -> 0

    equals("last", ignoreCase = true) ||
        equals("latest", ignoreCase = true) ||
        equals("max", ignoreCase = true) ||
        equals("+")
    -> lastSupportedJvmMajorVersion(setupToolchain)

    equals("current", ignoreCase = true) -> min(JRE_VERSION, KOTLIN_MAX_JVM_TARGET)

    else -> asJvmMajorVersion().also {
        require(it <= KOTLIN_MAX_JVM_TARGET) {
            "Kotlin $KOTLIN_PLUGIN_VERSION_STRING supports JVM targets up to " +
                "$KOTLIN_MAX_JVM_TARGET, but $this was requested. Set jvmTarget " +
                "(or javaTestsLangTarget) to $KOTLIN_MAX_JVM_TARGET or lower, or upgrade Kotlin."
        }
    }
}


internal fun Int.asJvmTargetVersion(): String = if (this >= JRE_1_9) toString() else "1.$this"

/** `7` for `1.7`, `8` for `1.8.0_211`, `9` for `9.0.1`. */
internal fun String.asJvmMajorVersion(): Int =
    removePrefix("1.").takeWhile { it.isDigit() }.toInt()

internal fun String.asJavaVersion(): JavaVersion = JavaVersion.toVersion(this)

/**
 * Every `JavaCompile` of the module reads sources as UTF-8, whatever the host's default charset,
 * and reports javac's full lint set (`-Xlint:all`, which includes deprecation details). Both only
 * warn, never fail a build. A consumer's own encoding wins; a consumer `-Xlint` argument
 * replaces fluxo's (`-Xlint:none` turns the lint report off).
 */
internal fun Project.setupJavacDefaults() {
    tasks.withType(JavaCompile::class.java).configureEach {
        if (options.encoding == null) options.encoding = "UTF-8"
        val args = options.compilerArgs
        // Read when javac runs, so a consumer block configured after this one still wins.
        // A lambda provider keeps `JavaCompile` up to date and cacheable (Gradle 9.9, measured
        // on a consumer).
        options.compilerArgumentProviders.add {
            if (args.any { it.startsWith("-Xlint") }) emptyList() else listOf("-Xlint:all")
        }
    }
}
