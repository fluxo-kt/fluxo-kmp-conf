package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * The app cases a library row also runs: routing-only rows check the app setup, execution rows
 * its gates.
 */
internal fun runAndroidAppCases(row: Map<String, String>, tempDir: Path) {
    if (!row.isExecutionFixture()) {
        runAndroidAppCase(row, tempDir)
        return
    }
    runAndroidAppSigningCases(row, tempDir)
    runAndroidPlayPermissionsCases(row, tempDir)
    // Custom test suites exist from AGP 9.6; the case pins that AGP, so AGP 8 rows skip it.
    if (!row.getValue("fixture").startsWith("android-lib-agp8")) {
        runAndroidTestSuiteCase(row, tempDir)
    }
}

/**
 * An Android application: fluxo's app-only settings (targetSdk, kept locales, APK naming, the
 * dev-doc AAPT ignore read reflectively from AGP, unit-test JVM sizing) must land on every AGP
 * line, and an app that sets no version code must configure. AGP 8's `ApplicationExtension`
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
            androidApkNaming = true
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
            // AGP's AAPT defaults are read reflectively from the consumer's AGP: a list without
            // them means that lookup broke on this AGP line.
            val ignored = android.androidResources.ignoreAssetsPatterns
            check("!<file>AGENTS.md" in ignored && ignored.any { it.startsWith("!.svn") }) {
                "AAPT ignore patterns ${'$'}ignored, want AGP defaults plus the dev docs"
            }
            check("renameReleaseApkOutputs" in project.tasks.names) {
                "androidApkNaming registered no rename task"
            }
            project.tasks.withType(Test::class.java).matching { it.name == "testDebugUnitTest" }
                .forEach {
                    check(it.maxHeapSize == "2g") { "unit-test heap ${'$'}{it.maxHeapSize}" }
                    check("-XX:ActiveProcessorCount=2" in it.allJvmArgs) {
                        "unit-test JVM args ${'$'}{it.allJvmArgs}"
                    }
                }
        }
    }
    """.trimIndent()
}

/**
 * A permission Play accepts only with a Console declaration fails `check`'s root verdict with
 * the policy line, and passes once listed in `playDeclaredPermissions`. Both build types skip
 * verification, so no Lint or compile runs: the Play check still judges `release`, as it follows
 * what ships (non-debuggable variants), not the verification skip lists.
 */
internal fun runAndroidPlayPermissionsCases(row: Map<String, String>, tempDir: Path) {
    val permission = "android.permission.ACCESS_BACKGROUND_LOCATION"
    for (declared in listOf(false, true)) {
        runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-android-app-play",
            projectDir = tempDir.resolve(row.getValue("id") + "-play-" + declared),
            tasks = listOf("mergeLintSarif"),
            forbiddenOutput = ANDROID_NOISE,
            expectFailure = listOfNotNull(
                "Google Play accepts these permissions only".takeIf { !declared },
                "$permission (background location) needs a Play Console".takeIf { !declared },
            ),
        ) { projectDir ->
            projectDir.resolve("build.gradle.kts").writeText(
                markerAndroidAppBuildScript(row).replace(
                    "setupVerification = false",
                    "setupVerification = true\n            " +
                        "noVerificationBuildTypes = listOf(\"debug\", \"release\")" +
                        if (declared) "\n            $DECLARED = setOf(\"$permission\")" else "",
                ),
            )
            val main = projectDir.resolve("src/main").createDirectories()
            main.resolve("AndroidManifest.xml").writeText(
                "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
                    "    <uses-permission android:name=\"$permission\"/>\n</manifest>\n",
            )
            main.resolve("res").createDirectories().resolve("resources.properties")
                .writeText("unqualifiedResLocale=en\n")
        }
    }
}

/**
 * AGP's custom host test suites (9.6+) are left out of `check` by AGP; fluxo wires them in. The
 * dry-run plan of `check` must list the suite's test task and a Detekt task for its sources, and
 * the build must configure on the first AGP that has the DSL (an alpha: the case moves to the
 * row's AGP once a stable 9.6 ships).
 */
internal fun runAndroidTestSuiteCase(row: Map<String, String>, tempDir: Path) {
    val agpRow = row + ("agpVersion" to AGP_WITH_TEST_SUITES)
    val result = runConsumerCase(
        agpRow,
        tempDir,
        rootProjectName = "compat-android-app-suites",
        projectDir = tempDir.resolve(row.getValue("id") + "-suites"),
        tasks = listOf("check"),
        arguments = listOf("--dry-run", "-Pandroid.experimental.testSuiteSupport=true"),
        forbiddenOutput = ANDROID_NOISE,
        assertTasksSucceed = false,
        // A dry run skips `dependencyGuardBaseline`, which seeding requires to succeed.
        seedBaseline = false,
    ) { projectDir ->
        projectDir.resolve("build.gradle.kts").writeText(
            markerAndroidAppBuildScript(agpRow).replace(
                "setupVerification = false",
                "setupVerification = true\n            " +
                    "noVerificationBuildTypes = listOf(\"release\")",
            ) + """

            val android = project.extensions.getByName("android")
                as com.android.build.api.dsl.ApplicationExtension
            android.testOptions.customSuites {
                    create("journey") {
                        targetVariants += listOf("debug")
                        hostJar {}
                        useJunitEngine { includeEngines += "junit-jupiter" }
                        targets { create("default") }
                    }
                }
            """.trimIndent(),
        )
        projectDir.resolve("src/main").createDirectories().resolve("res").createDirectories()
            .resolve("resources.properties").writeText("unqualifiedResLocale=en\n")
    }
    val suiteTask = ":testDebugJourneyDefaultTestSuite"
    check(suiteTask in result.output) { "`check` doesn't plan $suiteTask:\n${result.output}" }
    // AGP exposes no suite as a variant component, so Detekt 2 has no typed task for it; its
    // sources are still analysed, without types, by their source-set task.
    val detektTask = ":detektDebugJourneySourceSet"
    check(detektTask in result.output) { "`check` doesn't analyse the suite ($detektTask)" }
}

private const val DECLARED = "playDeclaredPermissions"
private const val AGP_WITH_TEST_SUITES = "9.6.0-alpha07"
