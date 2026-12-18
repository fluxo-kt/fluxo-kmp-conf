package fluxo.conf.dsl.container.impl.target

import fluxo.conf.dsl.container.impl.ContainerContext
import fluxo.conf.dsl.container.impl.ContainerHolderAware
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.container.impl.KmpTargetCode.TVOS_SIMULATOR_ARM64
import fluxo.conf.dsl.container.impl.KmpTargetContainerImpl
import fluxo.conf.dsl.container.target.AppleTvosTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget as KNT
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTargetWithSimulatorTests as KNTS

internal abstract class TargetAppleTvosContainer<T : KNT>(
    context: ContainerContext,
    name: String,
) : KmpTargetContainerImpl<T>(context, name, APPLE_TVOS_SORT_ORDER),
    KmpTargetContainerImpl.NonJvm.Native.Nix.Apple.Tvos<T>,
    AppleTvosTarget<T> {

    interface Configure : AppleTvosTarget.Configure, ContainerHolderAware {

        /** Adds only targets the consumer's Kotlin fully supports, see [ContainerHolder.group]. */
        override fun tvos(configure: AppleTvosTarget<KNT>.() -> Unit) =
            holder.group { super.tvos(configure) }

        override fun tvosArm64(targetName: String, configure: AppleTvosTarget<KNT>.() -> Unit) {
            holder.configure(targetName, ::Arm64, KmpTargetCode.TVOS_ARM64, configure)
        }

        override fun tvosSimulatorArm64(
            targetName: String,
            configure: AppleTvosTarget<KNTS>.() -> Unit,
        ) {
            holder.configure(targetName, ::SimulatorArm64, TVOS_SIMULATOR_ARM64, configure)
        }

        override fun tvosX64(targetName: String, configure: AppleTvosTarget<KNTS>.() -> Unit) {
            holder.configure(targetName, ::X64, KmpTargetCode.TVOS_X64, configure)
        }
    }


    class Arm64(context: ContainerContext, targetName: String) :
        TargetAppleTvosContainer<KNT>(context, targetName) {

        override fun KotlinMultiplatformExtension.createTarget() = createTarget(::tvosArm64)
    }

    class X64(context: ContainerContext, targetName: String) :
        TargetAppleTvosContainer<KNTS>(context, targetName) {

        // Deprecated upstream (Kotlin native tier 3; ERROR level from Kotlin 2.5), but still
        // a working target on older KGP and when asked for: it exists at runtime on every KGP.
        @Suppress("DEPRECATION", "DEPRECATION_ERROR")
        override fun KotlinMultiplatformExtension.createTarget() = createTarget(::tvosX64)
    }

    class SimulatorArm64(context: ContainerContext, targetName: String) :
        TargetAppleTvosContainer<KNTS>(context, targetName) {

        override fun KotlinMultiplatformExtension.createTarget() =
            createTarget(::tvosSimulatorArm64)
    }
}
