@file:Suppress("TooManyFunctions")

package fluxo.conf.pub

import com.vanniktech.maven.publish.MavenPublishBaseExtension
import fluxo.annotation.AllowedGradleApi
import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.deps.areOwnPluginsKnown
import fluxo.conf.deps.hiddenPluginMessage
import fluxo.conf.deps.tryGetClassForName
import fluxo.conf.dsl.FluxoPublicationConfig
import fluxo.conf.dsl.container.impl.KmpTargetCode
import fluxo.conf.dsl.impl.ConfigurationType
import fluxo.conf.dsl.impl.FluxoConfigurationExtensionImpl
import fluxo.conf.feat.markAsMustRunAfterBuildConfigTasks
import fluxo.conf.impl.MAIN_SOURCE_SET_NAME
import fluxo.conf.impl.android.DEBUG
import fluxo.conf.impl.android.RELEASE
import fluxo.conf.impl.configureExtension
import fluxo.conf.impl.create
import fluxo.conf.impl.get
import fluxo.conf.impl.getByName
import fluxo.conf.impl.hasExtension
import fluxo.conf.impl.kotlin.mppExt
import fluxo.conf.impl.kotlin.mppExtOrNull
import fluxo.conf.impl.namedCompat
import fluxo.conf.impl.namedOrNull
import fluxo.conf.impl.registerCompat
import fluxo.conf.impl.the
import fluxo.conf.impl.uppercaseFirstChar
import fluxo.conf.impl.withType
import fluxo.log.SHOW_DEBUG_LOGS
import fluxo.log.e
import fluxo.log.l
import fluxo.log.logDecision
import fluxo.log.w
import fluxo.test.formatSummary
import org.gradle.api.GradleException
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Property
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPom
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.AbstractPublishToMaven
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.bundling.Jar
import org.gradle.jvm.tasks.Jar as JarJvm
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME
import org.gradle.plugin.devel.GradlePluginDevelopmentExtension
import org.gradle.plugins.signing.Sign
import org.gradle.plugins.signing.SigningExtension
import org.gradle.plugins.signing.signatory.pgp.PgpSignatory
import org.jetbrains.kotlin.gradle.dsl.kotlinExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinAndroidTarget


/*
 * Set up publishing.
 *
 * Useful resources:
 *
 * - https://kotlinlang.org/docs/mpp-publish-lib.html
 * - https://central.sonatype.org/publish/publish-guide/
 * - https://central.sonatype.org/publish/publish-gradle/
 * - https://central.sonatype.org/publish/requirements/coordinates/#choose-your-coordinates
 * - https://getstream.io/blog/publishing-libraries-to-mavencentral-2021/
 * - https://dev.to/kotlin/how-to-build-and-publish-a-kotlin-multiplatform-library-going-public-4a8k
 */

// FIXME: Disambiguate existing javadoc and sources tasks

// TODO: Set RC/alpha/beta releases status to Ivy's: milestone/integration when it will be possible
//  https://github.com/gradle/gradle/issues/12600
//  https://github.com/gradle/gradle/issues/20016

// TODO: Protect publication tasks from invalid GIT state (dirty, untracked files, etc.)
//  https://github.com/tbroyer/gradle-errorprone-plugin/blob/5d83185/build.gradle.kts#L24

// TODO: Decorate the build logs with maven coordinates of published artifacts
//  https://github.com/gmazzo/gradle-report-publications-plugin

// https://github.com/GradleUp/shadow/blob/8aad9ad/build-logic/src/main/kotlin/shadow.convention.publish.gradle.kts

private val CALL_TASK_PREFIXES = arrayOf(
    "publish", "upload", "deploy", "release", "ship",
    "distribute", "check", "verify", "install",
)

private val PUBLISH_TASK_PREFIXES = CALL_TASK_PREFIXES.filter { it != "check" && it != "verify" }

/** Whether a requested task publishes; `check`/`verify` run on every CI build, so they don't. */
internal val FluxoKmpConfContext.buildPublishes: Boolean
    get() = startTaskNames.any { name ->
        PUBLISH_TASK_PREFIXES.any { prefix -> name.substringAfterLast(':').startsWith(prefix) }
    }

internal fun setupPublication(
    conf: FluxoConfigurationExtensionImpl,
) {
    // TODO: Avoid publication setup when possible
    if (conf.enablePublication != true) {
        return
    }
    // `enablePublication = true` alone publishes with the derived defaults (version, group,
    // name), the same as a bare `publicationConfig()`; before, it silently published nothing.
    val config = conf.publicationConfig
        ?: conf.publicationConfig().let { conf.publicationConfig }
        ?: return
    val ctx = conf.ctx
    val isCalled = ctx.startTaskNames.any { name ->
        CALL_TASK_PREFIXES.any { prefix -> name.substringAfterLast(':').startsWith(prefix) }
    }

    // A publishing build must fail on a broken publication setup instead of publishing a
    // half-configured one; `check`/`verify` run on every CI build, so they only log it.
    fun run(step: () -> Unit) {
        ctx.onProjectInSyncRun(forceIf = isCalled, rethrow = ctx.buildPublishes) { step() }
    }

    val project = conf.project
    run { ctx.requestAndroidLibraryComponents(conf) }
    if (conf.useVanniktechPublish == false) {
        run { ctx.setupGradleProjectPublication(project, config, conf) }
    } else if (tryGetClassForName(VANNIKTECH_EXTENSION_CLASS) != null) {
        project.oncePublishingPluginIsKnown(conf) {
            run { ctx.setupGradleProjectPublication(project, config, conf) }
        }
    } else if (project.appliesVanniktechPublish()) {
        run { throw GradleException(project.hiddenVanniktechMessage()) }
    } else {
        run { ctx.setupGradleProjectPublication(project, config, conf) }
        // Applied after this setup, it creates the publication FKC has already created.
        project.pluginManager.withPlugin(VANNIKTECH_MAVEN_PUBLISH_PLUGIN_ID) {
            project.logger.w(project.hiddenVanniktechMessage())
        }
    }
}

/**
 * Runs [setup] once, when it is known whether the module applies Vanniktech's plugin: at once in
 * the module's own script. In a module the root sets up, when the module applies that plugin, else
 * after its script. What is read or refused before that is done here at once.
 */
private fun Project.oncePublishingPluginIsKnown(
    conf: FluxoConfigurationExtensionImpl,
    setup: () -> Unit,
) {
    if (areOwnPluginsKnown()) return setup()

    // AGP refuses this plugin after the module's script has run, and both setups use it.
    pluginManager.apply("maven-publish")
    // Kotlin reads the variants right after the script.
    if (conf.modeOrNull === ConfigurationType.KOTLIN_MULTIPLATFORM) publishAndroidVariants()

    var isSetUp = false
    fun setupOnce() {
        if (!isSetUp) {
            isSetUp = true
            setup()
        }
    }
    // A Gradle plugin module may still apply `com.gradle.plugin-publish`, which decides its setup.
    if (conf.modeOrNull !== ConfigurationType.GRADLE_PLUGIN) {
        // Not for the `.base` plugin: the full one applies it first and then configures it.
        pluginManager.withPlugin(VANNIKTECH_MAVEN_PUBLISH_PLUGIN_ID) { setupOnce() }
    }
    afterEvaluate { setupOnce() }
}

internal fun Project.appliesVanniktechPublish() =
    pluginManager.hasPlugin(VANNIKTECH_MAVEN_PUBLISH_PLUGIN_ID) ||
        pluginManager.hasPlugin(VANNIKTECH_MAVEN_PUBLISH_BASE_PLUGIN_ID)

private fun Project.hiddenVanniktechMessage() =
    hiddenPluginMessage(VANNIKTECH_MAVEN_PUBLISH_PLUGIN_ID, job = "set up the publication")

/** @see com.vanniktech.maven.publish.MavenPublishBaseExtension */
private const val VANNIKTECH_EXTENSION_CLASS =
    "com.vanniktech.maven.publish.MavenPublishBaseExtension"

private fun FluxoKmpConfContext.setupGradleProjectPublication(
    p: Project,
    declaredConfig: FluxoPublicationConfig,
    conf: FluxoConfigurationExtensionImpl,
) {
    val useDokka = conf.useDokka
    val config = setupLicense(p, declaredConfig, conf.githubProject)
    checkUniqueCoordinates(p, config)

    // Use Vanniktech's maven-publish plugin for publication configuration and management.
    // It's much better than default publishing configuration of most plugins.
    // E.g., official Gradle Plugin publishing is just a broken mess.
    //  https://github.com/adamko-dev/dokkatoo/issues/61#issuecomment-1701156702
    //  https://github.com/adamko-dev/dokkatoo/blob/b1ca20c/buildSrc/src/main/kotlin/buildsrc/conventions/maven-publishing.gradle.kts
    // FKC can't apply Vanniktech itself (its typed API must come from the consumer's build
    // classpath), so without it the module gets FKC's own maven-publish setup: a module that
    // publishes still gets its version, group, POM and plugin-marker metadata, and only
    // Vanniktech's extras (e.g. the Maven Central tasks) are missing.
    val hasVanniktech = p.appliesVanniktechPublish()
    if (conf.useVanniktechPublish != false && !hasVanniktech) {
        logDecision(
            p,
            setting = "publication",
            value = "Gradle maven-publish",
            reason = "the Vanniktech maven-publish plugin isn't applied",
            howToChange = "apply `id(\"$VANNIKTECH_MAVEN_PUBLISH_PLUGIN_ID\")` to use it",
        )
    }
    if (conf.useVanniktechPublish != false && hasVanniktech) {
        p.configureExtension<MavenPublishBaseExtension>("mavenPublishing") {
            setupVanniktechPublication(p, config, conf)
        }
    } else {
        when (val mode = conf.modeOrNull) {
            ConfigurationType.KOTLIN_MULTIPLATFORM ->
                setupPublicationMultiplatform(p, config, useDokka)

            ConfigurationType.ANDROID_LIB ->
                setupPublicationAndroidLibrary(p, config, useDokka)

            ConfigurationType.GRADLE_PLUGIN ->
                setupPublicationGradlePlugin(p, config, useDokka)

            ConfigurationType.KOTLIN_JVM ->
                setupPublicationKotlinJvm(p, config, useDokka)

            else -> {
                p.logger.e("Unsupported project type for publication: $mode")

                // Java-only project support is experimental
                if (!SHOW_DEBUG_LOGS || !p.hasExtension { JavaPluginExtension::class }) {
                    return
                }
                setupPublicationJava(p, config)
            }
        }
    }
    p.configureKotlinCheckSigningConfigurationTask()
    p.setupDokkaSourceLinks(conf.githubProject, config.scmTag)
    p.gateSigstoreSigning(config)

    // Reproducible builds setup, produce deterministic output.
    // https://docs.gradle.org/current/userguide/working_with_files.html#sec:reproducible_archives
    // https://github.com/JetBrains/kotlin/commit/68fdeaf
    if (conf.reproducibleArtifacts != false) {
        p.logger.l("reproducible artifacts set up")
        p.tasks.withType<AbstractArchiveTask>().configureEach {
            isPreserveFileTimestamps = false
            isReproducibleFileOrder = true
            applyReproducibleArchivePermissions()
        }
    }
}

/**
 * Two modules publishing one `group:artifactId` overwrite each other in the repository, and
 * nothing fails: Gradle only logs a warning while the upload runs. It happens silently because
 * a module inherits `projectName` (the artifactId) from its parent, so every published
 * subproject without its own `projectName` gets the root's. A publishing build fails here,
 * before anything is uploaded, naming both modules; any other build warns, since nothing ships.
 */
private fun FluxoKmpConfContext.checkUniqueCoordinates(p: Project, config: FluxoPublicationConfig) {
    val coordinates = "${config.group}:${config.projectName}"
    val other = build.claimPublishedCoordinates(coordinates, p.path) ?: return
    val message = "$other and ${p.path} both publish $coordinates, so one overwrites the other " +
        "in the repository. A module inherits `projectName` (the artifactId) from its parent: " +
        "set `projectName` in the fkcSetup* config of each published module."
    if (buildPublishes) throw GradleException(message)
    if (firstInBuild("duplicate-coordinates-$coordinates")) p.logger.w(message)
}

private fun AbstractArchiveTask.applyReproducibleArchivePermissions() {
    dirPermissions { unix("0755") }
    filePermissions { unix("0644") }
}

private const val KOTLIN_CHECK_SIGNING_TASK_NAME = "checkSigningConfiguration"
private const val GRADLE_HOME_PATH_ACCESSOR = "getGradleHomePath"

private fun Project.configureKotlinCheckSigningConfigurationTask() {
    tasks.named { it == KOTLIN_CHECK_SIGNING_TASK_NAME }.configureEach {
        // KGP 2.2 exposes this required input but leaves it unset; reflection keeps the
        // workaround absent on older KGPs that do not have the task or property.
        val gradleHomePath = javaClass.methods
            .singleOrNull { it.name == GRADLE_HOME_PATH_ACCESSOR && it.parameterCount == 0 }
            ?.invoke(this) as? Property<*>
            ?: return@configureEach
        @Suppress("UNCHECKED_CAST")
        (gradleHomePath as Property<String>).convention(gradle.gradleUserHomeDir.absolutePath)
    }
}

private fun FluxoKmpConfContext.setupPublicationMultiplatform(
    p: Project,
    config: FluxoPublicationConfig,
    useDokka: Boolean,
) {
    // TODO: Distinguish between common and platform-specific publications
    if (!isTargetEnabled(KmpTargetCode.COMMON)) {
        return
    }

    // FIXME: provide sources for KMP publications
    val publishing = p.applyMavenPublishPlugin(config)
    setupPublicationExtension(
        p = p,
        publishing = publishing,
        config = config,
        useDokka = useDokka,
        type = ConfigurationType.GRADLE_PLUGIN,
    )
    setupPublicationRepositoryAndSigning(p, config, publishing)

    p.publishAndroidVariants()
}

private fun Project.publishAndroidVariants() {
    // Kotlin 2.0+ removed the `kotlin { android() }` factory in favour of
    // `androidTarget()`; here we configure already-created Android targets
    // by type rather than navigating the (removed) name-keyed accessor.
    mppExt.targets.withType(KotlinAndroidTarget::class.java).configureEach {
        try {
            publishLibraryVariants = listOf(RELEASE, DEBUG)
        } catch (e: Throwable) {
            logger.e("KotlinAndroidTarget.publishLibraryVariants error: $e", e)
        }
    }
}

private fun FluxoKmpConfContext.setupPublicationGradlePlugin(
    p: Project,
    config: FluxoPublicationConfig,
    useDokka: Boolean,
) {
    if (!isTargetEnabled(KmpTargetCode.JVM)) {
        return
    }

    val publishing = p.applyMavenPublishPlugin(config)

    val gradlePluginExtension = p.gradlePluginExt.apply {
        config.projectUrl?.let { website.set(it) }
        config.publicationUrl?.let { vcsUrl.set(it) }
    }

    val sourcePaths = listOf(
        gradlePluginExtension.pluginSourceSet.java,
        p.kotlinExtension.sourceSets[MAIN_SOURCE_SET_NAME].kotlin,
    )
    val sourceJarTask = p.registerSourceJarTask(sourcePaths)

    // TODO: Should wrap `setupPublicationExtension` in afterEvaluate?
    setupPublicationExtension(
        p = p,
        publishing = publishing,
        config = config,
        useDokka = useDokka,
        sourceJarTask = sourceJarTask,
        type = ConfigurationType.GRADLE_PLUGIN,
    )

    setupPublicationRepositoryAndSigning(p, config, publishing, mavenRemoteRepo = false)
}

private fun FluxoKmpConfContext.setupPublicationKotlinJvm(
    p: Project,
    config: FluxoPublicationConfig,
    useDokka: Boolean,
) {
    if (!isTargetEnabled(KmpTargetCode.JVM)) {
        return
    }

    val publishing = p.applyMavenPublishPlugin(config)

    val sourcePaths = p.kotlinExtension.sourceSets[MAIN_SOURCE_SET_NAME].kotlin
    val sourceJarTask = p.registerSourceJarTask(sourcePaths)

    // The Kotlin/JVM plugin creates no publication (KGP does for KMP, FKC below for Android),
    // so without one `enablePublication` published nothing while `publishToMavenLocal` passed.
    // In `afterEvaluate` so a publication the consumer creates anywhere in the script wins
    // instead of publishing the same coordinates twice; drop it if FKC setup moves there.
    p.afterEvaluate {
        if (publishing.publications.withType<MavenPublication>().isEmpty()) {
            publishing.publications.create<MavenPublication>(JVM_PUBLICATION_NAME) {
                from(p.components[JAVA_COMPONENT_NAME])
            }
        }
    }

    setupPublicationExtension(p, publishing, config, useDokka = useDokka, sourceJarTask)
    setupPublicationRepositoryAndSigning(p, config, publishing)
}

private const val JVM_PUBLICATION_NAME = "maven"
private const val JAVA_COMPONENT_NAME = "java"

private fun FluxoKmpConfContext.setupPublicationJava(p: Project, config: FluxoPublicationConfig) {
    if (!isTargetEnabled(KmpTargetCode.JVM)) {
        return
    }

    val publishing = p.applyMavenPublishPlugin(config)

    val javaPluginExtension = p.the<JavaPluginExtension>()

    val sourcePaths = javaPluginExtension.sourceSets[MAIN_SOURCE_SET_NAME].java
    val sourceJarTask = p.registerSourceJarTask(sourcePaths)

    setupPublicationExtension(p, publishing, config, useDokka = false, sourceJarTask)
    setupPublicationRepositoryAndSigning(p, config, publishing)
}


internal fun MavenPublication.setupPublicationPom(
    project: Project,
    config: FluxoPublicationConfig,
) = pom { setupPublicationPom(project, config) }

/** @see com.vanniktech.maven.publish.MavenPublishBaseExtension.pomFromGradleProperties */
@Suppress("CyclomaticComplexMethod")
internal fun MavenPom.setupPublicationPom(
    project: Project,
    config: FluxoPublicationConfig,
) {
    project.logger.l("setup maven POM for '${config.projectName}'")

    name.set(config.projectName ?: name.get())
    description.set(config.projectDescription ?: description.get())
    // The POM url is the project's home page; the release's own link (a tag) belongs to scm.
    url.set(config.projectUrl ?: url.orNull ?: config.publicationUrl)

    config.inceptionYear?.let { inceptionYear.set(it) }

    if (!config.licenseName.isNullOrEmpty()) {
        // TODO: Add support for multiple licenses
        licenses {
            license {
                name.set(config.licenseName)
                // No `distribution`: optional (Central's example omits it), and it takes only
                // `repo` or `manual`, never the licence URL.
                config.licenseUrl?.let { url.set(it) }
            }
        }
    }

    developers {
        // TODO: Add support for multiple developers
        if (!config.developerId.isNullOrEmpty() ||
            !config.developerName.isNullOrEmpty() ||
            !config.developerEmail.isNullOrEmpty()
        ) {
            developer {
                config.developerId?.let { id.set(it) }
                config.developerName?.let { name.set(it) }
                config.developerEmail?.let { email.set(it) }
            }
        }
    }

    scm {
        url.set(config.publicationUrl ?: config.projectUrl)
        connection.set(config.scmUrl)
        developerConnection.set(config.scmUrl)
        config.scmTag.takeIf { !it.isNullOrEmpty() }?.let {
            tag.set(it)
        }
    }
}


internal fun FluxoKmpConfContext.setupPublicationRepositoryAndSigning(
    p: Project,
    config: FluxoPublicationConfig,
    publishing: PublishingExtension,
    mavenRemoteRepo: Boolean = true,
) {
    val isSigningEnabled = getIfSigningEnabled(config)
    p.validateSignedReleaseBeforeRemotePublish(config)
    if (isSigningEnabled) {
        p.pluginManager.apply(SIGNING_EXT_NAME)
        p.configureExtension<SigningExtension>(name = SIGNING_EXT_NAME) {
            p.logger.l("setup publications signing configuration")
            configureInMemoryPgpKeys(config)
            sign(publishing.publications)

            // Signature is a hard requirement if publishing a non-snapshot
            if (!config.isSnapshot) {
                this.isRequired = true
            }
        }
    }

    setupPublishingRepositories(p, config, publishing, mavenRemoteRepo)

    // Gradle 8+ workaround for https://github.com/gradle/gradle/issues/26091
    // and https://youtrack.jetbrains.com/issue/KT-46466
    // Also see
    // - https://github.com/voize-gmbh/reakt-native-toolkit/commit/baf0392
    // - https://github.com/gradle-nexus/publish-plugin/issues/208
    val tasks = p.tasks
    // TODO: Take jar tasks from project outputs instead of tasks?
    val jarTasks = arrayOf(
        tasks.withType<JarJvm>(),
        tasks.namedCompat { it.endsWith("Jar") },
    )
    val signingTasks = if (isSigningEnabled) tasks.withType<Sign>() else null
    signingTasks?.configureEach {
        // logger.v("setup signing task '$name' ('$path')")
        jarTasks.forEach { mustRunAfter(it) }
    }
    // AbstractPublishToMaven is a parent for PublishToMavenRepository
    tasks.withType<AbstractPublishToMaven>().configureEach {
        // logger.v("setup publication task '$name' ('$path')")
        signingTasks?.let { dependsOn(it) } // `shouldRunAfter` is not enough
        jarTasks.forEach { mustRunAfter(it) }
    }

    // Invalidate the jar task when the artifact version changes
    // (e.g., for the GIT HEAD-based snapshots)
    val version = config.version
    jarTasks.forEach {
        it.configureEach {
            inputs.property("fluxoVersion", version)
        }
    }
}

internal fun FluxoKmpConfContext.setupPublishingRepositories(
    p: Project,
    config: FluxoPublicationConfig,
    publishing: PublishingExtension,
    mavenRemoteRepo: Boolean,
) {
    val testLocalRepo = !testsDisabled
    if (!testLocalRepo && !mavenRemoteRepo) {
        return
    }

    publishing.repositories {
        if (testLocalRepo) {
            p.logger.l("'$LOCAL_REPO_NAME' maven repository added for tests and local development")
            maven {
                name = LOCAL_REPO_NAME
                url = p.uri(p.rootDir.resolve(LOCAL_REPO_PATH))
            }
        }
        if (mavenRemoteRepo) {
            val url = config.repositoryUrl
            if (url.isNullOrBlank()) {
                p.logger.l("skipping remote maven repository — `repositoryUrl` is unset")
            } else {
                maven {
                    setUrl(url)
                    p.logger.l("setup maven repository: $url")

                    credentials {
                        username = config.repositoryUserName
                        password = config.repositoryPassword
                    }
                }
            }
        }
    }

    // Use the local repository publication as a check.
    // `publishAllPublicationsToLocalDevRepository`.
    if (testLocalRepo) {
        p.replaceLocalSnapshotOnPublish()
        p.tasks.named(CHECK_TASK_NAME) {
            val repoName = LOCAL_REPO_NAME.uppercaseFirstChar()
            dependsOn("publishAllPublicationsTo${repoName}Repository")
        }
    }
}

/**
 * Every `check` publishes to the local repository, and Maven gives each snapshot publish new
 * timestamped files, so without this the folder grows by a whole copy of the library per run.
 * Only the version being published goes: releases and other versions stay for whoever uses them.
 */
private fun Project.replaceLocalSnapshotOnPublish() {
    val repository = rootDir.resolve(LOCAL_REPO_PATH)
    tasks.withType(PublishToMavenRepository::class.java).configureEach {
        // Read when the build is stored or run: a publication gets its coordinates late.
        val previous = provider {
            val isLocal = this.repository.name == LOCAL_REPO_NAME
            listOf(publication)
                .filter { isLocal && it.version.endsWith("-SNAPSHOT") }
                .map { "${it.groupId.replace('.', '/')}/${it.artifactId}/${it.version}" }
        }
        doFirst { previous.get().forEach { repository.resolve(it).deleteRecursively() } }
    }
}

internal fun getIfSigningEnabled(config: FluxoPublicationConfig): Boolean =
    config.isSigningEnabled

internal fun Project.validateSignedReleaseBeforeRemotePublish(config: FluxoPublicationConfig) {
    tasks.configureEach {
        // Only tasks that upload: one publication to one Maven repository, or the Plugin Portal
        // and Maven Central tasks. Lifecycle tasks (`publish`, `publishAll…`) upload nothing
        // themselves; the tasks they run are checked.
        val uploads = this is PublishToMavenRepository || name == "publishPlugins" ||
            name.contains("MavenCentral", ignoreCase = true)
        if (!uploads) return@configureEach
        // A `file:` repository stays on this machine (tests, local checks); only uploads must be
        // signed. A provider: maven-publish assigns the repository after this configureEach, and
        // the configuration cache drops it before execution but stores a provider's value.
        val task = this
        val toFileRepo = project.provider {
            (task as? PublishToMavenRepository)?.staysOnThisMachine() == true
        }
        doFirst {
            if (toFileRepo.get()) return@doFirst
            if (!config.isSnapshot && config.signingKey.isNullOrBlank()) {
                throw GradleException(
                    "Refusing to publish non-snapshot ${config.group}:${config.projectName}:" +
                        "${config.version} without SIGNING_KEY/signingInMemoryKey. " +
                        "Maven Central and Gradle Plugin Portal releases require signed " +
                        "artifacts; configure in-memory PGP signing before running $path.",
                )
            }
        }
    }
}

/**
 * Whether the task publishes only to a folder here. A `file:` URL alone does not prove it:
 * Vanniktech writes a Maven Central release to one and uploads that folder when the build ends.
 */
internal fun PublishToMavenRepository.staysOnThisMachine(): Boolean =
    repository.url.scheme == "file" && repository.name != "mavenCentral"

internal fun SigningExtension.configureInMemoryPgpKeys(config: FluxoPublicationConfig) {
    val signingKeyId = config.signingKeyId
    // A key may have no password, but Gradle ignores a key given with a null one
    // and then fails with "No configured signatory".
    val password = config.signingPassword.orEmpty()
    if (signingKeyId.isNullOrBlank()) {
        useInMemoryPgpKeys(config.signingKey, password)
    } else {
        useInMemoryPgpKeys(signingKeyId, config.signingKey, password)
    }
    project.failOnLockedSigningKey(if (password.isEmpty()) "not set" else "wrong")
}

/**
 * With a missing or wrong password Gradle reports only "checksum mismatch in checksum of 20 bytes",
 * so a build that will sign tries the key first, by signing nothing. In `whenReady`, because the
 * configuration cache already unlocks the key when it stores the tasks, before any of them runs.
 * A signatory the build set itself (such as `useGpgCmd()`) has its own password source.
 */
@AllowedGradleApi("Changes nothing, and the key is a cache input: a cache hit needs no replay")
private fun Project.failOnLockedSigningKey(passwordState: String) {
    gradle.taskGraph.whenReady {
        val signatory = requested<Sign>(this).firstOrNull()?.signatory as? PgpSignatory
        @Suppress("TooGenericExceptionCaught")
        try {
            signatory?.sign(ByteArray(0).inputStream())
        } catch (e: Exception) {
            throw GradleException(
                "Can't sign with the PGP signing key, most likely because " +
                    "SIGNING_PASSWORD (or signingInMemoryKeyPassword) is $passwordState.",
                e,
            )
        }
    }
}


private fun FluxoKmpConfContext.setupPublicationExtension(
    p: Project,
    publishing: PublishingExtension,
    config: FluxoPublicationConfig,
    useDokka: Boolean,
    sourceJarTask: Any? = null,
    type: ConfigurationType? = null,
) {
    val javadocTask = setupJavadocTask(p, config, useDokka = useDokka, type)
    publishing.publications.withType<MavenPublication>().configureEach {
        val pName = name

        config.projectName?.let { setArtifactId(p, projectName = it) }

        // Skip manual artifacts control for Gradle plugins
        val skipArtifacts = type === ConfigurationType.GRADLE_PLUGIN

        // No coordinates here: plugin markers get their final ones later, from java-gradle-plugin.
        val artifacts = if (skipArtifacts) "" else "; artifacts added"
        p.logger.l("setup maven publication '$pName'$artifacts")

        if (!skipArtifacts) {
            sourceJarTask?.let { artifact(it) }
            artifact(javadocTask)
        }

        setupPublicationPom(p.project, config)
    }
}

private fun MavenPublication.setArtifactId(p: Project, projectName: String) {
    // A marker's id comes from the plugin's own id; Gradle resolves `plugins {}` lines by it.
    if (name.endsWith(PLUGIN_MARKER_SUFFIX)) return

    // Each target of a multiplatform module has its own publication, `<module>-jvm`: with one id
    // for all, they overwrite each other. Kotlin writes the ids after the script, so rename then.
    if (p.mppExtOrNull != null) {
        p.afterEvaluate {
            val id = artifactId
            val isKotlins = id == p.name || id.startsWith(p.name + "-")
            if (isKotlins) artifactId = projectName + id.removePrefix(p.name)
        }
        return
    }

    val id = artifactId
    if (id.isNullOrBlank() || !id.startsWith(projectName, ignoreCase = true)) {
        p.logger.l("publication '$name': artifactId replace ($id -> $projectName)")
        artifactId = projectName
    }
}

/** `java-gradle-plugin` names a plugin marker's publication `<plugin>PluginMarkerMaven`. */
private const val PLUGIN_MARKER_SUFFIX = "PluginMarkerMaven"


// TODO: Make configurable (+ sanitize/verify)
private const val LOCAL_REPO_PATH = "_/local-repo"
private const val LOCAL_REPO_NAME = "localDev"

/** Also a plugin name! */
internal const val SIGNING_EXT_NAME = "signing"

internal const val PUBLISHING_EXT_NAME = "publishing"

private const val GRADLE_PLUGIN_EXT_NAME = "gradlePlugin"

internal fun Project.applyMavenPublishPlugin(config: FluxoPublicationConfig): PublishingExtension {
    setProjectPublicationProps(config)
    pluginManager.apply("maven-publish")
    return extensions.getByName<PublishingExtension>(PUBLISHING_EXT_NAME)
}

internal fun Project.setProjectPublicationProps(config: FluxoPublicationConfig) {
    val v = config.version
    if (v.contains("unspecified", ignoreCase = true) || v.isBlank()) {
        throw GradleException(
            "Publication of '$path' has no version: set `version` in the build script or in " +
                "fkcSetup*, or a `version` entry in the version catalog's [versions].",
        )
    }

    if (config.group.isBlank()) {
        throw GradleException(
            "Publication of '$path' has no group: set `group` in the build script or in " +
                "fkcSetup*, or a `group` entry in the version catalog's [versions].",
        )
    }

    group = config.group
    version = v
    config.projectDescription?.let { description = it }

    logger.l(formatSummary("Publication setup: v$v"))
}

internal val Project.gradlePluginExt: GradlePluginDevelopmentExtension
    get() = extensions.getByName<GradlePluginDevelopmentExtension>(GRADLE_PLUGIN_EXT_NAME)


private fun Project.registerSourceJarTask(sourcePaths: Any): NamedDomainObjectProvider<out Task> {
    val taskName = "sourcesJar"
    val existing = tasks.namedOrNull(taskName)
    // Source sets, never their `srcDirs`: those are copied when this runs and miss directories
    // added later (generated sources), while a source set stays lazy and carries the tasks that
    // generate them. Source sets may overlap (Kotlin's includes `src/main/java`), hence EXCLUDE.
    val provider = existing ?: tasks.registerCompat<Jar>(taskName) {
        from(sourcePaths)
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        group = LifecycleBasePlugin.BUILD_GROUP
        description = "Assembles a project sources jar."
        archiveClassifier.set("sources")
    }

    // Gradle 8+ workaround
    markAsMustRunAfterBuildConfigTasks(provider)
    return provider
}
