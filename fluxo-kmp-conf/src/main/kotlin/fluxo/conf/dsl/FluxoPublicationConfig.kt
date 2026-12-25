package fluxo.conf.dsl

import fluxo.conf.dsl.FluxoConfigurationExtensionPublication.Companion.DEFAULT_BRANCH_NAME

// TODO: Make an immutable resulting class

@Suppress("LongParameterList")
public data class FluxoPublicationConfig(
    public var group: String,
    public var version: String,
    /** Artifact ID, basically */
    public var projectName: String? = null,

    public var inceptionYear: String? = null,

    public var projectDescription: String? = null,
    /** Project website or repository url */
    public var projectUrl: String? = null,
    /** `scm:git:https://..` url */
    public var scmUrl: String? = null,

    public var developerId: String? = null,
    public var developerName: String? = null,
    public var developerEmail: String? = null,

    /** PGP signing key */
    public var signingKey: String? = null,
    /** PGP signing key ID */
    public var signingKeyId: String? = null,
    /** PGP signing password */
    public var signingPassword: String? = null,

    /** Maven publishing repository username */
    public var repositoryUserName: String? = null,
    /** Maven publishing repository password */
    public var repositoryPassword: String? = null,

    /** VCS link to the specific publication (e.g., release tag) */
    public var publicationUrl: String? = projectUrl,
    public var isSnapshot: Boolean = version.contains("SNAPSHOT", ignoreCase = true),

    /**
     * VCS tag or branch name for publication.
     *
     * fluxo fills it in after the `publicationConfig { }` block, so reading it there gives `null`
     * unless the block has set it.
     */
    public var scmTag: String? = if (isSnapshot) DEFAULT_BRANCH_NAME else "v$version",

    /**
     * URL of an additional Maven repository to publish to (Artifactory, internal Nexus, etc.).
     *
     * `null` (default) means no extra repository is registered — the Vanniktech-driven
     * Central Portal upload path remains available independently.
     *
     * Historically defaulted to the Sonatype OSSRH staging/snapshots URLs, but OSSRH was
     * retired 2025-06-30 and Vanniktech 0.34+ publishes via Central Portal directly, so a
     * non-null default would silently target dead infrastructure. Set explicitly when
     * publishing to a custom mirror.
     */
    public var repositoryUrl: String? = null,

    /**
     * Name of the license in the published POM.
     *
     * `null` (default) takes it from the title of the `LICENSE` file (also `.txt`, `.md`) in the
     * module's directory or, without one there, the root project's. With no such file, it is the
     * Apache License 2.0. An empty string leaves the license out of the POM.
     */
    public var licenseName: String? = null,
    /**
     * Link to the license in the published POM.
     *
     * `null` (default) links to the `LICENSE` file on GitHub at the published [scmTag], when
     * `githubProject` is set, so a released version keeps the terms it shipped with. The Apache
     * License 2.0 gets its official link.
     */
    public var licenseUrl: String? = null,

    /**
     * Whether a Maven Central upload (Vanniktech) is released as soon as Central validates it.
     * `false` stops at validation: the deployment waits in the Central Portal until someone
     * presses "Publish" there, a last look before a release that can't be deleted.
     */
    public var automaticRelease: Boolean = true,

    /**
     * Whether the project's `LICENSE` and `NOTICE` files (also `.txt`, `.md`), the module's own or
     * else the root project's, are packed into `META-INF` of every jar, klib and AAR of a module
     * that publishes. Most licenses require their text in every copy.
     *
     * A build that packs the same files there itself still gets each of them once.
     */
    public var includeLicenseFiles: Boolean = true,
) {
    public val isSigningEnabled: Boolean
        get() = !signingKey.isNullOrEmpty()
}
