package fluxo.compat

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The app cases an Android library row also runs, by name: routing-only rows check the app
 * setup, execution rows its gates. Each becomes its own dynamic test so the JUnit pool runs them
 * side by side; run in sequence inside the library test, they made one row the suite's critical
 * path.
 */
internal fun androidAppCases(row: Map<String, String>): List<Pair<String, (Path) -> Unit>> {
    if (!row.isExecutionFixture()) return listOf("app" to { dir -> runAndroidAppCase(row, dir) })
    val cases = mutableListOf<Pair<String, (Path) -> Unit>>(
        "app-signing" to { dir -> runAndroidAppSigningCases(row, dir) },
        "app-play-permissions" to { dir -> runAndroidPlayPermissionsCases(row, dir) },
        "app-dev-version" to { dir -> runAndroidAppDevVersionCase(row, dir) },
        "app-build-config" to { dir -> runAndroidAppBuildConfigCase(row, dir) },
        "app-submodule" to { dir -> runAndroidAppSubmoduleCase(row, dir) },
    )
    // Custom test suites exist from AGP 9.6; the case pins that AGP, so AGP 8 rows skip it.
    if (!row.getValue("fixture").startsWith("android-lib-agp8")) {
        cases += "app-test-suites" to { dir -> runAndroidTestSuiteCase(row, dir) }
    }
    return cases
}

/**
 * An Android application: fluxo's app-only settings that depend on the AGP line (targetSdk from
 * AGP's own maximum, kept locales and the dev-doc AAPT ignore, both read reflectively) must
 * land on every AGP line, and an app with APK naming on and no version code must configure.
 * AGP 8's `ApplicationExtension` declares no `ApplicationDefaultConfig`-typed
 * `getDefaultConfig()` (AGP 9's does), so a call compiled against AGP 9 through the
 * `ApplicationExtension` receiver fails on AGP 8.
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
            isMinifyEnabled = true
            signingConfig = signingConfigs.getByName("release")
        }
        flavorDimensions += "tier"
        productFlavors.create("free") {
            dimension = "tier"
            applicationIdSuffix = ".free"
        }
    }
    """.trimIndent()
    for (shipping in listOf(true, false)) {
        val projectDir = tempDir.resolve(row.getValue("id") + "-signing-" + shipping)
        runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-android-app-signing",
            projectDir = projectDir,
            tasks = listOf(if (shipping) "packageFreeRelease" else "packageFreeStaging"),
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
        if (shipping) continue
        // AGP's artifact transform hands fluxo the flavoured variant's id after R8; an AGP line
        // that wires either differently leaves AGP's `<module>-free-staging.apk` or the base id.
        val apks = projectDir.resolve("build/outputs/apk/free/staging").toFile()
            .list().orEmpty().filter { it.endsWith(".apk") }
        check(apks.isNotEmpty() && apks.all { it.startsWith("compat.app.free-") }) {
            "staging APKs $apks, want compat.app.free-…"
        }
    }
}

/**
 * With a `-SNAPSHOT` versionName and an active release blocker, the shipping `release` variant
 * must fail packaging on both AGP lines with one message naming both problems, while a minified
 * non-debuggable `staging` with the same blocker and version (an internal
 * benchmark or QA build) must still package: the guard hangs on `package<V>`, whose existence
 * and order before the artifact is written is AGP's.
 * Both sign with the `debug` config itself: AGP creates the debug keystore only for that config,
 * so a copy of its path in `release` fails `validateSigning<V>` first on a machine without one.
 */
internal fun runAndroidAppDevVersionCase(row: Map<String, String>, tempDir: Path) {
    for (shipping in listOf(true, false)) {
        runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-android-app-dev-version",
            projectDir = tempDir.resolve(row.getValue("id") + "-dev-version-" + shipping),
            tasks = listOf(if (shipping) "packageRelease" else "packageStaging"),
            forbiddenOutput = ANDROID_NOISE,
            // One failure lists both problems; the blocker leaves `staging` alone.
            expectFailure = when {
                shipping -> listOf(BLOCKER, "names a development build")
                else -> emptyList()
            },
        ) { projectDir ->
            // Declared after `fkcSetup*()`: a blocker must count wherever the script sets it.
            val blockers = "extensions.configure<fluxo.conf.dsl.FluxoConfigurationExtension> " +
                "{ androidReleaseBlockers = listOf(\"$BLOCKER\") }"
            projectDir.resolve("build.gradle.kts").writeText(
                markerAndroidAppBuildScript(row) + "\n" + blockers + "\n" + """
                extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
                    defaultConfig.versionName = "1.0-SNAPSHOT"
                    buildTypes.getByName("release").signingConfig = signingConfigs.getByName("debug")
                    buildTypes.create("staging") {
                        isMinifyEnabled = true
                        signingConfig = signingConfigs.getByName("debug")
                    }
                }
                """.trimIndent(),
            )
            val main = projectDir.resolve("src/main").createDirectories()
            main.resolve("AndroidManifest.xml").writeText("<manifest />\n")
            main.resolve("res").createDirectories().resolve("resources.properties")
                .writeText("unqualifiedResLocale=en\n")
        }
    }
}

// Declared after `fkcSetup*()`: both must still count. A unit-test stub returning its default
// proves the late Boolean reached AGP; read at setup, it was dropped and the stub threw.
private const val LATE_DECLARATIONS = """
extensions.configure<fluxo.conf.dsl.FluxoConfigurationExtension> {
    buildConfigField("LATE", 7)
    androidUnitTestsReturnDefaultValues = true
}
dependencies { "testImplementation"("junit:junit:4.13.2") }
"""

private const val STUB_DEFAULT_TEST = """package compat.app

class StubDefaultTest {
    @org.junit.Test
    fun stubReturnsDefault() = org.junit.Assert.assertEquals(0, android.graphics.Color.rgb(1, 2, 3))
}
"""

private const val BLOCKER = "testPremium (premium without a verified purchase)"

/**
 * App code must compile against `BuildConfig` fields on both AGP lines, which hangs on AGP's
 * ordering: fluxo turns the feature on in `finalizeDsl` and adds its fields from `onVariants`,
 * where `Variant.buildConfigFields` is null while the feature is off. Run 1 declares fields
 * through fluxo (a lazy value, a quote and a backslash, a `Long` above `Int.MAX_VALUE`); run 2
 * declares one in AGP's `defaultConfig` without `buildConfig = true`, which fluxo must notice.
 * Run 1 also sets `androidUnitTestsReturnDefaultValues` late and runs a unit test that needs it.
 */
internal fun runAndroidAppBuildConfigCase(row: Map<String, String>, tempDir: Path) {
    for (viaFluxo in listOf(true, false)) {
        val dir = tempDir.resolve(row.getValue("id") + "-build-config-" + viaFluxo)
        runConsumerCase(
            row,
            tempDir,
            rootProjectName = "compat-android-app-build-config",
            projectDir = dir,
            tasks = listOfNotNull(
                "compileDebugKotlin",
                "generateReleaseBuildConfig".takeIf { viaFluxo },
                "testDebugUnitTest".takeIf { viaFluxo },
            ),
            forbiddenOutput = ANDROID_NOISE,
        ) { projectDir ->
            val fluxoFields = """
                buildConfigField("QUOTED", "a\"b\\c")
                buildConfigField("BIG", 4_000_000_000L)
                buildConfigField("LAZY", Boolean::class, providers.provider { true })
                androidDebugCommitFields = true
            """.trimIndent()
            val dslField = """
                extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
                    defaultConfig.buildConfigField("String", "DSL", "\"x\"")
                }
            """.trimIndent()
            // A field declared after `fkcSetup*()` must count too.
            val script = when {
                viaFluxo -> markerAndroidAppBuildScript(row, fluxoFields) + "\n" + LATE_DECLARATIONS
                else -> markerAndroidAppBuildScript(row) + "\n" + dslField
            }
            projectDir.resolve("build.gradle.kts").writeText(script)
            val fluxoUses = "QUOTED, BuildConfig.BIG, BuildConfig.LAZY, BuildConfig.LATE, " +
                "BuildConfig.DEBUG_COMMIT_HASH"
            val used = if (viaFluxo) fluxoUses else "DSL"
            val main = projectDir.resolve("src/main").createDirectories()
            main.resolve("AndroidManifest.xml").writeText("<manifest />\n")
            main.resolve("kotlin/compat/app").createDirectories().resolve("Use.kt")
                .writeText("package compat.app\n\nval used = listOf(BuildConfig.$used)\n")
            if (viaFluxo) {
                projectDir.resolve("src/test/kotlin/compat/app").createDirectories()
                    .resolve("StubDefaultTest.kt").writeText(STUB_DEFAULT_TEST)
            }
        }
        if (viaFluxo) assertDebugCommitFields(dir)
    }
}

/**
 * The debuggable variant names its commit and the store build carries none. Compiling against
 * the field proves neither: a leak into `release`, or a debug build that never resolves git,
 * compiles the same. Fixture dirs sit inside this repository's checkout, so `HEAD` resolves.
 */
private fun assertDebugCommitFields(projectDir: Path) {
    fun hash(variant: String): String {
        val root = projectDir.resolve("build/generated/source/buildConfig/$variant")
        val file = Files.walk(root).use { paths ->
            paths.filter { it.fileName.toString() == "BuildConfig.java" }.findFirst()
                .orElseThrow { IllegalStateException("No BuildConfig.java under $root") }
        }
        return Regex("DEBUG_COMMIT_HASH = \"([^\"]*)\"").find(file.readText())
            ?.groupValues?.get(1) ?: error("No DEBUG_COMMIT_HASH in $file")
    }
    check(hash("debug").isNotEmpty()) { "Debug BuildConfig has no commit hash" }
    check(hash("release").isEmpty()) { "Release BuildConfig carries the commit hash" }
}

/**
 * An app in a subproject, the layout real apps use and every single-project case misses: the
 * root guards only its build classpath, so a subproject is where fluxo's per-module setup runs.
 * Two independent falsifiers in one build, on both AGP lines:
 * - each `release` variant's runtime classpath gets a dependency-guard baseline. Hooked on
 *   `afterEvaluate` from the root, the guard ran before AGP created those configurations and
 *   silently guarded no Android module;
 * - a flavour in `noVerificationFlavors` loses its unit-test task while the other keeps it.
 *   The builder is reached through `as? HasUnitTestBuilder`, so an AGP line whose builder type
 *   differs would make the setting a silent no-op;
 * - a release configuration the module already guards keeps the module's settings, so upgrading
 *   fluxo neither fails nor silently rewrites a consumer's existing guard.
 */
internal fun runAndroidAppSubmoduleCase(row: Map<String, String>, tempDir: Path) {
    val dir = tempDir.resolve(row.getValue("id") + "-app-submodule")
    val result = runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-android-app-submodule",
        projectDir = dir,
        tasks = listOf(":app:$DEPENDENCY_GUARD_BASELINE_TASK", ":app:tasks"),
        arguments = listOf("--all"),
        forbiddenOutput = ANDROID_NOISE,
        assertTasksSucceed = false,
        createsBaseline = true,
    ) { writeAppSubmoduleProject(row, it) }
    for (variant in listOf("devRelease", "prodRelease")) {
        val baseline = dir.resolve("app/dependencies/${variant}RuntimeClasspath.txt")
        check(baseline.exists()) { "No dependency-guard baseline for $variant:\n${result.output}" }
    }
    // The module's own entry keeps its settings: fluxo's duplicate neither fails nor replaces it.
    check(dir.resolve("app/dependencies/devReleaseRuntimeClasspath.tree.txt").exists()) {
        "fluxo's guard replaced the module's own devRelease entry (no tree baseline)"
    }
    check("testProdDebugUnitTest" in result.output && "testDevDebugUnitTest" !in result.output) {
        "noVerificationFlavors kept the dev unit tests, or prod lost its own:\n${result.output}"
    }
}

/** Root with the plugins, `:app` with fluxo's app setup, two flavours and `dev` unverified. */
private fun writeAppSubmoduleProject(row: Map<String, String>, projectDir: Path) {
    projectDir.resolve("settings.gradle.kts").appendText("\ninclude(\":app\")\n")
    val agp = row.getValue("agpVersion")
    val kgp = row.getValue("kgpVersion")
    projectDir.resolve("build.gradle.kts").writeText(
        """
        plugins {
            id("com.android.application") version "$agp" apply false
            id("org.jetbrains.kotlin.android") version "$kgp" apply false
            id("${pluginId()}") version "${pluginVersion()}"
        }
        """.trimIndent(),
    )
    val app = projectDir.resolve("app").createDirectories()
    val isAgp8 = row.getValue("fixture").startsWith("android-lib-agp8")
    val kotlinPlugin = if (isAgp8) "id(\"org.jetbrains.kotlin.android\")" else ""
    app.resolve("build.gradle.kts").writeText(
        """
        plugins {
            id("com.android.application")
            $kotlinPlugin
        }
        group = "compat"
        version = "1.0.0"
        fkcSetupAndroidApp(
            applicationId = "compat.app",
            config = {
                setupVerification = true
                enablePublication = false
                enableGradleDoctor = false
                setupCoroutines = false
                noVerificationFlavors = listOf("dev")
            },
        )
        // A module that already guards a release configuration itself, as before fluxo did:
        // registered first (on apply, before fluxo adds its own), with a setting fluxo never uses.
        pluginManager.withPlugin("com.dropbox.dependency-guard") {
            extensions.configure<com.dropbox.gradle.plugins.dependencyguard.DependencyGuardPluginExtension> {
                configuration("devReleaseRuntimeClasspath") { tree = true }
            }
        }
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            flavorDimensions += "env"
            productFlavors {
                create("dev") { dimension = "env" }
                create("prod") { dimension = "env" }
            }
        }
        """.trimIndent(),
    )
    app.resolve("src/main").createDirectories().resolve("AndroidManifest.xml")
        .writeText("<manifest />\n")
}

private fun markerAndroidAppBuildScript(row: Map<String, String>, config: String = ""): String {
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
            $config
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
            // No AGP defaults here means the reflective lookup broke on this AGP line.
            val ignored = android.androidResources.ignoreAssetsPatterns
            check("!<file>AGENTS.md" in ignored && ignored.any { it.startsWith("!.svn") }) {
                "AAPT ignore patterns ${'$'}ignored, want AGP defaults plus the dev docs"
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
