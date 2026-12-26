@file:Suppress("TooManyFunctions")
@file:JvmName("Fkc")
@file:JvmMultifileClass

import fluxo.conf.dsl.container.impl.KmpTargetContainerImpl
import fluxo.conf.impl.MAIN_SOURCE_SET_NAME
import fluxo.conf.impl.MAIN_SOURCE_SET_POSTFIX
import fluxo.conf.impl.TEST_SOURCE_SET_NAME
import fluxo.conf.impl.TEST_SOURCE_SET_POSTFIX
import fluxo.conf.impl.android.isAndroidTarget
import fluxo.conf.impl.apiAndLog
import fluxo.conf.impl.compileOnlyAndLog
import fluxo.conf.impl.implementation
import fluxo.conf.impl.isTestRelated
import fluxo.conf.impl.kotlin
import fluxo.conf.impl.kotlin.KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION
import fluxo.conf.kmp.SourceSetBundle
import fluxo.log.w
import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadOnlyProperty
import org.gradle.api.GradleException
import org.gradle.api.NamedDomainObjectCollection
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Project
import org.gradle.api.artifacts.Dependency
import org.jetbrains.kotlin.gradle.plugin.KotlinDependencyHandler
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetContainer
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinTargetsContainer
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

private const val IMPLEMENTATION_CONFIGURATION = "implementation"


// region Named source sets and bundles

/**
 * No need to make public, Kotlin plugin already covers it.
 *
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformSourceSetConventions.commonMain
 */
internal val NamedDomainObjectCollection<out KotlinSourceSet>.commonMain: KotlinSourceSet
    get() = getByName(KotlinSourceSet.COMMON_MAIN_SOURCE_SET_NAME)

/**
 * No need to make public, Kotlin plugin already covers it.
 *
 * @see org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformSourceSetConventions.commonTest
 */
internal val NamedDomainObjectCollection<out KotlinSourceSet>.commonTest: KotlinSourceSet
    get() = getByName(KotlinSourceSet.COMMON_TEST_SOURCE_SET_NAME)

public val KotlinSourceSetContainer.common: SourceSetBundle
    get() = sourceSets.let { SourceSetBundle(it.commonMain, it.commonTest) }

public val NamedDomainObjectCollection<out KotlinSourceSet>.common: SourceSetBundle
    get() = SourceSetBundle(commonMain, commonTest)


// TODO: Create bundles once and reuse or at least make them lazy evaluatable.

/** Parent [SourceSetBundle] for all JVM-based targets (JVM, Android) */
public val KotlinSourceSetContainer.commonJvm: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.CommonJvm.COMMON_JVM)

/** Parent [SourceSetBundle] for all non-JVM targets (JS, Native) */
public val KotlinSourceSetContainer.commonNonJvm: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.NON_JVM)

/** Parent [SourceSetBundle] for all Kotlin/JS-based targets (JS, WASM) */
public val KotlinSourceSetContainer.commonJs: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.CommonJs.COMMON_JS)

/** Parent [SourceSetBundle] for all Kotlin/WASM-based targets (WASM-JS, WASM-WASI) */
public val KotlinSourceSetContainer.commonWasm: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.CommonJs.CommonWasm.COMMON_WASM)

/** Parent [SourceSetBundle] for all Kotlin/Native targets */
public val KotlinSourceSetContainer.commonNative: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.NATIVE)

/** Parent [SourceSetBundle] for all unix-like targets (Darwin/Apple, Linux, AndroidNative) */
public val KotlinSourceSetContainer.commonNix: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.NIX)

/** Parent [SourceSetBundle] for all Darwin/Apple-based targets (iOS, macOS, tvOS, watchOS) */
public val KotlinSourceSetContainer.commonApple: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.Apple.APPLE)

/** Parent [SourceSetBundle] for all iOS targets */
public val KotlinSourceSetContainer.commonIos: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.Apple.Ios.IOS)

/** Parent [SourceSetBundle] for all macOS targets */
public val KotlinSourceSetContainer.commonMacos: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.Apple.Macos.MACOS)

/** Parent [SourceSetBundle] for all tvOS targets */
public val KotlinSourceSetContainer.commonTvos: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.Apple.Tvos.TVOS)

/** Parent [SourceSetBundle] for all watchOS targets */
public val KotlinSourceSetContainer.commonWatchos: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.Apple.Watchos.WATCHOS)

/** Parent [SourceSetBundle] for all Linux targets */
public val KotlinSourceSetContainer.commonLinux: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.Linux.LINUX)

/** Parent [SourceSetBundle] for all Linux targets */
public val KotlinSourceSetContainer.commonAndroidNative: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Nix.AndroidNative.ANDROID_NATIVE)

/** Parent [SourceSetBundle] for all MinGW/Win targets */
public val KotlinSourceSetContainer.commonMingw: SourceSetBundle
    get() = sourceSets.bundle(KmpTargetContainerImpl.NonJvm.Native.Mingw.MINGW)

// endregion


// region Sets of source sets

/** [SourceSetBundle]s for all enabled targets */
public val <E> E.allSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = allTargetsSet

/** [SourceSetBundle]s for all enabled targets */
public val <E> E.allTargetsSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = toSourceSetBundles(targets)

/** androidJvm, jvm */
public val <E> E.javaSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = toSourceSetBundles(
        targets.matching {
            it.platformType == KotlinPlatformType.androidJvm ||
                it.platformType == KotlinPlatformType.jvm
        },
    )

/** androidJvm */
public val <E> E.androidSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = toSourceSetBundles(
        targets.matching { it.isAndroidTarget },
    )

/** js */
public val <E> E.jsSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = toSourceSetBundles(targets.matching { it.platformType == KotlinPlatformType.js })


/** All Kotlin/Native targets */
public val <E> E.nativeSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets()


public val <E> E.linuxSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.LINUX)

public val <E> E.mingwSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.MINGW)

public val <E> E.androidNativeSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.ANDROID)


/** All Apple (Darwin) targets */
public val <E> E.appleSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.IOS, Family.OSX, Family.WATCHOS, Family.TVOS)

/** All Apple (Darwin) targets */
public val <E> E.darwinSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = appleSet

public val <E> E.iosSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.IOS)

public val <E> E.watchosSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.WATCHOS)

public val <E> E.tvosSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.TVOS)

public val <E> E.macosSet: Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer
    get() = nativeSourceSets(Family.OSX)


@Suppress("EnumValuesSoftDeprecate")
private fun <E> E.nativeSourceSets(vararg families: Family = Family.values()): Set<SourceSetBundle>
    where E : KotlinSourceSetContainer, E : KotlinTargetsContainer =
    toSourceSetBundles(
        targets.filter { it is KotlinNativeTarget && it.konanTarget.family in families },
    )

private fun KotlinSourceSetContainer.toSourceSetBundles(
    targets: Iterable<KotlinTarget>,
): Set<SourceSetBundle> {
    return targets.mapNotNullTo(LinkedHashSet()) {
        when (it.platformType) {
            KotlinPlatformType.common -> null
            else -> bundleFor(it)
        }
    }
}

// endregion


// region SourceSetBundle utils

internal fun KotlinSourceSetContainer.bundleFor(target: KotlinTarget) = sourceSets.bundleFor(target)

internal fun NamedDomainObjectContainer<out KotlinSourceSet>.bundleFor(
    target: KotlinTarget,
    androidLayoutV2: Boolean? = null,
    isAndroid: Boolean = androidLayoutV2 != null,
): SourceSetBundle {
    val compilations = target.compilations
    return when {
        compilations.isEmpty() || androidLayoutV2 != null ->
            bundle(target.name, androidLayoutV2 = androidLayoutV2, isAndroid = isAndroid)

        else -> SourceSetBundle(
            main = compilations.getByName(MAIN_SOURCE_SET_NAME).defaultSourceSet,
            test = compilations.getByName(TEST_SOURCE_SET_NAME).defaultSourceSet,
        )
    }
}

public fun KotlinSourceSetContainer.bundle(
    name: String,
    androidLayoutV2: Boolean? = null,
    isAndroid: Boolean = androidLayoutV2 != null,
): SourceSetBundle = sourceSets.bundle(name, androidLayoutV2, isAndroid = isAndroid)

public fun NamedDomainObjectContainer<out KotlinSourceSet>.bundle(
    name: String,
    androidLayoutV2: Boolean? = null,
    isAndroid: Boolean = androidLayoutV2 != null,
): SourceSetBundle {
    val mainSourceSet = maybeCreate(name + MAIN_SOURCE_SET_POSTFIX)

    // region Support for androidSourceSetLayout v2
    // https://kotlinlang.org/docs/whatsnew18.html#kotlinsourceset-naming-schema
    /** @see fluxo.conf.dsl.container.impl.target.TargetAndroidContainer.setup */
    if (isAndroid) {
        val useV1 = androidLayoutV2?.not()
            ?: names.let { "androidAndroidTest" in it || "androidTest" in it }
        val instrumentedTest =
            maybeCreate(if (!useV1) "androidInstrumentedTest" else "androidAndroidTest")
        return SourceSetBundle(
            main = mainSourceSet,
            test = maybeCreate(if (!useV1) "androidUnitTest" else "androidTest"),
            moreTests = arrayOf(instrumentedTest),
            isAndroid = true,
        )
    }
    // endregion

    return SourceSetBundle(
        main = mainSourceSet,
        test = maybeCreate(name + TEST_SOURCE_SET_POSTFIX),
    )
}

/**
 *
 * @see kotlin.properties.PropertyDelegateProvider
 * @see kotlin.properties.ReadOnlyProperty
 */
public fun NamedDomainObjectContainer<out KotlinSourceSet>.bundle(
    name: String? = null,
): PropertyDelegateProvider<Any?, ReadOnlyProperty<Any?, SourceSetBundle>> =
    PropertyDelegateProvider { _, property ->
        val bundle = bundle(name = name ?: property.name)
        ReadOnlyProperty { _, _ -> bundle }
    }

public fun KotlinSourceSetContainer.bundle(
    name: String? = null,
): PropertyDelegateProvider<Any?, ReadOnlyProperty<Any?, SourceSetBundle>> =
    sourceSets.bundle(name)


// endregion


// region Dependecies declaration

public operator fun SourceSetBundle.plus(other: SourceSetBundle): Set<SourceSetBundle> =
    this + setOf(other)

public operator fun SourceSetBundle.plus(other: Set<SourceSetBundle>): Set<SourceSetBundle> =
    setOf(this) + other

@Deprecated(KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION)
public infix fun SourceSetBundle.dependsOn(other: SourceSetBundle) {
    main.dependsOn(other.main)
    val otherTest = other.test
    test.dependsOn(otherTest)
    moreTests?.forEach {
        it.dependsOn(otherTest)
    }
}

@Deprecated(KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION)
public infix fun Iterable<SourceSetBundle>.dependsOn(other: Iterable<SourceSetBundle>) {
    forEach { left ->
        other.forEach { right ->
            @Suppress("DEPRECATION")
            left.dependsOn(right)
        }
    }
}

@Deprecated(KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION)
@Suppress("DeprecatedCallableAddReplaceWith", "DEPRECATION")
public infix fun SourceSetBundle.dependsOn(other: Iterable<SourceSetBundle>) {
    listOf(this) dependsOn other
}

@Deprecated(KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION)
@Suppress("DeprecatedCallableAddReplaceWith", "DEPRECATION")
public infix fun Iterable<SourceSetBundle>.dependsOn(other: SourceSetBundle) {
    this dependsOn listOf(other)
}


@Deprecated(KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION)
@Suppress("DeprecatedCallableAddReplaceWith")
public infix fun KotlinSourceSet.dependsOn(other: SourceSetBundle) {
    dependsOn(if (isTestRelated()) other.test else other.main)
}

@JvmName("dependsOnBundles")
@Deprecated(KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION)
public infix fun KotlinSourceSet.dependsOn(other: Iterable<SourceSetBundle>) {
    other.forEach { right ->
        @Suppress("DEPRECATION")
        dependsOn(right)
    }
}

@Deprecated(KOTLIN_SOURCE_SETS_DEPENDS_ON_DEPRECATION)
public infix fun KotlinSourceSet.dependsOn(other: Iterable<KotlinSourceSet>) {
    other.forEach { right ->
        dependsOn(right)
    }
}


public val Iterable<SourceSetBundle>.main: List<KotlinSourceSet> get() = map { it.main }

public val Iterable<SourceSetBundle>.test: List<KotlinSourceSet> get() = map { it.test }

public infix fun Iterable<KotlinSourceSet>.dependencies(
    configure: KotlinDependencyHandler.() -> Unit,
) {
    forEach { left ->
        left.dependencies(configure)
    }
}


/**
 * Adds [dependencyNotation] to the `commonMain` source set of a KMP project.
 *
 * It is `compileOnly` for JVM and Android, so their consumers don't get it at runtime. JS, Wasm
 * and Native get it as `api` of their main source set: a klib needs its dependencies when
 * consumers compile against it, so those targets can't have compile-only dependencies (KGP
 * warns about them). Use it for dependencies a downstream plugin already provides at runtime
 * (e.g. the Compose runtime).
 *
 * @param project resolved from the receiver's first target when omitted.
 * @param addConstraint also pins the version via an `implementation` dependency constraint, when
 *   that configuration exists (absent for an android-only KMP graph, where the pin is skipped).
 */
public fun <E> E.commonCompileOnly(
    dependencyNotation: Any,
    project: Project? = null,
    addConstraint: Boolean = true,
) where E : KotlinSourceSetContainer, E : KotlinTargetsContainer {
    val p = try {
        project
            ?: targets.firstOrNull()?.project
            ?: throw NullPointerException("Please, provide project")
    } catch (e: Throwable) {
        throw GradleException(
            "Unable to add common compileOnly dependency '$dependencyNotation': $e",
            e,
        )
    }

    with(p) {
        val sourceSets = sourceSets
        sourceSets.commonMain.dependencies {
            compileOnlyAndLog(dependencyNotation)
        }
        targets.configureEach {
            when (platformType) {
                KotlinPlatformType.js, KotlinPlatformType.wasm, KotlinPlatformType.native ->
                    compilations.named(MAIN_SOURCE_SET_NAME) {
                        defaultSourceSet.dependencies { apiAndLog(dependencyNotation) }
                    }

                else -> {}
            }
        }

        if (addConstraint) {
            if (dependencyNotation is Dependency && dependencyNotation.version.isNullOrEmpty()) {
                p.logger.w(
                    "Dependency version is empty, " +
                        "can't add a constraint: $dependencyNotation",
                )
            } else if (configurations.findByName(IMPLEMENTATION_CONFIGURATION) != null) {
                implementation(dependencies.constraints, dependencyNotation)
            }
        }
    }
}

// endregion
