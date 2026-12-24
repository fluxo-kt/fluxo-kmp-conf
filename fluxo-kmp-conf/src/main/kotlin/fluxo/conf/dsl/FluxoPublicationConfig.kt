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

    // The default for consumers' modules, unrelated to the license of this plugin itself: changing
    // it would silently relicense every library that relies on it.
    public var licenseName: String? = "The Apache License, Version 2.0",
    public var licenseUrl: String? = "https://www.apache.org/licenses/LICENSE-2.0.txt",

    /**
     * Whether a Maven Central upload (Vanniktech) is released as soon as Central validates it.
     * `false` stops at validation: the deployment waits in the Central Portal until someone
     * presses "Publish" there, a last look before a release that can't be deleted.
     */
    public var automaticRelease: Boolean = true,
) {
    public val isSigningEnabled: Boolean
        get() = !signingKey.isNullOrEmpty()
}
