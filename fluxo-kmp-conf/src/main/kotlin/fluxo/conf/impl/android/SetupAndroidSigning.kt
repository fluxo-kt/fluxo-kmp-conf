package fluxo.conf.impl.android

import com.android.build.api.dsl.ApkSigningConfig
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import fluxo.conf.impl.get
import fluxo.log.l
import fluxo.log.w
import isRelease
import java.io.File
import java.util.Properties
import org.gradle.api.GradleException
import org.gradle.api.Project
import signReleaseWithDebugKey

private const val SIGNING_PROPERTIES = "signing.properties"

// TODO: Support for ENV variables instead of file for more straightforward CI/CD

/** Configure signing dynamically with `signing.properties` file */
internal fun ApplicationExtension.setupSigningIn(project: Project) {
    signingConfigs {
        val debug = get(DEBUG)
        debug.enableMaxSigning()

        var releaseConfigured = false
        val roots = project.signingRoots()
        // Read through `providers.fileContents`: it makes each candidate file, and its absence, a
        // configuration-cache input, so creating `signing.properties` later invalidates a cached
        // empty `release` config. A plain `canRead()`/stream read is not tracked that way.
        val propsText = roots.firstNotNullOfOrNull { root ->
            val file = root.resolve(SIGNING_PROPERTIES)
            project.providers.fileContents(project.layout.file(project.provider { file }))
                .asText.orNull
        }

        if (propsText != null) {
            val properties = Properties()
            properties.load(propsText.reader())

            val alias = properties["keyAlias"]?.toString()
            if (!alias.isNullOrEmpty()) {
                releaseConfigured = alias == RELEASE
                @Suppress("UnnecessaryApply")
                maybeCreate(alias).apply {
                    configureFrom(properties, project, alias, release = false)
                }
            }
            if (!releaseConfigured) {
                val releaseKeyAlias = properties["releaseKeyAlias"]?.toString()
                if (!releaseKeyAlias.isNullOrEmpty()) {
                    releaseConfigured = true
                    create(RELEASE) {
                        configureFrom(properties, project, releaseKeyAlias, release = true)
                    }
                }
            }
        }

        // Without a release key, `release` exists but stays empty: build scripts can still name
        // it and debug builds work, while a release artifact that uses it fails at signing
        // (`failUnsignedReleases`). A silent copy of the debug key shipped builds that Play
        // rejects at upload; the opt-in brings it back for local release runs only, never under
        // RELEASE, whose artifacts are the ones that ship.
        if (!releaseConfigured) {
            val debugOptIn = project.signReleaseWithDebugKey()
            val shipping = project.isRelease().get()
            val release = create(RELEASE)
            if (debugOptIn && !shipping) {
                project.logger.w(
                    "SIGN_RELEASE_WITH_DEBUG: 'release' is signed with the DEBUG key. " +
                        "Fine to test locally; Play rejects such an upload.",
                )
                release.copySigningFrom(debug)
            } else {
                if (debugOptIn) {
                    project.logger.w(
                        "SIGN_RELEASE_WITH_DEBUG is ignored under RELEASE: a release build " +
                            "is meant to ship, so it needs the real key in $SIGNING_PROPERTIES.",
                    )
                }
                project.logger.l(":signing: no release key in $SIGNING_PROPERTIES; 'release' is empty")
                project.failUnsignedReleases(roots)
            }
        }
    }
}

/**
 * A variant whose build type signs with the empty `release` config fails in its own
 * `validateSigning<Variant>`, the task every signing path (assemble, bundle, install) runs right
 * before signing, with what to do: AGP's own "Keystore file not set" names no file and no key.
 * Build types are read in `finalizeDsl`, after the consumer's script assigned their configs, so a
 * build type the consumer points at another config (`signingConfigs["debug"]`) never fails here.
 * A flavour-level config, or a keystore path that doesn't exist, keeps AGP's own error.
 */
private fun Project.failUnsignedReleases(roots: List<File>) {
    val components = extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
        ?: return
    val unsignedBuildTypes = mutableSetOf<String>()
    components.finalizeDsl { android ->
        val release = android.signingConfigs.findByName(RELEASE)
        if (release?.storeFile == null) {
            android.buildTypes.filter { it.signingConfig?.name == RELEASE }
                .mapTo(unsignedBuildTypes) { it.name }
        }
    }
    // Plain strings only: the configuration cache serialises what the task action captures.
    val searched = roots.joinToString { it.resolve(SIGNING_PROPERTIES).path }
    components.onVariants { variant ->
        if (variant.buildType !in unsignedBuildTypes) return@onVariants
        val name = variant.name
        val task = "validateSigning${name.replaceFirstChar(Char::titlecase)}"
        tasks.matching { it.name == task }.configureEach {
            doFirst {
                throw GradleException(
                    "'$name' signs with the 'release' config, which has no key. " +
                        "Put releaseKeyAlias, releaseKeystorePath, releaseKeystorePassword " +
                        "(and releaseKeyPassword if different) in $SIGNING_PROPERTIES, " +
                        "searched at: $searched. To test a release build locally with the debug " +
                        "key, set SIGN_RELEASE_WITH_DEBUG=true.",
                )
            }
        }
    }
}

private fun ApkSigningConfig.copySigningFrom(source: ApkSigningConfig) {
    storeFile = source.storeFile
    storePassword = source.storePassword
    keyAlias = source.keyAlias
    keyPassword = source.keyPassword
    enableMaxSigning()
}

private fun ApkSigningConfig.configureFrom(
    properties: Properties,
    project: Project,
    alias: String,
    release: Boolean,
) {
    project.logger.l(":signing: '$name' configuration loaded from properties")
    keyAlias = alias

    val storeFileKey = if (release) "releaseKeystorePath" else "keystorePath"
    storeFile = project.getKeystoreFile(properties[storeFileKey])

    val passwordKey = if (release) "releaseKeystorePassword" else "keystorePassword"
    val password = properties[passwordKey]?.toString()
    storePassword = password

    val keyPasswordKey = if (release) "releaseKeyPassword" else "keyPassword"
    keyPassword = properties[keyPasswordKey]?.toString()
        .orEmpty().ifEmpty { password }

    enableMaxSigning()
}

/**
 * Where `signing.properties` and a relative keystore path are looked up, in precedence order:
 * the root project (shared by every module), the module, then the Gradle user home, which keeps
 * release keys outside every checkout. One list for both lookups, so a keystore next to the
 * properties file is always found.
 */
private fun Project.signingRoots(): List<File> = listOf(
    isolated.rootProject.projectDirectory.asFile,
    projectDir,
    gradle.gradleUserHomeDir,
).distinct()

/** An absolute path as given; a relative one in the first root holding it (else the first root). */
private fun Project.getKeystoreFile(rawPath: Any?): File {
    val path = File(rawPath.toString())
    if (path.isAbsolute) return path
    val roots = signingRoots()
    return roots.map { it.resolve(path).absoluteFile }.firstOrNull { it.isFile }
        ?: roots.first().resolve(path).absoluteFile
}

private fun ApkSigningConfig.enableMaxSigning() {
    enableV1Signing = true
    enableV2Signing = true
    try {
        enableV3Signing = true
        enableV4Signing = true
    } catch (_: Throwable) {
    }
}
