package fluxo.conf.pub

import com.vanniktech.maven.publish.AndroidMultiVariantLibrary
import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.DeploymentValidation
import com.vanniktech.maven.publish.GradlePlugin
import com.vanniktech.maven.publish.GradlePublishPlugin
import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavaPlatform
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar
import com.vanniktech.maven.publish.VersionCatalog
import envOrPropValue
import fluxo.conf.data.BuildConstants.GRADLE_PLUGIN_PUBLISH_PLUGIN_ID
import fluxo.conf.dsl.FluxoPublicationConfig
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.android.ANDROID_LIB_PLUGIN_ID
import fluxo.conf.impl.android.DEBUG
import fluxo.conf.impl.android.RELEASE
import fluxo.conf.impl.configureExtension
import fluxo.conf.impl.getByName
import fluxo.conf.impl.kotlin.KOTLIN_JVM_PLUGIN_ID
import fluxo.conf.impl.kotlin.KOTLIN_MPP_PLUGIN_ID
import fluxo.conf.impl.kotlin.mppExtOrNull
import fluxo.conf.impl.withType
import fluxo.log.l
import fluxo.log.logDecision
import fluxo.log.w
import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.plugins.signing.SigningExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinAndroidTarget

// https://vanniktech.github.io/gradle-maven-publish-plugin/central/
// https://vanniktech.github.io/gradle-maven-publish-plugin/other/
// https://vanniktech.github.io/gradle-maven-publish-plugin/what/


/**
 *
 * @see com.vanniktech.maven.publish.MavenPublishPlugin
 * @see com.vanniktech.maven.publish.MavenPublishBasePlugin
 * @see org.gradle.api.publish.maven.plugins.MavenPublishPlugin
 * @see MavenPublishBaseExtension.configureBasedOnAppliedPlugins
 */
@Suppress("CyclomaticComplexMethod", "ReturnCount", "LongMethod")
internal fun MavenPublishBaseExtension.setupVanniktechPublication(
    p: Project,
    config: FluxoPublicationConfig,
    conf: FluxoConfigurationExtensionImpl,
) {
    // Vaniktech already can set everything up based on applied plugins,
    // but let's be sure, plus add some additional configuration here.

    /** @see MavenPublishBaseExtension.configureBasedOnAppliedPlugins */
    val plugins = p.plugins
    val mode = conf.modeOrNull
    when {
        mode == ConfigurationType.KOTLIN_MULTIPLATFORM ||
            plugins.hasPlugin(KOTLIN_MPP_PLUGIN_ID) -> {
            // TODO: Distinguish between common and platform-specific publications
            if (!conf.ctx.isTargetEnabled(KmpTargetCode.COMMON)) {
                return
            }
            setupVanniktechKmpPublication(conf, p, config)
        }

        mode == ConfigurationType.ANDROID_LIB || plugins.hasPlugin(ANDROID_LIB_PLUGIN_ID) -> {
            if (!conf.ctx.isTargetEnabled(KmpTargetCode.ANDROID)) {
                return
            }
            setupVanniktechAndroidLibPublication(p, config, conf)
        }

        else -> {
            if (!conf.ctx.isTargetEnabled(KmpTargetCode.JVM)) {
                return
            }
            when {
                plugins.hasPlugin(GRADLE_PLUGIN_PUBLISH_PLUGIN_ID) ->
                    configure(GradlePublishPlugin())

                // The module builds without plugin-publish too (`setupGradlePublishPlugin`).
                mode == ConfigurationType.GRADLE_PLUGIN ->
                    configure(GradlePlugin(vanniktechJavaDocOption(p, config, conf)))

                mode == ConfigurationType.KOTLIN_JVM ||
                    plugins.hasPlugin(KOTLIN_JVM_PLUGIN_ID) ->
                    setupVanniktechKotlinJvmPublication(p, config, conf)

                plugins.hasPlugin("java-gradle-plugin") ->
                    configure(GradlePlugin(vanniktechJavaDocOption(p, config, conf)))

                plugins.hasPlugin("java-library") || plugins.hasPlugin("java") ->
                    configure(JavaLibrary(vanniktechJavaDocOption(p, config, conf)))

                plugins.hasPlugin("java-platform") -> configure(JavaPlatform())
                plugins.hasPlugin("version-catalog") -> configure(VersionCatalog())

                else -> p.logger.w("No compatible plugin found in project ${p.path} for publishing")
            }
        }
    }

    coordinates(config.group, config.projectName, config.version)
    pom { setupPublicationPom(p, config) }

    // Set up a local test repo,
    // Vanniktech's plugin handles remote repos.
    val publishing = p.extensions.getByName<PublishingExtension>(PUBLISHING_EXT_NAME)
    conf.ctx.setupPublishingRepositories(p, config, publishing, mavenRemoteRepo = false)
    p.validateSignedReleaseBeforeRemotePublish(config)

    if (getIfSigningEnabled(config)) {
        p.logger.l("setup publications signing configuration")

        // Set Vanniktech's props first as a compatibility measure.
        val extra = p.extensions.extraProperties
        config.signingKey?.let { extra["signingInMemoryKey"] = it }
        config.signingKeyId?.takeUnless(String::isBlank)
            ?.let { extra["signingInMemoryKeyId"] = it }
        config.signingPassword?.let { extra["signingInMemoryKeyPassword"] = it }

        // Before our own key setup: this sets the raw `signingInMemoryKey` property as the key,
        // and the last key set wins. Ours is repaired (`normalizeSigningKey`).
        signAllPublications()
        p.configureExtension<SigningExtension>(name = SIGNING_EXT_NAME) {
            configureInMemoryPgpKeys(config)
            if (!config.isSnapshot) {
                isRequired = true
            }
        }
    }

    if (mode == ConfigurationType.GRADLE_PLUGIN) {
        p.gradlePluginExt.apply {
            (config.projectUrl ?: config.publicationUrl)
                ?.let { website.set(it) }
            config.publicationUrl?.let { vcsUrl.set(it) }
        }
    }

    when {
        mode == ConfigurationType.IDEA_PLUGIN -> {}

        // Gradle resolves plugins from the Plugin Portal by default, so a copy on Central has no
        // reader, can never be deleted and spends the monthly limits Central counts for the
        // whole organization.
        mode == ConfigurationType.GRADLE_PLUGIN ||
            plugins.hasPlugin(GRADLE_PLUGIN_PUBLISH_PLUGIN_ID) ||
            plugins.hasPlugin("java-gradle-plugin") ->
            conf.ctx.logDecision(
                p,
                setting = "Maven Central publication",
                value = "off",
                reason = "Gradle plugins are published to the Plugin Portal",
                howToChange = "call `mavenPublishing { publishToMavenCentral() }` to add it",
            )

        // Vanniktech 0.34+ dropped the `host` parameter (OSSRH retired 2025-06-30);
        // Central Portal is the sole publish target.
        else -> publishToCentral(config)
    }
}


private const val ANDROID_VARIANT_TO_PUBLISH_KEY = "ANDROID_VARIANT_TO_PUBLISH"

private fun MavenPublishBaseExtension.setupVanniktechKmpPublication(
    conf: FluxoConfigurationExtensionImpl,
    p: Project,
    config: FluxoPublicationConfig,
) {
    val variant = p.envOrPropValue(ANDROID_VARIANT_TO_PUBLISH_KEY)
    val androidVariantsToPublish = when {
        variant.isNullOrEmpty() -> listOf(RELEASE, DEBUG)
        else -> listOf(variant)
    }
    val javadocJar = vanniktechJavaDocOption(
        p = p,
        config = config,
        conf = conf,
        plainJavadocSupported = false,
        applyDokka = true,
    )
    // Vanniktech 0.35 deprecated the `androidVariantsToPublish`-carrying constructors;
    // their bodies just set `KotlinAndroidTarget.publishLibraryVariants` for us, so we
    // do that directly and use the undeprecated 2-arg constructor. Behaviour-preserves
    // the prior `forceAndroidVariantsIfNotEmpty = true` semantics: this writer runs
    // unconditionally, overriding any consumer-side `publishLibraryVariants` because
    // `ANDROID_VARIANT_TO_PUBLISH` is the publication-time control knob.
    p.mppExtOrNull?.targets?.withType<KotlinAndroidTarget>()?.configureEach {
        publishLibraryVariants = androidVariantsToPublish
    }
    configure(KotlinMultiplatform(javadocJar = javadocJar, sourcesJar = SourcesJar.Sources()))
}

private fun MavenPublishBaseExtension.setupVanniktechAndroidLibPublication(
    p: Project,
    config: FluxoPublicationConfig,
    conf: FluxoConfigurationExtensionImpl,
) {
    // Vanniktech 0.36 dropped the convenience constructors that defaulted
    // JavadocJar/SourcesJar; resolving javadoc through the same helper as the
    // KMP/JVM/Plugin paths keeps the consumer's Dokka choice the single source
    // of truth across every publish target type.
    val javadocJar = vanniktechJavaDocOption(p, config, conf)
    val sourcesJar = SourcesJar.Sources()
    val variant = p.envOrPropValue(ANDROID_VARIANT_TO_PUBLISH_KEY)
    val platform = when {
        variant.isNullOrEmpty() -> AndroidMultiVariantLibrary(javadocJar, sourcesJar)
        else -> AndroidSingleVariantLibrary(javadocJar, sourcesJar, variant)
    }
    configure(platform)
}

private fun MavenPublishBaseExtension.setupVanniktechKotlinJvmPublication(
    p: Project,
    config: FluxoPublicationConfig,
    conf: FluxoConfigurationExtensionImpl,
) {
    val javadocJar = vanniktechJavaDocOption(
        p = p,
        config = config,
        conf = conf,
        applyDokka = true,
    )
    configure(KotlinJvm(javadocJar))
}

/**
 * The build waits only until Central validates the deployment: that is the last point where a
 * defect in the upload (signature, POM, missing file) can still fail it. Waiting for
 * `PUBLISHED` adds only Central's own publishing queue, which has outlasted an hour, so a
 * release build failed after Central already accepted it and skipped every step after the
 * upload. Whoever needs the files served waits for them on Central itself, outside the
 * irreversible publish step. A manual release ([FluxoPublicationConfig.automaticRelease]
 * `false`) could not wait longer anyway: nobody has pressed "Publish" yet.
 */
private fun MavenPublishBaseExtension.publishToCentral(config: FluxoPublicationConfig) {
    publishToMavenCentral(
        automaticRelease = config.automaticRelease,
        validateDeployment = DeploymentValidation.VALIDATED,
    )
}

internal const val VANNIKTECH_MAVEN_PUBLISH_PLUGIN_ID = "com.vanniktech.maven.publish"
internal const val VANNIKTECH_MAVEN_PUBLISH_BASE_PLUGIN_ID = "com.vanniktech.maven.publish.base"
