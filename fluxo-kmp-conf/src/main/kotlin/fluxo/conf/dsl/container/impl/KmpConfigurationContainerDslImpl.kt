package fluxo.conf.dsl.container.impl

import fluxo.conf.dsl.container.Container
import fluxo.conf.dsl.container.KmpConfigurationContainerDsl
import fluxo.conf.dsl.container.KotlinTargetContainer
import fluxo.conf.dsl.container.impl.custom.CommonActionContainer
import fluxo.conf.dsl.container.impl.custom.KotlinMultiplatformActionContainer
import fluxo.conf.dsl.container.impl.custom.KotlinProjectActionContainer
import fluxo.conf.dsl.container.impl.target.TargetAndroidContainer
import fluxo.conf.dsl.container.impl.target.TargetAndroidNativeContainer
import fluxo.conf.dsl.container.impl.target.TargetAppleIosContainer
import fluxo.conf.dsl.container.impl.target.TargetAppleMacosContainer
import fluxo.conf.dsl.container.impl.target.TargetAppleTvosContainer
import fluxo.conf.dsl.container.impl.target.TargetAppleWatchosContainer
import fluxo.conf.dsl.container.impl.target.TargetJsContainer
import fluxo.conf.dsl.container.impl.target.TargetJvmContainer
import fluxo.conf.dsl.container.impl.target.TargetLinuxContainer
import fluxo.conf.dsl.container.impl.target.TargetMingwContainer
import fluxo.conf.dsl.container.impl.target.TargetWasmContainer
import fluxoKmpConf
import org.gradle.api.Action
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinHierarchyTemplate
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import skipAppleTestsHostCannotRun
import skipTestLinksNoRunUses

internal class KmpConfigurationContainerDslImpl(
    override val holder: ContainerHolder,
) : KmpConfigurationContainerDsl,
    TargetJvmContainer.Configure,
    TargetAndroidContainer.Configure,
    TargetJsContainer.Configure,
    TargetAppleIosContainer.Configure,
    TargetAppleMacosContainer.Configure,
    TargetAppleTvosContainer.Configure,
    TargetAppleWatchosContainer.Configure,
    TargetLinuxContainer.Configure,
    TargetMingwContainer.Configure,
    TargetWasmContainer.Configure,
    TargetAndroidNativeContainer.Configure {

    override fun <T : KotlinTargetContainer<KotlinTarget>> onTarget(
        type: Class<T>,
        action: Action<in T>,
    ) {
        holder.containers.withType(type, action)
    }


    override fun common(action: Container.() -> Unit) {
        holder.configureCustom(
            CommonActionContainer.NAME,
            ::CommonActionContainer,
            action,
        )
    }

    override fun kotlin(action: KotlinProjectExtension.() -> Unit) {
        holder.configureCustom(
            KotlinProjectActionContainer.NAME,
            ::KotlinProjectActionContainer,
            action,
        )
    }

    override fun kotlinMultiplatform(action: KotlinMultiplatformExtension.() -> Unit) {
        holder.configureCustom(
            KotlinMultiplatformActionContainer.NAME,
            ::KotlinMultiplatformActionContainer,
            action,
        )
    }

    /**
     *
     * @see org.jetbrains.kotlin.gradle.plugin.KotlinHierarchyTemplate.Templates.default
     * @see org.jetbrains.kotlin.gradle.plugin.defaultKotlinHierarchyTemplate
     * @see org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension.targetHierarchy
     * @see org.jetbrains.kotlin.gradle.dsl.KotlinTargetHierarchyDsl.default
     */
    @Suppress("CyclomaticComplexMethod")
    override fun allDefaultTargets(
        jvm: Boolean,
        android: Boolean,

        apple: Boolean,
        ios: Boolean,
        watchos: Boolean,
        tvos: Boolean,
        macos: Boolean,

        linux: Boolean,
        mingw: Boolean,

        js: Boolean,
        wasm: Boolean,
        wasmWasi: Boolean,
    ) {
        // KotlinMultiplatformExtension.targetHierarchy
        // https://kotlinlang.org/docs/whatsnew1820.html#new-approach-to-source-set-hierarchy

        // A group: only targets the consumer's Kotlin fully supports (ContainerHolder.group).
        holder.group {
            if (jvm) jvm()
            if (android) androidLibrary()
            if (js) js()

            if (ios) ios()
            if (watchos) watchos()
            if (tvos) tvos()
            if (macos) macos()

            if (linux) linux()
            if (mingw) mingw()

            @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
            if (wasm) {
                wasmJs()
                // WASI target has been available since Kotlin 1.9.20.
                // Both WASI and JS can have been used together since Kotlin 2.0.
                // Both predicates are unconditionally true under the consumer floor (Kotlin 2.1+).
                if (wasmWasi) wasmWasi()
            }
        }

        kotlinMultiplatform {
            // Apply the extended default hierarchy explicitly (needed after 1.9.20-RC).
            // It creates, for example, the iosMain source set.
            // https://kotlinlang.org/docs/whatsnew1920.html#set-up-the-target-hierarchy.
            @OptIn(ExperimentalKotlinGradlePluginApi::class)
            applyDefaultHierarchyTemplate(KotlinHierarchyTemplate.fluxoKmpConf)

            skipAppleTestsHostCannotRun()
            skipTestLinksNoRunUses()
        }
    }
}
