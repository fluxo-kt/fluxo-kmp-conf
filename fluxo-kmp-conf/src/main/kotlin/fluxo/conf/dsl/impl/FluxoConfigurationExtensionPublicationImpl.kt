package fluxo.conf.dsl.impl

import buildNumberSuffix
import envOrPropValue
import fluxo.artifact.dsl.ArtifactProcessorConfigImpl
import fluxo.artifact.dsl.ProcessorConfig
import fluxo.artifact.dsl.ProcessorConfigR8
import fluxo.artifact.dsl.ProcessorConfigShrinker
import fluxo.artifact.proc.JvmShrinker
import fluxo.conf.dsl.FluxoConfigurationExtensionPublication
import fluxo.conf.dsl.FluxoConfigurationExtensionPublication.Companion.DEFAULT_BRANCH_NAME
import fluxo.conf.dsl.FluxoPublicationConfig
import fluxo.conf.feat.isBenchmarkModule
import fluxo.conf.pub.buildPublishes
import fluxo.shrink.AUTOGEN_KEEP_MODIFIERS
import fluxo.vc.v
import org.gradle.api.Project
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import signingKey

internal interface FluxoConfigurationExtensionPublicationImpl :
    FluxoConfigurationExtensionPublication,
    FluxoConfigurationExtensionImplBase {

    @get:Input
    val enablePublicationProp: Property<Boolean>
    override var enablePublication: Boolean?
        // A project's own `publicationConfig {}` call enables it there (the KDoc promise). Not
        // inherited: a shared POM config at the root must not make every module publish.
        // A benchmark module ships nothing, whatever a parent asks for.
        get() = enablePublicationProp.orNull
            ?: false.takeIf { project.isBenchmarkModule }
            ?: explicitEnablePublication ?: true.takeIf { publicationConfigProp.isPresent }
        set(value) = enablePublicationProp.set(value)

    private val explicitEnablePublication: Boolean?
        get() = enablePublicationProp.orNull
            ?: (parent as? FluxoConfigurationExtensionPublicationImpl)?.explicitEnablePublication

    @get:Input
    val useVanniktechPublishProp: Property<Boolean>
    override var useVanniktechPublish: Boolean?
        get() = useVanniktechPublishProp.orNull ?: parent?.useVanniktechPublish
        set(value) = useVanniktechPublishProp.set(value)


    @get:Input
    val versionProp: Property<String>
    override var version: String
        // A subproject's own `version = …` beats the parent's, and a parent without any version
        // passes none: Gradle's placeholder `unspecified` used to win over the module's own value,
        // and fluxo then wrote it back to the module's `project.version`. Gradle never inherits
        // `version`, so a set one is the module's own. The root keeps the catalog first.
        get() = jitpackVersion ?: versionProp.orNull
            ?: parent?.let { parent ->
                project.version.toString().takeIf(::isSetVersion)
                    ?: parent.version.takeIf(::isSetVersion)
            }
            ?: ctx.libs.v("version", "versionName", "app", "appVersion", "v", allowFallback = false)
            ?: project.version.toString()
        set(value) = versionProp.set(value)

    @get:Input
    val groupProp: Property<String>
    override var group: String
        get() = jitpackGroup ?: groupProp.orNull
            ?: parent?.group?.takeIf { it.isNotBlank() }
            ?: ctx.libs.v("group", "package", allowFallback = false)
            ?: project.group.toString()
        set(value) = groupProp.set(value)

    // JitPack builds a commit on request and serves what lands in ~/.m2 only under
    // `<GROUP>.<ARTIFACT>:<module>:<VERSION>` (its env), and Gradle module metadata links each
    // platform variant by group and version, so any other coordinates leave the root module
    // pointing at variants JitPack never serves. Hence these win over every configured value.
    // JitPack passes a commit-derived VERSION even for a `<branch>-SNAPSHOT` request.
    private val jitpackGroup: String?
        get() = jitpackEnv("GROUP")?.let { g -> jitpackEnv("ARTIFACT")?.let { "$g.$it" } }

    private val jitpackVersion: String?
        get() = jitpackEnv("VERSION")

    private fun jitpackEnv(name: String): String? =
        if (project.envOrPropValue("JITPACK") == "true") project.envOrPropValue(name) else null

    @get:Input
    val projectNameProp: Property<String>
    override var projectName: String?
        get() = projectNameProp.orNull ?: parent?.projectName
        set(value) = projectNameProp.set(value)


    @get:Input
    val descriptionProp: Property<String>
    override var description: String?
        get() {
            return descriptionProp.orNull
                ?: project.description?.takeIf { it.isNotBlank() }
                ?: parent?.description
        }
        set(value) = descriptionProp.set(value)


    @get:Input
    val defaultBranchProp: Property<String>
    override var defaultGitBranchName: String
        get() = defaultBranchProp.orNull ?: parent?.defaultGitBranchName ?: DEFAULT_BRANCH_NAME
        set(value) = defaultBranchProp.set(value)


    @get:Input
    val githubProjectProp: Property<String>
    override var githubProject: String?
        get() = githubProjectProp.orNull ?: parent?.githubProject
        set(value) = githubProjectProp.set(value)


    @get:Input
    val reproducibleSnapshotsProp: Property<Boolean>
    override var reproducibleArtifacts: Boolean?
        get() = reproducibleSnapshotsProp.orNull ?: parent?.reproducibleArtifacts
        set(value) = reproducibleSnapshotsProp.set(value)


    @get:Input
    val processArtifactProp: Property<Boolean>
    override var processArtifacts: Boolean
        get() = processArtifactProp.orNull ?: parent?.processArtifacts ?: true
        set(value) = processArtifactProp.set(value)

    @get:Input
    val replaceOutgoingJarProp: Property<Boolean>
    override var replaceOutgoingJar: Boolean
        get() = replaceOutgoingJarProp.orNull ?: parent?.replaceOutgoingJar ?: true
        set(value) = replaceOutgoingJarProp.set(value)

    @get:Input
    val autoGenerateKeepRulesFromApisProp: Property<Boolean>
    override var autoGenerateKeepRulesFromApis: Boolean
        get() = autoGenerateKeepRulesFromApisProp.orNull
            ?: parent?.autoGenerateKeepRulesFromApis
            ?: true
        set(value) = autoGenerateKeepRulesFromApisProp.set(value)

    @get:Input
    val autoGenerateKeepModifierProp: Property<String>
    override var autoGenerateKeepModifier: String
        get() = autoGenerateKeepModifierProp.orNull
            ?: parent?.autoGenerateKeepModifier
            ?: AUTOGEN_KEEP_MODIFIERS
        set(value) = autoGenerateKeepModifierProp.set(value)


    @get:Input
    val artifactProcessors: ListProperty<ProcessorConfig>

    override fun shrinkWithR8(configure: ProcessorConfigR8.() -> Unit) =
        addProcessor(JvmShrinker.R8, configure)

    override fun shrinkWithProGuard(configure: ProcessorConfigShrinker.() -> Unit) =
        addProcessor(JvmShrinker.ProGuard, configure)

    fun addProcessor(processor: JvmShrinker, configure: ArtifactProcessorConfigImpl.() -> Unit) {
        val value = ArtifactProcessorConfigImpl(objects, processor)
        value.configure()
        artifactProcessors.add(value)
    }


    @get:Input
    val publicationConfigProp: Property<FluxoPublicationConfig>
    override var publicationConfig: FluxoPublicationConfig?
        get() = publicationConfigProp.orNull ?: parent?.publicationConfig?.updateForCurrentProject()
        set(value) = publicationConfigProp.set(value)

    private fun FluxoPublicationConfig.updateForCurrentProject(): FluxoPublicationConfig {
        val conf = this@FluxoConfigurationExtensionPublicationImpl
        return this.copy(
            projectName = projectNamePrep().ifEmpty { projectName },
            projectDescription = conf.description.orEmpty().ifEmpty { projectDescription },
            group = conf.group.ifEmpty { group },
        )
    }

    private fun projectNamePrep(): String {
        return projectName ?: project.isolated.rootProject.name.let {
            when {
                it.length <= 1 -> it.uppercase()
                else -> it[0].uppercase() + it.substring(1)
            }
        }
    }

    override fun publicationConfig(configure: FluxoPublicationConfig.() -> Unit) {
        val project = project
        publicationConfigProp.set(
            project.provider {
                val version = version
                val group = group
                val description = description
                var url: String? = null
                var scmUrl: String? = null

                // TODO: Add validation for githubProject value.
                //  Shouldn't be url, but `namespace/name`
                githubProject?.let { githubProject ->
                    url = "https://github.com/$githubProject"
                    // A Maven SCM git URL that tools can clone from: GitHub disabled the
                    // unencrypted git:// protocol on 2022-03-15. Read and push both work over
                    // https, so it serves as `connection` and `developerConnection`.
                    scmUrl = "scm:git:https://github.com/$githubProject.git"
                }

                FluxoPublicationConfig(
                    group = group,
                    version = version,
                    projectName = projectNamePrep(),
                    projectDescription = description.orEmpty(),
                    projectUrl = url,
                    scmUrl = scmUrl,
                    publicationUrl = null,
                    isSnapshot = false,
                    scmTag = null,
                    signingKey = project.signingKey(),
                    signingKeyId = project.envOrPropValue("SIGNING_KEY_ID")
                        ?.takeUnless(String::isBlank)
                        ?: project.envOrPropValue("signingInMemoryKeyId")
                            ?.takeUnless(String::isBlank),
                    signingPassword = project.envOrPropValue("SIGNING_PASSWORD")
                        ?: project.envOrPropValue("signingInMemoryKeyPassword"),
                    repositoryUserName = project.envOrPropValue("mavenCentralUsername")
                        ?: project.envOrPropValue("MAVEN_CENTRAL_USERNAME")
                        ?: project.envOrPropValue("OSSRH_USER"),
                    repositoryPassword = project.envOrPropValue("mavenCentralPassword")
                        ?: project.envOrPropValue("MAVEN_CENTRAL_PASSWORD")
                        ?: project.envOrPropValue("OSSRH_PASSWORD"),
                ).apply(configure).also {
                    // The commit-stamped snapshot version matters only for what gets published.
                    // Reading the commit runs git, a configuration-cache input, so a build that
                    // publishes nothing keeps the plain version and its cache across commits.
                    val publishes = ctx.buildPublishes
                    it.finalizePublicationDefaults(
                        githubProjectUrl = url,
                        fallbackScmTag = {
                            val tag = if (publishes) ctx.scmTag else ""
                            tag.ifBlank { defaultGitBranchName }
                        },
                        // `null` is the default and means on, so it must pass through as is.
                        reproducibleArtifacts = if (publishes) reproducibleArtifacts else false,
                        localSnapshotSuffix = project.buildNumberSuffix("-local", "-"),
                    )
                }
            },
        )
    }
}

/** Gradle reports a version nobody set as [Project.DEFAULT_VERSION]. */
private fun isSetVersion(version: String) =
    version.isNotBlank() && version != Project.DEFAULT_VERSION
