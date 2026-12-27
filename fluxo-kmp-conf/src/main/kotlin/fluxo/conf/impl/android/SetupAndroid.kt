@file:Suppress("UnstableApiUsage", "CyclomaticComplexMethod", "LongMethod")

package fluxo.conf.impl.android

import com.android.build.api.dsl.ApplicationDefaultConfig
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.AndroidComponentsExtension
import com.android.build.api.variant.ApplicationVariant
import com.android.build.gradle.internal.lint.AndroidLintTask
import com.android.build.gradle.internal.lint.AndroidLintTextOutputTask
import fluxo.annotation.VersionGated
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.addAndLog
import fluxo.conf.impl.get
import fluxo.conf.impl.getDisableTaskAction
import fluxo.conf.impl.kotlin.ksp
import fluxo.conf.impl.kotlin.raiseUnsetAndroidJavaVersion
import fluxo.conf.impl.registerCompat
import fluxo.conf.impl.the
import fluxo.log.e
import fluxo.log.l
import fluxo.log.logDecision
import fluxo.log.w
import fluxo.vc.onLibrary
import org.gradle.api.Project
import org.gradle.api.tasks.Exec

/**
 * Common Android setup for both legacy AGP-8 `com.android.library` /
 * `com.android.application` and AGP-9 (where the runtime extension instance no longer
 * implements `com.android.build.gradle.TestedExtension` — only the modern hierarchy
 * survives). Operates on the modern [CommonExtension] receiver, with `is LibraryExtension`
 * / `is ApplicationExtension` smart-casts where the API needs invariant containers
 * (`buildTypes`) or app-only properties (`applicationId`, `versionCode`, `targetSdk`,
 * `bundle`, `signingConfigs`, `packaging`).
 *
 * @see com.android.build.api.dsl.LibraryExtension
 * @see com.android.build.api.dsl.ApplicationExtension
 */
internal fun CommonExtension.setupAndroidCommon(conf: FluxoConfigurationExtensionImpl) {
    val project = conf.project
    // Nullable values are filled only when empty, so a value the consumer set in `android {}`
    // wins also when written before `fkcSetup*()`.
    conf.androidNamespace.let { ns ->
        when {
            !namespace.isNullOrEmpty() -> {}

            ns.isEmpty() -> project.logger.e("Required Android namespace IS EMPTY!")

            else -> {
                namespace = ns
                conf.logNamespaceDecision(ns)
            }
        }
    }
    conf.androidBuildToolsVersion?.let { buildToolsVersion = it }

    applyAgpSdkProperty(
        conf.androidCompileSdk,
        isSet = { compileSdk != null || !compileSdkPreview.isNullOrBlank() },
        asInt = { compileSdk = it },
        asPreview = { compileSdkPreview = it },
    )

    val ctx = conf.ctx
    val pseudoLocales = ctx.isMaxDebug && !ctx.isRelease && !ctx.isCI
    // Explicit list of the locales to keep in the final app.
    // Strips extra locales from libraries like Google Play Services and Firebase.
    // https://developer.android.com/studio/build/shrink-code#unused-alt-resources
    // https://gist.github.com/amake/0ac7724681ac1c178c6f95a5b09f03ce
    // Note: en_XA and ar_XB are pseudo-locales for debugging.
    val languages = conf.androidResourceConfigurations.toMutableSet()
        .apply { if (pseudoLocales) addAll(arrayOf("en_XA", "ar_XB")) }

    // The Action-form `defaultConfig { … }` block lives on the concrete subtypes
    // (`LibraryExtension` / `ApplicationExtension`), not on `CommonExtension` itself —
    // only `getDefaultConfig()` is exposed on the parent. Use `defaultConfig.apply { }`
    // for cross-subtype compatibility; the lambda receiver is the modern `DefaultConfig`
    // (extends `BaseFlavor`) which carries minSdk/testInstrumentationRunner/etc.
    defaultConfig.apply {
        // minSdkPreview is deprecated in AGP 9 and will be removed in AGP 10.0. The enclosing
        // noSuchMethodSafe in applyAgpSdkProperty handles the runtime NoSuchMethodError then.
        @Suppress("DEPRECATION")
        applyAgpSdkProperty(
            conf.androidMinSdk,
            isSet = { minSdk != null || !minSdkPreview.isNullOrBlank() },
            asInt = { minSdk = it },
            asPreview = { minSdkPreview = it },
        )

        if (testInstrumentationRunner.isNullOrEmpty()) {
            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        // testInstrumentationRunner = "androidx.benchmark.junit4.AndroidBenchmarkRunner"
    }

    // Locale filtering is app-only — libraries do not produce APKs so filtering
    // their resources here would be incorrect.
    var keptByResourceConfigurations = false
    if (this is ApplicationExtension) {
        keptByResourceConfigurations = keepLocales(languages)
        applyApplicationTargetSdk(conf)
    }

    if (conf.kotlinConfig.setupRoom) {
        applyRoomKspAndAndroidTestAssets(project)
    }

    var isApplication = false
    if (this is ApplicationExtension) {
        isApplication = true

        // Filled only when empty, so values the consumer set in `android {}` win. A version code
        // of 0 means unset: AGP rejects 0, and with none it builds without one.
        defaultConfig {
            if (applicationId.isNullOrEmpty()) {
                applicationId = conf.androidApplicationId
            }
            if (versionCode == null) {
                conf.androidVersionCode.takeIf { it > 0 }?.let { versionCode = it }
            }
            if (versionName.isNullOrEmpty()) {
                conf.version.takeIf { it.isNotBlank() }?.let { versionName = it.trim() }
            }
        }

        // FIXME: Automatic per-app language support
        // https://developer.android.com/build/releases/past-releases/agp-8-1-0-release-notes#automatic-per-app-languages

        // AGP before 8.8 rejects a generated locale config next to `resourceConfigurations`;
        // the locales the consumer listed win over this default.
        if (!keptByResourceConfigurations && conf.canGenerateLocaleConfig()) {
            androidResources {
                generateLocaleConfig = true
            }
        }

        setupSigningIn(
            project = project,
            signDebugWithRelease = conf.androidSignDebugWithReleaseKey,
        )

        bundle {
            abi.enableSplit = true
            density.enableSplit = true
            language.enableSplit = false

            // TODO: Support bundletool codeTransparency here.
            //  Optional code signing and verification approach.
            //  Uses a code transparency signing key, which is solely held by the app developer.
            //  Independent of the signing scheme used for app bundles and APKs.
            //  https://www.perplexity.ai/search/whats-the-code-JJHazzhaSHKTyX4J7EKOsg
        }

        dependenciesInfo {
            // Dependency metadata in the signature block
            // No need to give Google Play more info about the app.
            includeInApk = false
            includeInBundle = false
        }

        setupPackagingOptions(
            project = project,
            isCI = ctx.isCI,
            isRelease = ctx.isRelease,
            removeKotlinMetadata = conf.removeKotlinMetadata,
        )
        if (conf.androidApkNaming) project.renameApkOutputs()
        project.guardReleasePackaging(
            rejectDevVersion = { conf.androidRejectDevVersionInRelease },
            blockers = { conf.androidReleaseBlockers },
        )
        project.uploadCrashlyticsNativeSymbolsWithPackaging()
    }

    // AGP 8 counts the generated Android-resources config as test sources, so on Gradle 9 a module
    // with no unit tests fails `testDebugUnitTest` ("test sources present … did not discover any
    // tests") once resources are included. AGP 9 doesn't. A convention, so a consumer can still
    // set it back to true; Gradle 8 never had the check, so AGP 8 loses nothing it had.
    val noTestsIsFine = !AgpVersion.isAgp9OrLater(conf.project)
    val workers = conf.project.gradle.startParameter.maxWorkerCount
    val unitTestForks = (workers / (2 * UNIT_TEST_JVM_PROCESSORS)).coerceIn(1, MAX_UNIT_TEST_FORKS)
    testOptions.unitTests {
        // Required for Robolectric
        isIncludeAndroidResources = true

        // JUnit4 should be used to discover and execute the tests
        // It's the most compatible for now.
        all {
            it.useJUnit()
            if (noTestsIsFine) it.failOnNoDiscoveredTests.convention(false)
            // A Robolectric sandbox needs more than Gradle's 512 MB default; a consumer value wins.
            if (it.maxHeapSize == null) it.maxHeapSize = "2g"
            // Concurrent test JVMs (variants, forks) must not each size GC and framework thread
            // pools for the whole host. A consumer's own flag comes later and wins.
            it.jvmArgs("-XX:ActiveProcessorCount=$UNIT_TEST_JVM_PROCESSORS")
            // Class-level parallelism, sized from the same per-JVM core count: one task's forks
            // take half the worker budget, leaving the rest to concurrent variants, and stay at
            // most 2 because every fork repeats Robolectric's startup. Measured on a 16-core host
            // with two app variants' Robolectric suites (7025 tests) running concurrently, median
            // of 3 interleaved rounds: 1 fork 94 s, 2 forks 68 s, 4 forks 72 s, 8 forks 80 s;
            // 4 and 8 lost to 2 in 2 of 3 rounds. Read inside this callback, after the whole
            // build script, so a later `androidUnitTestForks` still counts. `maxParallelForks` is
            // a plain Int defaulting to 1, so without that setting only the default is replaced.
            val forks = conf.androidUnitTestForks
            check(forks >= 0) { "androidUnitTestForks is $forks: use 0 (derived) or a fork count" }
            if (forks > 0) {
                it.maxParallelForks = forks
            } else if (it.maxParallelForks == 1) {
                it.maxParallelForks = unitTestForks
            }
        }
    }
    // Set in `finalizeDsl`, after the whole build script, so a `fluxoConfiguration` value set
    // after `fkcSetup*()` still counts; AGP reads the DSL value only later, for its test tasks.
    project.the<AndroidComponentsExtension<CommonExtension, *, *>>().finalizeDsl {
        it.testOptions.unitTests.isReturnDefaultValues = conf.androidUnitTestsReturnDefaultValues
        project.raiseUnsetAndroidJavaVersion(it.compileOptions)
    }

    ignoreDevelopmentDocs(project)
    if (this is LibraryExtension) {
        // byte-buddy-agent and kotlinx-coroutines-debug both ship it; a library's test APK
        // merges both as the app does (`setupPackagingOptions`).
        packaging.resources.pickFirsts += ATTACH_HOTSPOT_WINDOWS_DLL
    }

    // `CommonExtension.buildTypes` exposes a wildcard-bounded
    // `NamedDomainObjectContainer<? extends BuildType>` (covariant), so `maybeCreate` /
    // `add` won't compile against it. The Action-form `buildTypes(Function1<...>)` on the
    // concrete subtypes is invariant inside its lambda — `LibraryExtension` exposes
    // `NamedDomainObjectContainer<LibraryBuildType>`, `ApplicationExtension` exposes
    // `NamedDomainObjectContainer<ApplicationBuildType>`. Dispatch by the runtime subtype.
    when (this) {
        is LibraryExtension -> buildTypes {
            maybeCreate(DEBUG).matchingFallbacks.addAll(listOf("test", DEBUG, "qa"))
            maybeCreate(RELEASE).matchingFallbacks.addAll(listOf(RELEASE, "prod", "production"))
        }

        is ApplicationExtension -> buildTypes {
            maybeCreate(DEBUG).apply {
                matchingFallbacks.addAll(listOf("test", DEBUG, "qa"))

                // UI localization testing.
                // Generate resources for pseudo-locales: en-XA and ar-XB.
                // https://developer.android.com/guide/topics/resources/pseudolocales
                // `isPseudoLocalesEnabled` is on `ApplicationBuildType`, not
                // `LibraryBuildType` — it's the app that bundles resources.
                if (pseudoLocales) {
                    isPseudoLocalesEnabled = true
                }
            }
            maybeCreate(RELEASE).matchingFallbacks.addAll(listOf(RELEASE, "prod", "production"))
        }
    }

    /*
     * Enable support for new language APIs.
     * https://developer.android.com/studio/write/java8-support
     * https://developer.android.com/studio/write/java8-support-table
     * https://developer.android.com/studio/write/java11-default-support-table
     * https://jakewharton.com/androids-java-8-support/
     * https://jakewharton.com/androids-java-9-10-11-and-12-support/
     */
    if (ctx.isDesugaringEnabled) {
        // TODO: Test for libraries bytecode.
        //  Is it safe when desugaring is enabled with JVM target 9+?
        compileOptions.isCoreLibraryDesugaringEnabled = true

        // Custom desugaring dependency.
        val fromCatalog = ctx.libs.onLibrary(ALIAS_DESUGAR_LIBS) {
            project.addAndLog(project.dependencies, "coreLibraryDesugaring", it)
        }
        // AGP's own failure ("coreLibraryDesugaring configuration contains no dependencies")
        // names neither fluxo's switch nor the catalog key. Checked when the configuration
        // resolves, so a dependency the module adds itself keeps it quiet.
        if (!fromCatalog) {
            val logger = project.logger
            project.configurations.matching { it.name == "coreLibraryDesugaring" }.configureEach {
                withDependencies {
                    if (isEmpty()) {
                        logger.w(
                            "DESUGARING is on, but neither the version catalog " +
                                "('$ALIAS_DESUGAR_LIBS') nor the module adds a " +
                                "coreLibraryDesugaring library, so AGP fails. Add " +
                                "`$ALIAS_DESUGAR_LIBS = { module = \"com.android.tools:" +
                                "desugar_jdk_libs\", version = \"<version>\" }` to the catalog.",
                        )
                    }
                }
            }
        }
    }

    buildFeatures.apply {
        // Disable all features by default
        aidl = false
        prefab = false
        resValues = false
        shaders = false
        viewBinding = false

        compose = conf.enableCompose
        buildConfig = conf.enableBuildConfig
    }
    // renderScript defaults to false. Set explicitly for clarity; wrap in noSuchMethodSafe
    // because it will be removed in AGP 10.0. @Suppress for the compile-time deprecation.
    @Suppress("DEPRECATION")
    noSuchMethodSafe { buildFeatures.renderScript = false }

    if (ctx.testsDisabled) {
        val tasks = project.tasks
        val disableTask = getDisableTaskAction()
        tasks.withType(AndroidLintTask::class.java).configureEach(disableTask)
        tasks.withType(AndroidLintTextOutputTask::class.java).configureEach(disableTask)
    }

    project.setupAndroidDependencies(
        project.dependencies,
        ctx.libs,
        isApplication = isApplication,
        kc = conf.kotlinConfig,
    )

    project.setupFinalizeAndroidDsl(ctx)
    // A KMP module's shared code reads the fields from the generator plugin's class
    // (`setupGeneratedBuildConfig`); a second, Android-only `BuildConfig` would only collide.
    if (conf.mode != ConfigurationType.KOTLIN_MULTIPLATFORM) {
        project.addAndroidBuildConfigFields(
            fields = { conf.buildConfigFields },
            debugCommit = { conf.androidDebugCommitFields },
        )
    }
}

/**
 * Room's KSP options for a module using Room. The schema location goes only to modules without
 * the Room Gradle plugin (`androidx.room`): that plugin owns it (`room { schemaDirectory(…) }`)
 * and fails every KSP task when the option is passed too. Decided when KSP runs, so the plugin
 * counts whether the consumer applies it before or after `fkcSetup*()`.
 */
internal fun Project.addRoomKspArgs(schemasDir: String) {
    val roomPlugin = objects.property(Boolean::class.java).convention(false)
    pluginManager.withPlugin("androidx.room") { roomPlugin.set(true) }
    ksp {
        arg("room.generateKotlin", "true")
        arg("room.incremental", "true")
        arg {
            if (roomPlugin.get()) emptyList() else listOf("room.schemaLocation=$schemasDir")
        }
    }
}

/**
 * AGP's generated locale config fails the build in two app setups, so fluxo leaves those apps'
 * locale setup alone: with no `res/resources.properties` (it names the default locale; "No
 * resources.properties file found"), and when the manifest declares its own
 * `android:localeConfig` ("user locale config is present in manifest"). Read through
 * `providers.fileContents`, so adding or removing either file invalidates the configuration
 * cache. Only the `main` source set is read: an app keeping these files elsewhere just gets no
 * generated config, never a failure.
 */
private fun FluxoConfigurationExtensionImpl.canGenerateLocaleConfig(): Boolean {
    val dir = project.layout.projectDirectory
    fun text(path: String) = project.providers.fileContents(dir.file(path)).asText.orNull
    val ownConfig = text("src/main/AndroidManifest.xml")?.contains("android:localeConfig") == true
    val defaultLocale = text("src/main/res/resources.properties") != null
    val generate = defaultLocale && !ownConfig
    ctx.logDecision(
        project,
        setting = "Android generateLocaleConfig",
        value = generate.toString(),
        reason = when {
            ownConfig -> "the manifest declares android:localeConfig"
            !defaultLocale -> "no src/main/res/resources.properties names the default locale"
            else -> "resources.properties present, no localeConfig in the manifest"
        },
        howToChange = "set androidResources.generateLocaleConfig in android {}",
    )
    return generate
}

/** The namespace fluxo filled in, on both AGP lines. */
internal fun FluxoConfigurationExtensionImpl.logNamespaceDecision(ns: String) = ctx.logDecision(
    project,
    setting = "Android namespace",
    value = ns,
    reason = "androidNamespace, by default the group or project name",
    howToChange = "set androidNamespace, or namespace in android {}",
)

/**
 * `targetSdk` was removed from `LibraryBaseFlavor` in AGP 9 (target API affects apps, not
 * libraries). The `is ApplicationExtension` smart-cast at the call site fixes the
 * compile-time half — the property exists on `ApplicationExtension.defaultConfig` in
 * AGP 9.x. Forward-compat for runtime drift across consumer-applied AGP versions is
 * delegated to [applyAgpSdkProperty]'s narrow `NoSuchMethodError` catch.
 */
private fun ApplicationExtension.applyApplicationTargetSdk(conf: FluxoConfigurationExtensionImpl) =
    appDefaultConfig.let { dc ->
        applyAgpSdkProperty(
            conf.androidTargetSdk,
            isSet = { dc.targetSdk != null || !dc.targetSdkPreview.isNullOrBlank() },
            asInt = { dc.targetSdk = it },
            asPreview = { dc.targetSdkPreview = it },
        )
    }

/**
 * Keeps only [languages] in the app. AGP 8.8+ uses `androidResources.localeFilters`; older AGP
 * gets the deprecated `defaultConfig.resourceConfigurations`, and then `true` is returned.
 *
 * https://developer.android.com/studio/build/shrink-code#unused-alt-resources
 * https://stackoverflow.com/a/49117551/1816338
 */
private fun ApplicationExtension.keepLocales(languages: Set<String>): Boolean {
    if (languages.isEmpty()) return false
    var localeFiltersApplied = false
    noSuchMethodSafe {
        addLocaleFilters(languages)
        localeFiltersApplied = true
    }
    if (!localeFiltersApplied) {
        // Remove this fallback once the consumer floor reaches AGP 8.8.
        @Suppress("DEPRECATION")
        appDefaultConfig.resourceConfigurations.addAll(languages)
    }
    return !localeFiltersApplied
}

/** `localeFilters` exists from AGP 8.8; [keepLocales] catches its `NoSuchMethodError`. */
@VersionGated
private fun ApplicationExtension.addLocaleFilters(languages: Set<String>) {
    androidResources.localeFilters.addAll(languages)
}

/**
 * `ApplicationExtension.defaultConfig` compiles to a getter only AGP 9 declares (AGP 8 inherits
 * a generic one from [CommonExtension]), so on AGP 8 it throws `NoSuchMethodError`. The
 * [CommonExtension] getter exists on both lines.
 */
private val ApplicationExtension.appDefaultConfig: ApplicationDefaultConfig
    get() {
        val common: CommonExtension = this
        return common.defaultConfig as ApplicationDefaultConfig
    }

/**
 * Applies a legacy AGP "Int-or-Preview" SDK property pair unless [isSet]: a level the consumer
 * set in `android {}` wins, also when written before `fkcSetup*()`. Non-`Int` values fall
 * through to the preview setter via `toString()`; unsupported types are rare and best squashed
 * into the preview slot rather than fail-fast (the AGP-9 KMP path opts for fail-fast logging
 * because that path is bidirectional). The forward-compat NSME catch is shared with the
 * KMP path via [noSuchMethodSafe].
 */
private inline fun applyAgpSdkProperty(
    value: Any,
    isSet: () -> Boolean,
    asInt: (Int) -> Unit,
    asPreview: (String) -> Unit,
) = noSuchMethodSafe {
    if (isSet()) return@noSuchMethodSafe
    when (value) {
        is Int -> asInt(value)
        else -> asPreview(value.toString())
    }
}

/**
 * Wires Room KSP arguments (plugin-agnostic) and best-effort `androidTest` source-set
 * asset attachment via the legacy `TestedExtension.sourceSets` accessor (AGP-8 path).
 * AGP 9 dropped that accessor from the modern DSL; we log a clear pointer for manual
 * wiring instead. Extracted to keep `setupAndroidCommon`'s nesting depth in check.
 */
private fun CommonExtension.applyRoomKspAndAndroidTestAssets(project: Project) {
    val roomSchemasDir = "${project.projectDir}/schemas"
    project.addRoomKspArgs(roomSchemasDir)
    @Suppress("DEPRECATION")
    (this as? com.android.build.gradle.TestedExtension)?.sourceSets
        ?.findByName("androidTest")?.assets?.srcDir(roomSchemasDir)
        ?: project.logger.l(
            "Room schemas at '$roomSchemasDir'; on AGP 9 attach to `androidTest` " +
                "source set's assets/resources manually — the legacy `TestedExtension." +
                "sourceSets` accessor is unavailable on the modern Android DSL.",
        )
}

private fun Project.configureMonkeyLauncherTasks() {
    the(AndroidComponentsExtension::class).onVariants { variant ->
        if (variant !is ApplicationVariant) {
            return@onVariants
        }
        val appIdProvider = variant.applicationId
        val variantName = variant.name.replaceFirstChar { it.uppercase() }
        val installTask = tasks.named("install$variantName")
        tasks.registerCompat<Exec>("connected${variant.name}MonkeyTest") {
            dependsOn(installTask)
            // Resolved at execution time via Provider — CC-safe.
            argumentProviders.add {
                listOf(
                    "shell",
                    "monkey",
                    "-p",
                    appIdProvider.get(),
                    "-c",
                    "android.intent.category.LAUNCHER",
                    "1",
                )
            }
            executable = "adb"
        }
    }
}

/** Each Android unit-test JVM sizes GC and framework thread pools for this many cores. */
private const val UNIT_TEST_JVM_PROCESSORS = 2

/** Each fork repeats Robolectric startup, so more forks stop paying back. */
private const val MAX_UNIT_TEST_FORKS = 2
