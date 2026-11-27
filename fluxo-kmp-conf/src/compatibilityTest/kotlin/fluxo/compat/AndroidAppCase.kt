package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * An Android application: fluxo's app-only settings (targetSdk, kept locales) must land on every
 * AGP line, and an app that sets no version code must configure. AGP 8's `ApplicationExtension`
 * declares no `ApplicationDefaultConfig`-typed `getDefaultConfig()` (AGP 9's does), so a call
 * compiled against AGP 9 through the `ApplicationExtension` receiver fails on AGP 8.
 */
internal fun runAndroidAppCase(row: Map<String, String>, tempDir: Path) {
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-android-app",
        projectDir = tempDir.resolve(row.getValue("id") + "-app"),
        tasks = listOf("help"),
        forbiddenOutput = ANDROID_NOISE,
    ) { projectDir ->
        projectDir.resolve("build.gradle.kts").writeText(markerAndroidAppBuildScript(row))
    }
}

/**
 * Without a release key the `release` signing config stays empty, so a build type signing with
 * it fails before packaging with fluxo's message (where to put which key) on both AGP lines,
 * where AGP 8 alone would silently write an unsigned APK. `SIGN_RELEASE_WITH_DEBUG` signs it
 * with the debug key for local runs, but never under `RELEASE`, whose artifacts ship; a
 * debuggable build type using that config gets the debug key with no flag. Execution rows only
 * (packaging compiles and dexes). Run 1: RELEASE + opt-in, `packageRelease` must fail with the
 * message. Run 2: no flags, the debuggable `staging` must package.
 */
internal fun runAndroidAppSigningCases(row: Map<String, String>, tempDir: Path) {
    val wiring = """

    // The consumer signs `release` with fluxo's `release` config, as a real app does.
    extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
        buildTypes.create("staging") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("release")
        }
    }
    """.trimIndent()
    for (shipping in listOf(true, false)) {
        runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-android-app-signing",
            projectDir = tempDir.resolve(row.getValue("id") + "-signing-" + shipping),
            tasks = listOf(if (shipping) "packageRelease" else "packageStaging"),
            forbiddenOutput = ANDROID_NOISE,
            expectFailure = listOfNotNull(
                "signs with the 'release' config, which has no key".takeIf { shipping },
            ),
            environment = buildMap {
                if (shipping) put("SIGN_RELEASE_WITH_DEBUG", "true")
                if (shipping) put("RELEASE", "true")
            },
        ) { projectDir ->
            projectDir.resolve("build.gradle.kts")
                .writeText(markerAndroidAppBuildScript(row) + "\n" + wiring)
            // Packaging needs a manifest; fluxo's generated locale config needs the default locale.
            val main = projectDir.resolve("src/main").createDirectories()
            main.resolve("AndroidManifest.xml").writeText("<manifest />\n")
            main.resolve("res").createDirectories().resolve("resources.properties")
                .writeText("unqualifiedResLocale=en\n")
        }
    }
}

private fun markerAndroidAppBuildScript(row: Map<String, String>): String {
    val isAgp8 = row.getValue("fixture").startsWith("android-lib-agp8")
    val kgp = row.getValue("kgpVersion")
    val kotlinAndroidPlugin = "id(\"org.jetbrains.kotlin.android\") version \"$kgp\"" +
        if (isAgp8) "" else " apply false"
    return """
    plugins {
        id("com.android.application") version "${row.getValue("agpVersion")}" apply false
        $kotlinAndroidPlugin
        id("${pluginId()}") version "${pluginVersion()}"
    }

    group = "compat"
    version = "1.0.0"

    fkcSetupAndroidApp(
        applicationId = "compat.app",
        config = {
            setupVerification = false
            enablePublication = false
            enableGradleDoctor = false
            setupCoroutines = false
            androidResourceConfigurations = setOf("en")
        },
    )

    gradle.taskGraph.whenReady {
        run {
            val android = project.extensions.getByName("android")
                as com.android.build.api.dsl.ApplicationExtension
            val agpMax = com.android.builder.core.ToolsRevisionUtils
                .MAX_RECOMMENDED_COMPILE_SDK_VERSION.apiLevel
            val targetSdk = android.defaultConfig.targetSdk
            check(targetSdk == agpMax) { "targetSdk ${'$'}targetSdk, want ${'$'}agpMax" }
            // By name: `localeFilters` exists from AGP 8.8, older AGP keeps the locales in
            // `defaultConfig.resourceConfigurations` (deprecated on AGP 9).
            fun Any.getter(name: String) = runCatching { javaClass.getMethod(name).invoke(this) }
            val locales = android.androidResources.getter("getLocaleFilters").getOrNull()
                ?: android.defaultConfig.getter("getResourceConfigurations").getOrThrow()
            check(locales == setOf("en")) { "kept locales ${'$'}locales, want [en]" }
        }
    }
    """.trimIndent()
}
