package fluxo.conf.dsl.container.impl.target

import fluxo.conf.dsl.container.impl.ContainerContext
import fluxo.conf.dsl.container.impl.ContainerHolderAware
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.container.impl.KmpTargetContainerImpl
import fluxo.conf.dsl.container.target.AppleMacosTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTargetWithHostTests

internal abstract class TargetAppleMacosContainer(
    context: ContainerContext,
    name: String,
) : KmpTargetContainerImpl<KotlinNativeTargetWithHostTests>(context, name, APPLE_MACOS_SORT_ORDER),
    KmpTargetContainerImpl.NonJvm.Native.Nix.Apple.Macos,
    AppleMacosTarget {

    interface Configure : AppleMacosTarget.Configure, ContainerHolderAware {

        /** Adds only targets the consumer's Kotlin fully supports, see [ContainerHolder.group]. */
        override fun macos(configure: AppleMacosTarget.() -> Unit) =
            holder.group { super.macos(configure) }

        override fun macosArm64(targetName: String, configure: AppleMacosTarget.() -> Unit) {
            holder.configure(targetName, ::Arm64, KmpTargetCode.MACOS_ARM64, configure)
        }

        override fun macosX64(targetName: String, configure: AppleMacosTarget.() -> Unit) {
            holder.configure(targetName, ::X64, KmpTargetCode.MACOS_X64, configure)
        }
    }


    class Arm64(context: ContainerContext, targetName: String) :
        TargetAppleMacosContainer(context, targetName) {

        override fun KotlinMultiplatformExtension.createTarget() = createTarget(::macosArm64)
    }

    class X64(context: ContainerContext, targetName: String) :
        TargetAppleMacosContainer(context, targetName) {

        // Deprecated upstream (Kotlin native tier 3; ERROR level from Kotlin 2.5), but still
        // a working target on older KGP and when asked for: it exists at runtime on every KGP.
        @Suppress("DEPRECATION", "DEPRECATION_ERROR")
        override fun KotlinMultiplatformExtension.createTarget() = createTarget(::macosX64)
    }
}
