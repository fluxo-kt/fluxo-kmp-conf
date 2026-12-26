package fluxo.conf.dsl

import fluxo.artifact.dsl.ArtifactProcessingChain
import fluxo.artifact.dsl.ProcessorConfigR8
import fluxo.conf.impl.EMPTY_FUN

@FluxoKmpConfDsl
public interface FluxoConfigurationExtensionPublication : ArtifactProcessingChain {

    // Helpful links:
    // https://proandroiddev.com/publishing-android-libraries-to-mavencentral-in-2021-8ac9975c3e52
    // https://github.com/jveverka/java-11-examples/blob/b9819fe0/artefact-publishing-demo/test-artefact/README.md
    // https://motorro.medium.com/thanks-a-lot-for-this-step-by-step-instructions-f6fecbe5a4e6
    // https://central.sonatype.org/publish/requirements/gpg/

    // Second part:
    // https://central.sonatype.org/publish/publish-gradle/
    // https://central.sonatype.org/publish/publish-guide/#initial-setup
    // https://central.sonatype.org/publish/requirements/coordinates/#choose-your-coordinates
    // https://github.com/jonashackt/github-actions-release-maven
    // https://dev.to/kotlin/how-to-build-and-publish-a-kotlin-multiplatform-library-creating-your-first-library-1bp8


    /**
     * Flag to enable publication of this project.
     * Inherited from the parent project if not set.
     *
     * When neither this project nor a parent sets it, publication is on only in a project that
     * calls [publicationConfig] itself, so a shared config at the root publishes no module on
     * its own. `true` without any [publicationConfig] publishes with the derived defaults.
     * A benchmark module (kotlinx-benchmark or androidx.benchmark applied) ships nothing, so it
     * ignores the parent's value: only its own setting counts.
     */
    public var enablePublication: Boolean?

    /**
     * Flag to use Vanniktech's publication plugin
     * for publication configuration and management (recommended).
     *
     * Defaults to `true`.
     * fluxo can't apply the plugin itself: declare it in the module's `plugins {}`, and in a
     * build with several modules also in the root build script (`apply false`). Without it,
     * fluxo publishes with Gradle's `maven-publish` (no Maven Central tasks) and says so under
     * `FLUXO_EXPLAIN`.
     *
     * Libraries get Maven Central tasks. Gradle plugins get none: Gradle resolves them from the
     * Plugin Portal. A plugin that must be on Maven Central as well asks for it in its own build
     * script: `mavenPublishing { publishToMavenCentral() }`.
     *
     * [Vanniktech's maven-publish plugin](https://github.com/vanniktech/gradle-maven-publish-plugin)
     */
    public var useVanniktechPublish: Boolean?


    /**
     * The version for publication of this project.
     * Inherited from the parent project if not set.
     *
     * Auto set using the version names in toml version catalog:
     * `version`, `versionName`, `app`, `appVersion` or `v`.
     *
     * Defaults to `"unspecified"`.
     *
     * @see org.gradle.api.Project.getVersion
     */
    public var version: String

    /**
     * The group for publication of this project.
     * Inherited from the parent project if not set.
     *
     * Auto set using the version names in toml version catalog:
     * `group`, or `package`.
     *
     * Defaults to the project path with dots as separators.
     *
     * @see org.gradle.api.Project.getGroup
     */
    public var group: String

    /**
     * Description of this project, if any.
     *
     * @see org.gradle.api.Project.getDescription
     */
    public var description: String?

    /**
     * The name of the project.
     *
     * @FIXME: Should be a valid Maven identifier ([A-Za-z0-9_\-.]+).
     * @see org.gradle.api.Project.getName
     */
    public var projectName: String?


    public var defaultGitBranchName: String

    /**
     * For example: `namespace/name`. Don't use URLs!
     *
     * Besides the POM URLs, a published module with Dokka links each documented declaration to
     * its source at the published tag (`github.com/<githubProject>/blob/<scmTag>/…#L…`), so the
     * docs open the code that shipped. A Dokka source set that has its own `sourceLink` keeps it.
     */
    public var githubProject: String?


    /**
     * Flag to control reproducible artifact generation.
     *
     * Defaults to `true`. A SNAPSHOT version is then stamped with the current commit
     * (`1.2-abc1234-SNAPSHOT`) in builds that run a publishing task (`publish*`, `upload*`,
     * `deploy*`, `release*`, `ship*`, `distribute*`, `install*`); other builds keep the declared
     * version, so they never run git and keep the configuration cache across commits.
     *
     * @FIXME: Check with shrinker enabled.
     */
    public var reproducibleArtifacts: Boolean?


    /**
     * Flag to enable processing (shrinking/minification, optimization, shadowing) of the artifacts.
     *
     * Defaults to `true`.
     */
    public var processArtifacts: Boolean

    public fun shrink(configure: ProcessorConfigR8.() -> Unit = EMPTY_FUN): Unit =
        shrinkWithR8(configure)

    /**
     * Replaces the default jar in outgoingVariants with the processed one.
     *
     * `true` by default.
     *
     * Note: Because it replaces the existing jar, the variant will keep
     * the dependencies and attributes of the java component.
     * In particular, "org.gradle.dependency.bundling" will be "external" despite
     * the shrunken version can shade some dependencies.
     *
     * @see org.gradle.api.artifacts.dsl.ArtifactHandler for more details.
     * @see ArtifactProcessingChain for processors configuration.
     */
    public var replaceOutgoingJar: Boolean

    /**
     * Auto-generate ProGuard keep rules from API reports.
     *
     * `true` by default.
     *
     * @see fluxo.conf.dsl.FluxoConfigurationExtensionKotlin.enableApiValidation
     */
    public var autoGenerateKeepRulesFromApis: Boolean

    /**
     * Keep rule modifiers for all auto-kept classes.
     *
     * `,includedescriptorclasses` by default.
     *
     * @see fluxo.shrink.AUTOGEN_KEEP_MODIFIERS
     * @see autoGenerateKeepRulesFromApis
     */
    public var autoGenerateKeepModifier: String


    /**
     * Config for the project artifacts publication.
     */
    public var publicationConfig: FluxoPublicationConfig?

    /**
     * Reasonably configures the [FluxoPublicationConfig]
     * with provided values with possibility for customization.
     *
     * Enables publication of this project once called, unless [enablePublication] is `false`.
     *
     * @see publicationConfig
     */
    public fun publicationConfig(configure: FluxoPublicationConfig.() -> Unit = EMPTY_FUN)


    public companion object {
        public const val DEFAULT_BRANCH_NAME: String = "main"
    }
}
