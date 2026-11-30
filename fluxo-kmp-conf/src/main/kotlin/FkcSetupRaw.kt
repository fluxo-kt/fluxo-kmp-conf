@file:JvmName("Fkc")
@file:JvmMultifileClass

import fluxo.conf.dsl.FluxoConfigurationExtension
import fluxo.conf.dsl.fluxoConfiguration
import fluxo.conf.pub.setupPublication
import org.gradle.api.Action
import org.gradle.api.Project

/**
 * Lazily configures a module (Gradle [Project]) with no presets.
 *
 * A module without Kotlin that publishes (a `java-platform` BOM, a `version-catalog`) gets its
 * publication set up here when `enablePublication = true`, through the Vanniktech plugin.
 *
 * @receiver The [Project] to configure.
 *
 * @param config Configuration block for the [FluxoConfigurationExtension].
 */
@JvmName("setupRaw")
public fun Project.fkcSetupRaw(
    config: Action<in FluxoConfigurationExtension>,
) {
    fluxoConfiguration(config)
    // The Kotlin setups publish after configuring their targets; a module without Kotlin has
    // none, so nothing else would set up its publication, and it shipped with no group, version
    // or POM fields. setupPublication returns early unless enablePublication is true.
    for (id in arrayOf("java-platform", "version-catalog")) {
        pluginManager.withPlugin(id) {
            fluxoConfiguration?.let(::setupPublication)
        }
    }
}
