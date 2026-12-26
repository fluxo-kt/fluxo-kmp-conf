package fluxo.conf.dsl.impl

import fluxo.conf.dsl.BinaryCompatibilityValidatorConfig
import fluxo.conf.dsl.FluxoConfigurationExtensionKotlin
import fluxo.conf.feat.BuildConfigType
import fluxo.conf.feat.buildConfigTypeOf
import fluxo.conf.feat.isBenchmarkModule
import fluxo.vc.v
import kotlin.reflect.KClass
import org.gradle.api.GradleException
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension

internal interface FluxoConfigurationExtensionKotlinImpl :
    FluxoConfigurationExtensionKotlin,
    FluxoConfigurationExtensionImplBase {

    @get:Input
    val onConfigurationProp: Property<(KotlinProjectExtension.() -> Unit)>
    override var onConfiguration: (KotlinProjectExtension.() -> Unit)?
        get() = onConfigurationProp.orNull ?: parent?.onConfiguration
        set(value) = onConfigurationProp.set(value)


    @get:Input
    val kotlinLangVersionProp: Property<String>
    override var kotlinLangVersion: String?
        get() {
            return kotlinLangVersionProp.orNull ?: parent?.kotlinLangVersion ?: ctx.libs
                .v(
                    "kotlinLangVersion",
                    "kotlinLang",
                    "kotlinLanguage",
                    allowFallback = false,
                )
        }
        set(value) = kotlinLangVersionProp.set(value)

    @get:Input
    val kotlinApiVersionProp: Property<String>
    override var kotlinApiVersion: String?
        get() {
            return kotlinApiVersionProp.orNull ?: parent?.kotlinApiVersion ?: ctx.libs
                .v(
                    "kotlinApiVersion",
                    "kotlinApi",
                    allowFallback = false,
                ) ?: kotlinLangVersion
        }
        set(value) = kotlinApiVersionProp.set(value)

    @get:Input
    val kotlinTestsLangVersionProp: Property<String>
    override var kotlinTestsLangVersion: String?
        get() {
            return kotlinTestsLangVersionProp.orNull
                ?: parent?.kotlinTestsLangVersion
                ?: ctx.libs.v(
                    "testsKotlinLangVersion",
                    "testsKotlinLang",
                    allowFallback = false,
                )
        }
        set(value) = kotlinTestsLangVersionProp.set(value)

    @get:Input
    val kotlinCoreLibrariesProp: Property<String>
    override var kotlinCoreLibraries: String?
        get() {
            return kotlinCoreLibrariesProp.orNull ?: parent?.kotlinCoreLibraries ?: ctx.libs.v(
                "kotlinCoreLibraries",
                "kotlinCoreLibrariesVersion",
                "kotlinStdlib",
                "kotlin",
                "kotlinVersion",
                allowFallback = false,
            )
        }
        set(value) = kotlinCoreLibrariesProp.set(value)

    @get:Input
    val singleKotlinStdlibVersionProp: Property<Boolean>
    override var singleKotlinStdlibVersion: Boolean
        get() = singleKotlinStdlibVersionProp.orNull ?: parent?.singleKotlinStdlibVersion ?: false
        set(value) = singleKotlinStdlibVersionProp.set(value)


    @get:Input
    val javaLangTargetProp: Property<String>
    override var javaLangTarget: String?
        get() {
            // No `javaToolchain`: catalogs use that name for the JDK that compiles and runs tests,
            // so reading it here silently raised the bytecode target to that JDK.
            return javaLangTargetProp.orNull ?: parent?.javaLangTarget ?: ctx.libs.v(
                "jvmTarget",
                "javaLangTarget",
                "javaLangSource",
                "sourceCompatibility",
                "targetCompatibility",
                allowFallback = false,
            )
        }
        set(value) = javaLangTargetProp.set(value)

    @get:Input
    val javaTestsLangTargetProp: Property<String>
    override var javaTestsLangTarget: String?
        get() {
            return javaTestsLangTargetProp.orNull ?: parent?.javaTestsLangTarget ?: ctx.libs
                .v(
                    "jvmTestsTarget",
                    "javaTestsLangTarget",
                    allowFallback = false,
                )
        }
        set(value) = javaTestsLangTargetProp.set(value)

    @get:Input
    val useJdkReleaseProp: Property<Boolean>
    override var useJdkRelease: Boolean
        get() = useJdkReleaseProp.orNull ?: parent?.useJdkRelease ?: true
        set(value) = useJdkReleaseProp.set(value)

    @get:Input
    val setupJvmToolchainProp: Property<Boolean>
    override var setupJvmToolchain: Boolean
        get() = setupJvmToolchainProp.orNull ?: parent?.setupJvmToolchain ?: false
        set(value) = setupJvmToolchainProp.set(value)


    @get:Input
    val setupKotlinProp: Property<Boolean>

    override var setupKotlin: Boolean
        get() = setupKotlinProp.orNull ?: parent?.setupKotlin ?: true
        set(value) = setupKotlinProp.set(value)


    @get:Input
    val setupKspProp: Property<Boolean>
    override var setupKsp: Boolean?
        get() = setupKspProp.orNull ?: parent?.setupKsp
        set(value) = setupKspProp.set(value)


    @get:Input
    val setupKaptProp: Property<Boolean>
    override var setupKapt: Boolean?
        get() = setupKaptProp.orNull ?: parent?.setupKapt
        set(value) = setupKaptProp.set(value)


    @get:Input
    val optInProp: ListProperty<String>
    override var optIns: List<String>
        get() = optInProp.orNull.orEmpty() + parent?.optIns.orEmpty()
        set(value) = optInProp.set(value)

    @get:Input
    val optInInternalProp: Property<Boolean>
    override var optInInternal: Boolean?
        get() = optInInternalProp.orNull ?: parent?.optInInternal
        set(value) = optInInternalProp.set(value)


    @get:Input
    val explicitApiProp: Property<ExplicitApiMode>
    override var explicitApi: ExplicitApiMode?
        // A benchmark module has no API to declare (see isBenchmarkModule).
        get() = explicitApiProp.orNull
            ?: ExplicitApiMode.Disabled.takeIf { project.isBenchmarkModule }
            ?: parent?.explicitApi
        set(value) = explicitApiProp.set(value)


    @get:Input
    val warningsAsErrorsProp: Property<Boolean>
    override var allWarningsAsErrors: Boolean?
        get() = warningsAsErrorsProp.orNull ?: parent?.allWarningsAsErrors
        set(value) = warningsAsErrorsProp.set(value)

    @get:Input
    val javaParametersProp: Property<Boolean>
    override var javaParameters: Boolean?
        get() = javaParametersProp.orNull ?: parent?.javaParameters
        set(value) = javaParametersProp.set(value)

    @get:Input
    val useIndyLambdasProp: Property<Boolean>
    override var useIndyLambdas: Boolean?
        get() = useIndyLambdasProp.orNull ?: parent?.useIndyLambdas
        set(value) = useIndyLambdasProp.set(value)

    @get:Input
    val progressiveModeProp: Property<Boolean>
    override var progressiveMode: Boolean?
        get() = progressiveModeProp.orNull ?: parent?.progressiveMode
        set(value) = progressiveModeProp.set(value)

    @get:Input
    val latestSettingsForTestProp: Property<Boolean>
    override var latestSettingsForTests: Boolean?
        get() = latestSettingsForTestProp.orNull ?: parent?.latestSettingsForTests
        set(value) = latestSettingsForTestProp.set(value)

    @get:Input
    val experimentalLatestCompilationProp: Property<Boolean>
    override var experimentalLatestCompilation: Boolean?
        get() = experimentalLatestCompilationProp.orNull ?: parent?.experimentalLatestCompilation
        set(value) = experimentalLatestCompilationProp.set(value)

    @get:Input
    val removeAssertionsInReleaseProp: Property<Boolean>
    override var removeAssertionsInRelease: Boolean?
        get() = removeAssertionsInReleaseProp.orNull ?: parent?.removeAssertionsInRelease
        set(value) = removeAssertionsInReleaseProp.set(value)

    @get:Input
    val setupJvmCompatibilityProp: Property<Boolean>
    override var setupJvmCompatibility: Boolean
        get() = setupJvmCompatibilityProp.orNull ?: parent?.setupJvmCompatibility ?: true
        set(value) = setupJvmCompatibilityProp.set(value)

    @get:Input
    val setupKotlinOptionsProp: Property<Boolean>
    override var setupKotlinOptions: Boolean
        get() = setupKotlinOptionsProp.orNull ?: parent?.setupKotlinOptions ?: true
        set(value) = setupKotlinOptionsProp.set(value)


    @get:Input
    val applicationFlagProp: Property<Boolean>
    override var isApplication: Boolean
        get() = applicationFlagProp.orNull ?: false
        set(value) = applicationFlagProp.set(value)


    @get:Input
    val setupDependenciesProp: Property<Boolean>
    override var setupDependencies: Boolean
        get() = setupDependenciesProp.orNull ?: parent?.setupDependencies ?: false
        set(value) = setupDependenciesProp.set(value)

    @get:Input
    val addStdlibDependencyProp: Property<Boolean>
    override var addStdlibDependency: Boolean
        get() = addStdlibDependencyProp.orNull ?: parent?.addStdlibDependency ?: false
        set(value) = addStdlibDependencyProp.set(value)

    @get:Input
    val setupCoroutinesProp: Property<Boolean>
    override var setupCoroutines: Boolean?
        get() = setupCoroutinesProp.orNull ?: parent?.setupCoroutines
        set(value) = setupCoroutinesProp.set(value)

    @get:Input
    val setupKotlinXSerializationProp: Property<Boolean>
    override var setupKotlinXSerialization: Boolean
        get() = setupKotlinXSerializationProp.orNull ?: parent?.setupKotlinXSerialization ?: false
        set(value) = setupKotlinXSerializationProp.set(value)

    @get:Input
    val setupKotlinXAtomicfuProp: Property<Boolean>
    override var setupKotlinXAtomicfu: Boolean
        get() = setupKotlinXAtomicfuProp.orNull ?: parent?.setupKotlinXAtomicfu ?: false
        set(value) = setupKotlinXAtomicfuProp.set(value)

    @get:Input
    val backgroundNativeTestsProp: Property<Boolean>
    override var backgroundNativeTests: Boolean
        get() = backgroundNativeTestsProp.orNull ?: parent?.backgroundNativeTests ?: false
        set(value) = backgroundNativeTestsProp.set(value)

    @get:Input
    val setupKnownBomsProp: Property<Boolean>
    override var setupKnownBoms: Boolean
        get() = setupKnownBomsProp.orNull ?: parent?.setupKnownBoms ?: false
        set(value) = setupKnownBomsProp.set(value)


    @get:Input
    val useExperimentalFastJarFsProp: Property<Boolean>
    override var useExperimentalFastJarFs: Boolean?
        get() = useExperimentalFastJarFsProp.orNull ?: parent?.useExperimentalFastJarFs
        set(value) = useExperimentalFastJarFsProp.set(value)


    @get:Input
    val jsr305StrictProp: Property<Boolean>
    override var jsr305Strict: Boolean?
        get() = jsr305StrictProp.orNull ?: parent?.jsr305Strict
        set(value) = jsr305StrictProp.set(value)

    @get:Input
    val validateBytecodeProp: Property<Boolean>
    override var validateBytecode: Boolean?
        get() = validateBytecodeProp.orNull ?: parent?.validateBytecode
        set(value) = validateBytecodeProp.set(value)

    @get:Input
    val emitJvmTypeAnnotationsProp: Property<Boolean>
    override var emitJvmTypeAnnotations: Boolean?
        get() = emitJvmTypeAnnotationsProp.orNull ?: parent?.emitJvmTypeAnnotations
        set(value) = emitJvmTypeAnnotationsProp.set(value)

    @get:Input
    val dontWarnOnErrorSuppressionProp: Property<Boolean>
    override var dontWarnOnErrorSuppression: Boolean?
        get() = dontWarnOnErrorSuppressionProp.orNull ?: parent?.dontWarnOnErrorSuppression
        set(value) = dontWarnOnErrorSuppressionProp.set(value)

    @get:Input
    val expectActualClassesProp: Property<Boolean>
    override var expectActualClasses: Boolean?
        get() = expectActualClassesProp.orNull ?: parent?.expectActualClasses
        set(value) = expectActualClassesProp.set(value)

    @get:Input
    val suppressVersionWarningsProp: Property<Boolean>
    override var suppressVersionWarnings: Boolean?
        get() = suppressVersionWarningsProp.orNull ?: parent?.suppressVersionWarnings
        set(value) = suppressVersionWarningsProp.set(value)

    @get:Input
    val returnValueCheckerProp: Property<Boolean>
    override var returnValueChecker: Boolean?
        get() = returnValueCheckerProp.orNull ?: parent?.returnValueChecker
        set(value) = returnValueCheckerProp.set(value)

    @get:Input
    val annotationDefaultTargetParamPropertyProp: Property<Boolean>
    override var annotationDefaultTargetParamProperty: Boolean?
        get() = annotationDefaultTargetParamPropertyProp.orNull
            ?: parent?.annotationDefaultTargetParamProperty
        set(value) = annotationDefaultTargetParamPropertyProp.set(value)

    @get:Input
    val consistentDataClassCopyVisibilityProp: Property<Boolean>
    override var consistentDataClassCopyVisibility: Boolean?
        get() = consistentDataClassCopyVisibilityProp.orNull
            ?: parent?.consistentDataClassCopyVisibility
        set(value) = consistentDataClassCopyVisibilityProp.set(value)

    @get:Input
    val whenExpressionsIndyProp: Property<Boolean>
    override var whenExpressionsIndy: Boolean?
        get() = whenExpressionsIndyProp.orNull ?: parent?.whenExpressionsIndy
        set(value) = whenExpressionsIndyProp.set(value)

    @get:Input
    val extraWarningsProp: Property<Boolean>
    override var extraWarnings: Boolean?
        get() = extraWarningsProp.orNull ?: parent?.extraWarnings
        set(value) = extraWarningsProp.set(value)


    @get:Input
    val enableComposeProp: Property<Boolean>
    override var enableCompose: Boolean?
        get() = enableComposeProp.orNull ?: parent?.enableCompose
        set(value) = enableComposeProp.set(value)

    @get:Input
    val suppressKotlinComposeCompatibilityCheckProp: Property<Boolean>
    override var suppressKotlinComposeCompatibilityCheck: Boolean?
        get() = suppressKotlinComposeCompatibilityCheckProp.orNull
            ?: parent?.suppressKotlinComposeCompatibilityCheck
        set(value) = suppressKotlinComposeCompatibilityCheckProp.set(value)


    @get:Input
    val enableBuildConfigProp: Property<Boolean>
    override var enableBuildConfig: Boolean
        get() = enableBuildConfigProp.orNull ?: parent?.enableBuildConfig ?: false
        set(value) = enableBuildConfigProp.set(value)

    /**
     * Each value wrapped in a spec, so reading the map (field names and types, for wiring)
     * never resolves the values: a lazy value runs only when a generator asks for it. No
     * `@Input`: the spec is not serializable, and generators take the resolved values as theirs.
     */
    val buildConfigFieldsProp: MapProperty<String, BuildConfigFieldSpec>

    /** Parent fields first, so the module's own field of the same name replaces them. */
    val buildConfigFields: Map<String, BuildConfigFieldSpec>
        get() = (parent as? FluxoConfigurationExtensionKotlinImpl)?.buildConfigFields.orEmpty() +
            buildConfigFieldsProp.get()

    override fun buildConfigField(name: String, value: String) =
        buildConfigField(name, String::class, project.provider { value })

    override fun buildConfigField(name: String, value: Boolean) =
        buildConfigField(name, Boolean::class, project.provider { value })

    override fun buildConfigField(name: String, value: Int) =
        buildConfigField(name, Int::class, project.provider { value })

    override fun buildConfigField(name: String, value: Long) =
        buildConfigField(name, Long::class, project.provider { value })

    override fun <T : Any> buildConfigField(name: String, type: KClass<T>, value: Provider<out T>) =
        buildConfigFieldsProp.put(name, BuildConfigFieldSpec(buildConfigTypeOf(name, type), value))


    @get:Input
    val enableApiValidationProp: Property<Boolean>
    override var enableApiValidation: Boolean
        get() = enableApiValidationProp.orNull
            ?: false.takeIf { project.isBenchmarkModule }
            ?: parent?.enableApiValidation ?: false
        set(value) = enableApiValidationProp.set(value)

    @get:Input
    val apiValidationProp: Property<BinaryCompatibilityValidatorConfig>
    val apiValidationGetter: BinaryCompatibilityValidatorConfig?
        get() {
            return apiValidationProp.orNull
                ?: (parent as FluxoConfigurationExtensionKotlinImpl?)?.apiValidationGetter
        }
    override var apiValidation: BinaryCompatibilityValidatorConfig
        get() {
            return apiValidationGetter
                ?: BinaryCompatibilityValidatorConfig().also {
                    apiValidation = it
                }
        }
        set(value) {
            if (enableApiValidationProp.orNull == false) {
                throw GradleException(
                    "BinaryCompatibilityValidator is explicitly disabled, " +
                        "but you are trying to configure it. " +
                        "Please, enable it first!",
                )
            }
            enableApiValidation = true
            apiValidationProp.set(value)
        }


    @get:Input
    val setupVerificationProp: Property<Boolean>
    override var setupVerification: Boolean
        get() = setupVerificationProp.orNull ?: parent?.setupVerification ?: false
        set(value) = setupVerificationProp.set(value)

    @get:Input
    val enableDetektCompilerPluginProp: Property<Boolean>
    override var enableDetektCompilerPlugin: Boolean?
        get() = enableDetektCompilerPluginProp.orNull ?: parent?.enableDetektCompilerPlugin
        set(value) = enableDetektCompilerPluginProp.set(value)

    @get:Input
    val enableDetektAutoCorrectProp: Property<Boolean>
    override var enableDetektAutoCorrect: Boolean?
        get() = enableDetektAutoCorrectProp.orNull ?: parent?.enableDetektAutoCorrect
        set(value) = enableDetektAutoCorrectProp.set(value)

    @get:Input
    val enableGenericAndroidLintProp: Property<Boolean>
    override var enableGenericAndroidLint: Boolean
        get() = enableGenericAndroidLintProp.orNull ?: parent?.enableGenericAndroidLint ?: false
        set(value) = enableGenericAndroidLintProp.set(value)

    @get:Input
    val failOnLintIssuesProp: Property<Boolean>
    override var failOnLintIssues: Boolean
        get() = failOnLintIssuesProp.orNull ?: parent?.failOnLintIssues ?: true
        set(value) = failOnLintIssuesProp.set(value)

    @get:Input
    val verifyLintBaselineProp: Property<Boolean>
    override var verifyLintBaseline: Boolean
        get() = verifyLintBaselineProp.orNull ?: parent?.verifyLintBaseline ?: true
        set(value) = verifyLintBaselineProp.set(value)

    // Unset reads as absent (`unsetConvention` in FluxoConfigurationExtensionImpl), so a module
    // inherits its parent's value.
    @get:Input
    val detektRulesNeverBaselinedProp: SetProperty<String>
    override var detektRulesNeverBaselined: Set<String>
        get() = detektRulesNeverBaselinedProp.orNull
            ?: parent?.detektRulesNeverBaselined.orEmpty()
        set(value) = detektRulesNeverBaselinedProp.set(value)

    @get:Input
    val detektRulesProjectProp: Property<String>
    override var detektRulesProject: String?
        get() = detektRulesProjectProp.orNull ?: parent?.detektRulesProject
        set(value) = detektRulesProjectProp.set(value)

    @get:Input
    val lintRulesNeverBaselinedProp: SetProperty<String>
    override var lintRulesNeverBaselined: Set<String>
        get() = lintRulesNeverBaselinedProp.orNull ?: parent?.lintRulesNeverBaselined.orEmpty()
        set(value) = lintRulesNeverBaselinedProp.set(value)

    @get:Input
    val verifyAndroidApiFloorProp: Property<Boolean>
    override var verifyAndroidApiFloor: Boolean
        get() = verifyAndroidApiFloorProp.orNull ?: parent?.verifyAndroidApiFloor ?: false
        set(value) = verifyAndroidApiFloorProp.set(value)

    @get:Input
    val enableDetektProp: Property<Boolean>
    override var enableDetekt: Boolean
        get() = enableDetektProp.orNull ?: parent?.enableDetekt ?: true
        set(value) = enableDetektProp.set(value)

    @get:Input
    val enableSpotlessProp: Property<Boolean>
    override var enableSpotless: Boolean
        get() = enableSpotlessProp.orNull ?: parent?.enableSpotless ?: false
        set(value) = enableSpotlessProp.set(value)


    @get:Input
    val useDokkaProp: Property<Boolean>
    override var useDokka: Boolean
        get() = useDokkaProp.orNull ?: parent?.useDokka ?: false
        set(value) = useDokkaProp.set(value)


    @get:Input
    val enableGradleDoctorProp: Property<Boolean>
    override var enableGradleDoctor: Boolean
        get() = enableGradleDoctorProp.orNull ?: false
        set(value) = enableGradleDoctorProp.set(value)
}

/** A declared field: its type, checked at declaration, and its value, resolved on demand. */
internal class BuildConfigFieldSpec(val type: BuildConfigType, val value: Provider<out Any>)
