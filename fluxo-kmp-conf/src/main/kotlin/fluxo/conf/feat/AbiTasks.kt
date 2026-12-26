package fluxo.conf.feat

import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.log.logDecision
import org.gradle.api.Project

/** The task names of an ABI engine's check and update. */
internal class AbiTasks(val check: String, val update: String)

/**
 * Skips [abi], whose one dump covers every target that is [inDump], when KMP_TARGETS (or split
 * targets) leaves out such a target of this module: the check would compare a partial dump with the
 * full one and fail, and an update would drop the missing target's ABI. Kotlin's own engine dumps
 * all targets together, BCV only the klib ones. Targets are all known once tasks are realised.
 */
internal fun Project.skipPartialAbiDump(
    conf: FluxoConfigurationExtensionImpl,
    abi: AbiTasks,
    inDump: (KmpTargetCode) -> Boolean = { true },
) {
    val project = this
    var logged = false
    tasks.named { it == abi.check || it == abi.update }.configureEach {
        if (conf.kmpTargetsFilteredOut.none(inDump)) return@configureEach
        enabled = false
        if (logged) return@configureEach
        logged = true
        conf.ctx.logDecision(
            project = project,
            setting = "ABI check and dump",
            value = "skipped",
            reason = "KMP_TARGETS leaves out a target of this module, and the dump covers all",
            howToChange = "run without a target filter",
        )
    }
}
