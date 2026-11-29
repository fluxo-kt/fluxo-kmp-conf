package fluxo.conf.dsl

import com.android.build.api.variant.VariantBuilder

@FluxoKmpConfDsl
public interface FluxoConfigurationExtensionAndroid {

    /**
     * Prefix for the auto generated [androidNamespace].
     *
     * Inherited from the parent project if not set.
     *
     * @see com.android.build.api.dsl.CommonExtension.namespace
     * @see com.android.build.gradle.BaseExtension.namespace
     */
    public var androidNamespacePrefix: String?

    /**
     * The namespace for the Android target.
     * Used for the generated `R` and `BuildConfig` classes.
     * Also, to resolve any relative class names in the `AndroidManifest.xml`.
     * Additionally, it's used for the `applicationId` value.
     *
     * If not set, the default is the [androidNamespacePrefix] (if set) + the project name.
     * Or [group][FluxoConfigurationExtensionPublication.group]
     * if [androidNamespacePrefix] isn't set.
     *
     * @see com.android.build.api.dsl.CommonExtension.namespace
     * @see com.android.build.gradle.BaseExtension.namespace
     * @see com.android.build.api.dsl.ApplicationBaseFlavor.applicationId
     * @see com.android.build.api.dsl.ApplicationBaseFlavor.applicationIdSuffix
     * @see FluxoConfigurationExtensionPublication.group
     */
    public var androidNamespace: String

    /**
     * The app ID.
     * Inherited from the parent project if not set.
     * [androidNamespace] is used as a fallback.
     *
     * See [Set the Application ID](https://developer.android.com/studio/build/application-id.html)
     *
     * @see com.android.build.api.dsl.ApplicationBaseFlavor.applicationId
     * @see com.android.build.api.dsl.ApplicationBaseFlavor.applicationIdSuffix
     * @see androidNamespace
     */
    public var androidApplicationId: String


    /**
     * Android app version code.
     * Inherited from the parent project if not set.
     *
     * Auto set using the version names in toml version catalog:
     * `versionCode` or `androidVersionCode`.
     *
     * Defaults to `0`, which sets no version code (AGP rejects `0`).
     * A version code set in `android { defaultConfig {} }` wins.
     *
     * See [Versioning Your Application](http://developer.android.com/tools/publishing/versioning.html)
     *
     * @see com.android.build.api.dsl.ApplicationBaseFlavor.versionCode
     * @see FluxoConfigurationExtensionPublication.version
     */
    public var androidVersionCode: Int


    /**
     * The minimum Android SDK version.
     * Use string value for preview versions, integer otherwise.
     *
     * Inherited from the parent project if not set.
     *
     * Auto set using the version names in toml version catalog:
     * `androidMinSdk`, `minSdk`, `androidMinSdkPreview`,
     * `minSdkPreview`, or `androidPreviewSdk`.
     * Otherwise 23, the minimum current AndroidX libraries declare.
     * `FLUXO_EXPLAIN=true` prints the value used.
     *
     * @see com.android.build.api.dsl.BaseFlavor.minSdk
     * @see com.android.build.api.dsl.BaseFlavor.minSdkPreview
     */
    public var androidMinSdk: Any

    /**
     * The target Android SDK version.
     * Use string value for preview versions, integer otherwise.
     *
     * Inherited from the parent project if not set.
     *
     * Auto set using the version names in toml version catalog:
     * `androidTargetSdk`, `targetSdk`, `androidTargetSdkPreview`,
     * `targetSdkPreview`, or `androidPreviewSdk`.
     * Otherwise equal to [androidCompileSdk]; applied to Android applications only.
     * `FLUXO_EXPLAIN=true` prints the value used.
     *
     * @see com.android.build.api.dsl.ApplicationBaseFlavor.targetSdk
     * @see com.android.build.api.dsl.ApplicationBaseFlavor.targetSdkPreview
     * @see com.android.build.api.dsl.LibraryBaseFlavor.targetSdk
     * @see com.android.build.api.dsl.LibraryBaseFlavor.targetSdkPreview
     */
    public var androidTargetSdk: Any

    /**
     * The Android API level to compile your module against.
     * Use string value for preview versions, integer otherwise.
     *
     * Inherited from the parent project if not set.
     *
     * Auto set using the version names in toml version catalog:
     * `androidCompileSdk`, `compileSdk`, `androidCompileSdkPreview`,
     * `compileSdkPreview`, or `androidPreviewSdk`.
     * Otherwise the newest compileSdk the build's AGP supports, so it moves with AGP upgrades.
     * `FLUXO_EXPLAIN=true` prints the value used.
     *
     * @see com.android.build.api.dsl.CommonExtension.compileSdk
     * @see com.android.build.api.dsl.CommonExtension.compileSdkPreview
     * @see com.android.build.api.dsl.CommonExtension.compileSdkExtension
     */
    public var androidCompileSdk: Any


    /**
     * Specifies the version of the
     * [SDK Build Tools](https://developer.android.com/studio/releases/build-tools.html)
     * to use when building your project.
     *
     * Inherited from the parent project if not set.
     *
     * Auto set using the version names in the toml version catalog:
     * `androidBuildTools`, `buildToolsVersion`, `androidBuildToolsVersion`.
     *
     * @see com.android.build.api.dsl.CommonExtension.buildToolsVersion
     * @see com.android.build.gradle.BaseExtension.buildToolsVersion
     */
    public var androidBuildToolsVersion: String?

    /**
     * Specifies a list of
     * [alternative resources](https://d.android.com/guide/topics/resources/providing-resources.html#AlternativeResources)
     * (for example, languages) to keep in the final artifact.
     *
     * Inherited from the parent project if not set.
     *
     * @see com.android.build.api.dsl.BaseFlavor.resourceConfigurations
     */
    public var androidResourceConfigurations: Set<String>


    /**
     * Disables Android build variants not matching the given [predicate].
     *
     * @see com.android.build.api.variant.AndroidComponentsExtension.beforeVariants
     * @see com.android.build.api.variant.VariantBuilder
     */
    public fun filterVariants(predicate: (VariantBuilder) -> Boolean)


    /**
     * List of Android build types for which no verification setup needed.
     *
     * Set it in the `fkcSetup*` config block or a parent project: Lint, Detekt and test setup
     * read it when `fkcSetup*()` runs, so a later `fluxoConfiguration {}` block is ignored.
     * Combined with the parent's list.
     */
    public var noVerificationBuildTypes: List<String>

    /**
     * List of Android build flavors for which no verification setup needed: no Lint, no Detekt,
     * and no unit-test component (`test<Flavor>…UnitTest` tasks don't exist). Its `release`
     * variants stay dependency-guarded: whether a variant ships, not whether its code is analysed,
     * decides that guard.
     *
     * Set it in the `fkcSetup*` config block or a parent project, as [noVerificationBuildTypes].
     */
    public var noVerificationFlavors: List<String>


    /**
     * Flag to set up Room for the module.
     *
     * Inherited from the parent project if not set.
     */
    public var setupRoom: Boolean?

    /**
     * Flag to remove kotlin metadata from the resulting APK or bundle.
     *
     * Inherited from the parent project if not set.
     */
    public var removeKotlinMetadata: Boolean

    /**
     * Flag to name every APK of an application `{applicationId}-{versionName}-{versionCode}.apk`
     * (plus `-universal` or the split filters), instead of AGP's `<module>-<variant>.apk`, so a
     * file copied out of `build/` still says which app, release and split it is.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     */
    public var androidApkNaming: Boolean

    /**
     * Flag to add `BuildConfig.DEBUG_COMMIT_HASH` (short hash, String) and
     * `BuildConfig.DEBUG_COMMIT_TIME` (commit time in epoch milliseconds, Long) to every variant
     * of an Android app or library, so a debug build shows which source it came from. Only
     * debuggable variants get real values; others get `""` and `0`, so shared code compiles
     * and a store build carries no source identity. The commit, not the build clock, keeps
     * builds cacheable between commits, so uncommitted changes are not marked (that would change
     * the field on every edit). One git call serves every variant; outside a repository the
     * placeholders stay, while a missing `git` binary fails the build.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     */
    public var androidDebugCommitFields: Boolean

    /**
     * Flag to fail packaging of every application variant of the non-debuggable `release` build
     * type whose `versionName` names a development build (`-SNAPSHOT` or `-dev`, any case),
     * before an APK or bundle is written, so such a build never reaches a store. Other build
     * types (QA, benchmarks) and release candidates (`-rc`, `-beta`, `-alpha`, which store
     * testing tracks ship) still package.
     *
     * Inherited from the parent project if not set.
     * Default value: `true`.
     */
    public var androidRejectDevVersionInRelease: Boolean

    /**
     * Conditions that must never reach a store build, each described in plain words: while any
     * is listed, packaging an application variant of the non-debuggable `release` build type
     * fails before an APK or bundle is written, quoting every description. Application modules
     * only: a library's `release` is no store build, so listing them there has no effect.
     * List only the active ones, e.g.
     * `listOfNotNull("testPremium (premium without a verified purchase)".takeIf { testPremium })`
     * for a QA switch, or a release-candidate versionName an app never ships.
     *
     * Combined with the parent project's list.
     * Default value: empty.
     */
    public var androidReleaseBlockers: List<String>

    /**
     * Flag to sign debug builds with the release key when `signing.properties` provides one,
     * so services bound to the app's signing certificate (sign-in, billing, an API key
     * restricted by fingerprint) accept debug installs. Without a release key, debug keeps
     * the debug key.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     */
    public var androidSignDebugWithReleaseKey: Boolean

    /**
     * Whether Android framework stubs return default values (`0`, `false`, `null`) in local
     * unit tests instead of throwing "Method … not mocked" (AGP's
     * `testOptions.unitTests.isReturnDefaultValues`). `false` by default, as in AGP.
     *
     * Set it to `false` when tests must fail on an unmocked framework call: with defaults on,
     * code reaching a stub silently takes the `0`/`null` path, so a test can pass or fail for a
     * reason it never meant to test. AGP's value is a plain Boolean that can't tell a consumer's
     * setting from its own default, so fluxo writes this one over it once the build script ran
     * (`finalizeDsl`), wherever AGP's was set; set it here instead.
     *
     * Inherited from the parent project if not set.
     */
    public var androidUnitTestsReturnDefaultValues: Boolean

    /**
     * Test JVMs (Gradle's `maxParallelForks`) each Android unit-test task runs. `0`, the default,
     * derives it: a quarter of `--max-workers`, between 1 and 2, since every fork repeats
     * Robolectric's startup and concurrent variants need workers too. Set `1` when tests share
     * state (a file, a port, a static singleton) and must not run in parallel. Gradle's own
     * `maxParallelForks` defaults to `1`, so fluxo can't tell a consumer's `1` there from that
     * default and replaces it; any other value set there is kept.
     *
     * Inherited from the parent project if not set.
     */
    public var androidUnitTestForks: Int

    /**
     * Permissions the app keeps although Google Play accepts them only with a Play Console
     * declaration (background location, SMS and Call Log, All files access, accessibility,
     * package installs, Health Connect, precise location from 2027-01-27), once that declaration
     * is submitted. `check` fails, once at the end of the build, for each such permission in a
     * verified app variant's merged manifest that isn't listed here, since Play rejects the
     * release otherwise, and it may come from a dependency's manifest.
     * Example: `setOf("android.permission.ACCESS_BACKGROUND_LOCATION")`.
     *
     * Inherited from the parent project if not set.
     * @see verifyPlayPermissions
     */
    public var playDeclaredPermissions: Set<String>

    /**
     * Whether `check` judges app variants' merged manifests for the permissions in
     * [playDeclaredPermissions]' description. `true` by default; `false` for an app not
     * distributed on Google Play.
     *
     * Inherited from the parent project if not set.
     */
    public var verifyPlayPermissions: Boolean
}
