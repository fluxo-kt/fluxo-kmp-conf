package fluxo.conf.pub

import com.android.build.api.variant.LibraryAndroidComponentsExtension
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.dsl.FluxoPublicationConfig
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.impl.android.DEBUG
import fluxo.conf.impl.android.RELEASE
import fluxo.conf.impl.create
import fluxo.log.l
import fluxo.log.w
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.publish.maven.MavenPublication

/** Variants FKC publishes, with the suffix of each one's artifactId. */
private val PUBLISHED_VARIANTS = mapOf(DEBUG to "-$DEBUG", RELEASE to "")

/**
 * Asks AGP for what [setupPublicationAndroidLibrary] publishes: one component per variant, with
 * its sources jar. Unasked, AGP 9 creates none, and on AGP 8 only Kotlin's own stands in.
 *
 * Call it while the module is being set up, as AGP takes no such requests later. The callback runs
 * after the module's script, so a variant the consumer already asked for stays theirs, and
 * Vanniktech's plugin, which asks for variants itself, is known by then.
 */
internal fun FluxoKmpConfContext.requestAndroidLibraryComponents(
    conf: FluxoConfigurationExtensionImpl,
) {
    if (conf.modeOrNull !== ConfigurationType.ANDROID_LIB ||
        !isTargetEnabled(KmpTargetCode.ANDROID)
    ) {
        return
    }
    val p = conf.project
    val android = p.extensions.getByType(LibraryAndroidComponentsExtension::class.java)
    android.finalizeDsl { dsl ->
        if (conf.useVanniktechPublish != false && p.appliesVanniktechPublish()) return@finalizeDsl
        for (variant in PUBLISHED_VARIANTS.keys) {
            try {
                dsl.publishing.singleVariant(variant) { withSourcesJar() }
            } catch (e: RuntimeException) {
                // AGP can't be asked what the consumer requested, and rejects a second request.
                p.logger.l("keep the '$variant' publishing variant of the build script ($e)")
            }
        }
    }
}

internal fun FluxoKmpConfContext.setupPublicationAndroidLibrary(
    p: Project,
    config: FluxoPublicationConfig,
    useDokka: Boolean,
) {
    if (!isTargetEnabled(KmpTargetCode.ANDROID)) {
        return
    }

    val publishing = p.applyMavenPublishPlugin(config)
    val javadocTask = setupJavadocTask(p, config, useDokka = useDokka)

    // AGP creates the components after the module's script, in its own `afterEvaluate`.
    p.afterEvaluate {
        val publications = publishing.publications
        for ((variant, artifactIdSuffix) in PUBLISHED_VARIANTS) {
            val component = components.findByName(variant) ?: continue
            if (publications.findByName(variant) != null) continue
            publications.create<MavenPublication>(variant) {
                from(component)
                if (artifacts.none { it.classifier == JAVADOC_CLASSIFIER }) artifact(javadocTask)

                groupId = config.group
                version = config.version
                artifactId = (config.projectName ?: p.name) + artifactIdSuffix
                setupPublicationPom(p, config)
            }
        }
        if (publications.isEmpty()) reportNothingToPublish(p)
    }

    setupPublicationRepositoryAndSigning(p, config, publishing)
}

private const val JAVADOC_CLASSIFIER = "javadoc"

/** Product flavours rename the variants (`freeRelease`), and which of them to ship is a choice. */
private fun FluxoKmpConfContext.reportNothingToPublish(p: Project) {
    val message = "FluxoKMPConf publishes the `$DEBUG` and `$RELEASE` variants of an Android " +
        "library, and '${p.path}' has neither, so nothing is published. With product flavours, " +
        "apply `id(\"$VANNIKTECH_MAVEN_PUBLISH_PLUGIN_ID\")` to publish every variant, or " +
        "create the publications yourself."
    if (buildPublishes) throw GradleException(message)
    p.logger.w(message)
}
