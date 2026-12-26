package fluxo.conf.dsl

import kotlin.reflect.KClass
import org.gradle.api.Incubating
import org.gradle.api.provider.Provider

@FluxoKmpConfDsl
public interface FluxoConfigurationExtensionCommon {

    /**
     * Flags a project as an application.
     *
     * Enables some settings targeted for applications.
     * E.g., disables the binary compatibility validator.
     *
     * NOT inherited from the parent project if not set.
     * Default value: `false`.
     */
    public var isApplication: Boolean


    /**
     * Whether fluxo adds dependencies to the module: annotations, Kotlin test libraries, and the
     * libraries and BOMs your version catalog names.
     * Set on the root project, it also applies your catalog's Kotlin/JS tool versions:
     * `js-mocha`, `js-karma`, `js-webpack`, `js-webpackCli` and `js-webpackDevServer` where
     * newer than the Kotlin plugin's own, `js-yarn`, and the `js-engineIo`, `js-socketIo` and
     * `js-uaParserJs` Yarn resolutions. With it off, the Kotlin plugin's versions stay.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     */
    public var setupDependencies: Boolean

    /**
     * Flag to add the supported BOM dependencies automatically from the
     * toml version catalog on configuration of the project.
     *
     * Don't use it for libraries, only for the final app!
     *
     * Inherited from the parent project if not set. Default value: `false`.
     *
     * [More info](https://docs.gradle.org/current/userguide/java_platform_plugin.html)
     *
     * @TODO: Document list of supported BOMs
     */
    public var setupKnownBoms: Boolean


    /**
     * Flag to enable Android's `BuildConfig` generation (AGP's `buildFeatures.buildConfig`) for
     * this module. Android modules only: a Kotlin/JVM or KMP module gets a build config by
     * applying a generator plugin and declaring a [buildConfigField], since fluxo never applies or
     * versions a generator for the module.
     *
     * Set default with `android.defaults.buildfeatures.buildconfig` property, false if not set.
     *
     * Declaring a [buildConfigField] turns it on for Android modules.
     *
     * @see com.android.build.api.dsl.BuildFeatures.buildConfig
     */
    public var enableBuildConfig: Boolean

    /**
     * Adds the constant [name] to this module's generated build config, one declaration for
     * every module type: Android app and library modules get it in Android's `BuildConfig`
     * (lazily, for every variant); Kotlin/JVM and KMP modules get it from the generator plugin
     * the module applies, `com.github.gmazzo.buildconfig` or `com.codingfeline.buildkonfig`
     * (BuildKonfig resolves values at configuration and gets the namespace as its default
     * `packageName`; fluxo warns when no generator is applied). With BuildKonfig, declare fields
     * in the `fkcSetup*` config block: it merges them in its own `afterEvaluate`, which runs
     * before any later block could add more, so a later declaration gets a warning instead.
     * Values differing per Android build type or flavour stay in AGP's own DSL.
     *
     * Fields declared in a parent project apply to every module below it; a module's own field
     * of the same name wins.
     */
    public fun buildConfigField(name: String, value: String)

    /** @see buildConfigField */
    public fun buildConfigField(name: String, value: Boolean)

    /** @see buildConfigField */
    public fun buildConfigField(name: String, value: Int)

    /** @see buildConfigField */
    public fun buildConfigField(name: String, value: Long)

    /**
     * Lazy form of [buildConfigField]: [value] is resolved only when a generator needs it, so a
     * costly value (a `providers.exec` of git) costs nothing in builds that generate no config.
     * [type] is `String::class`, `Boolean::class`, `Int::class` or `Long::class`; any other
     * fails the build at configuration, naming the field. The type is declared, not read from
     * the value, because the generators need it before the value exists.
     */
    public fun <T : Any> buildConfigField(name: String, type: KClass<T>, value: Provider<out T>)


    // region Verification, Linting, and Formatting

    /**
     * Flag to turn on ALL the set of verification features, like Detekt, Spotless, and so on.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     *
     * @see enableSpotless
     * @see enableDetektCompilerPlugin
     */
    public var setupVerification: Boolean

    /**
     * Alias for [setupVerification]
     */
    public var enableVerification: Boolean
        get() = setupVerification
        set(value) {
            setupVerification = value
        }


    /**
     * Flag to turn on the Detekt compiler plugin.
     * IT MAY BE HIGHLY UNSTABLE!
     *
     * Detekt 1 only: Detekt 2 has no compiler plugin, so a module on it gets a warning and runs
     * its usual Detekt tasks.
     *
     * Can be disabled by the [setupVerification] flag.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     *
     * @see setupVerification
     */
    @set:Incubating
    public var enableDetektCompilerPlugin: Boolean?

    /**
     * Flag to turn on the Detekt autocorrect feature.
     *
     * Disabled by default as can lead to compatibility errors
     * before every tool is compatible with the latest Kotlin updates.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     *
     * @see setupVerification
     */
    @set:Incubating
    public var enableDetektAutoCorrect: Boolean?


    /**
     * Flag to turn on the Android Lint setup for non-Android modules.
     * Can be disabled by the [setupVerification] flag.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     *
     * @see setupVerification
     */
    public var enableGenericAndroidLint: Boolean

    /**
     * Flag to make every Android Lint issue of the module fail `check`. Warnings count too
     * (`warningsAsErrors`), so only issues registered in the module's `lint-baseline.xml`
     * (written by `updateLintBaseline`) pass. The baseline is read on every run, local and CI
     * alike, so a local `check` gives the same verdict as CI. The failure comes once, from the
     * root `mergeLintSarif` task at the end of the build, listing every module's issues; no
     * module's Lint stops the build early.
     *
     * When `false`, the module's Lint only reports, and fails `check` only on calls above
     * `minSdk` (`NewApi`).
     *
     * Inherited from the parent project if not set.
     * Default value: `true`.
     *
     * @see setupVerification
     */
    public var failOnLintIssues: Boolean

    /**
     * Flag to fail `check` (root `mergeLintSarif`) when the module's `lint-baseline.xml`
     * holds an issue that must be fixed rather than accepted: runtime failures (`NewApi`,
     * `RestrictedApi`, broken string formats, …), translation gaps, and the "newer version
     * available" family, whose entries stop matching when upstream releases. A baseline applies
     * to every issue alike, so one `updateLintBaseline` would otherwise hide such a defect.
     *
     * Inherited from the parent project if not set.
     * Default value: `true`.
     *
     * @see failOnLintIssues
     */
    public var verifyLintBaseline: Boolean

    /**
     * Detekt rule ids (e.g. `ForbiddenImport`) whose findings must be fixed, never accepted
     * into the module's `detekt-baseline.xml`. `detektBaselineMerge` drops them from the
     * regenerated baseline, and `check` (root `mergeDetektSarif`) fails, listing every such
     * entry, when a committed baseline still holds one.
     *
     * Inherited from the parent project if not set.
     * Default value: empty.
     */
    public var detektRulesNeverBaselined: Set<String>

    /**
     * Path of this build's own Detekt rules module (e.g. `":detekt-rules"`), added to
     * `detektPlugins` of every other module, so custom rules run in every Detekt task without
     * a line per module. The rules module itself doesn't get it (that would be a cycle).
     *
     * Inherited from the parent project if not set.
     * Default value: `null` (no in-build rules module).
     */
    public var detektRulesProject: String?

    /**
     * Android Lint issue ids (e.g. `MissingPermission`) whose findings must be fixed, never
     * accepted into the module's `lint-baseline.xml`, on top of the runtime-failure and
     * translation ids fluxo never baselines (see [verifyLintBaseline]). `updateLintBaseline`
     * drops them from the regenerated baseline, and `check` (root `mergeLintSarif`) fails, listing
     * them, when a committed baseline still holds one. Add an id once its findings are fixed, so
     * the debt can only shrink.
     *
     * Inherited from the parent project if not set.
     * Default value: empty.
     */
    public var lintRulesNeverBaselined: Set<String>

    /**
     * Flag for a Kotlin/JVM module whose code ships inside Android apps: `check` then runs
     * Android Lint's `NewApi` on it at [androidMinSdk][FluxoConfigurationExtensionAndroid.androidMinSdk],
     * catching JDK methods Android added later (they compile, then crash on older devices). Leave
     * it off for modules that never run on a device: an Android floor flags valid JDK calls there.
     * Needs AGP on the build classpath. Backported (desugared) APIs read as findings; accept such
     * a call with `@SuppressLint("NewApi")`.
     *
     * Such a module also compiles for the Java version of Android modules (11) instead of 17,
     * unless `jvmTarget` is set: Android code can't inline functions built for a newer one. Its
     * tests compile for 17, as they never run on a device.
     *
     * It has no effect in a multiplatform module: add an Android target there, whose Lint makes
     * the same check.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     */
    public var verifyAndroidApiFloor: Boolean

    /**
     * Flag to set up Detekt: plugin, config discovery, rule packs, baselines and the root
     * `mergeDetektSarif` verdict. Android Lint and the rest of verification don't depend on it.
     * To add to fluxo's setup (custom rule jars via `detektPlugins`, extra config layers, own
     * gates), keep it on and configure Detekt's tasks as usual; turn it off only when the module
     * must not run Detekt through fluxo at all.
     *
     * Inherited from the parent project if not set.
     * Default value: `true`.
     *
     * @see setupVerification
     */
    public var enableDetekt: Boolean


    /**
     * Flag to turn on the Spotless setup.
     * Can be disabled by the [setupVerification] flag.
     *
     * Inherited from the parent project if not set.
     * Default value: `false`.
     *
     * @see setupVerification
     */
    public var enableSpotless: Boolean


    /**
     * Flag to apply the Gradle Doctor plugin.
     *
     * Only applicable for the root module.
     * Default value: `false`.
     *
     * Tuning Doctor's checks: when this is `true` we apply
     * [`com.osacky.doctor`](https://runningcode.github.io/gradle-doctor/)
     * to the root project. Configure it via the standard
     * `doctor { … }` extension on the root project — e.g.:
     *
     * ```kotlin
     * // root build.gradle.kts
     * plugins { id("io.github.fluxo-kt.fluxo-kmp-conf") }
     * fluxoConfiguration { enableGradleDoctor = true }
     * doctor {
     *     javaHome { ensureJavaHomeMatches.set(false) }
     * }
     * ```
     *
     * No fluxo-side wrapper API is provided — Doctor's own DSL is
     * type-safe, IDE-completable, and stable; wrapping it would just
     * mirror its surface.
     *
     * @see setupVerification
     */
    public var enableGradleDoctor: Boolean

    // endregion
}
