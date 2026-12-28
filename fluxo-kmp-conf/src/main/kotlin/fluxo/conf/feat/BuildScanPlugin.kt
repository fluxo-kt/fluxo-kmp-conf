package fluxo.conf.feat

import com.gradle.develocity.agent.gradle.DevelocityConfiguration
import fluxo.conf.FluxoKmpConfContext
import fluxo.log.SHOW_DEBUG_LOGS
import fluxo.log.e
import fluxo.log.l

// Develocity: build scans, data to speed up build and improve build reliability.
// https://scans.gradle.com/plugin/
// https://plugins.gradle.org/plugin/com.gradle.develocity
internal fun FluxoKmpConfContext.prepareBuildScanPlugin(): Unit = project.run {
    try {
        // New and shiny Develocity plugin.
        val develocity = extensions.findByName("develocity")
        if (develocity != null && develocity is DevelocityConfiguration) {
            develocity.buildScan {
                publishing.onlyIf { false }
                termsOfUseUrl.set("https://gradle.com/help/legal-terms-of-use")
                termsOfUseAgree.set("yes")
                logger.l("Configured the build scan plugin (develocity)")
            }
        }
    } catch (e: Throwable) {
        if (SHOW_DEBUG_LOGS) {
            logger.e("Failed to configure the build scan plugin", e)
        }
    }
}
