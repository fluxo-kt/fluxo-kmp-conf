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
internal fun ApplicationExtension.setupSigningIn(project: Project, signDebugWithRelease: Boolean) {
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
                    maybeCreate(RELEASE)
                        .configureFrom(properties, project, releaseKeyAlias, release = true)
                }
            }
            // The upper-case spelling most Android projects and templates use; fluxo's own keys
            // win when both are present. KEY_PASSWORD falls back to the store password, as above.
            val storePath = properties["STORE_FILE"]?.toString()
            val upperAlias = properties["KEY_ALIAS"]?.toString()
            if (!releaseConfigured && !storePath.isNullOrBlank() && !upperAlias.isNullOrBlank()) {
                releaseConfigured = true
                maybeCreate(RELEASE).apply {
                    project.logger.l(":signing: 'release' loaded from STORE_FILE/KEY_ALIAS")
                    keyAlias = upperAlias
                    storeFile = project.getKeystoreFile(storePath)
                    storePassword = properties["STORE_PASSWORD"]?.toString()
                    keyPassword = properties["KEY_PASSWORD"]?.toString()
                        .orEmpty().ifEmpty { storePassword }
                    enableMaxSigning()
                }
            }
        }

        // Without a release key, `release` exists but stays empty: build scripts can still name
        // it and debug builds work, while a release artifact that uses it fails before packaging
        // (`guardEmptyReleaseSigning`). A silent copy of the debug key shipped builds that Play
        // rejects at upload; the opt-in brings it back for local release runs only, never under
        // RELEASE, whose artifacts are the ones that ship.
        if (releaseConfigured && signDebugWithRelease) {
            // Services bound to the app's signing certificate (sign-in, billing, an API key
            // restricted by fingerprint) then accept debug installs too.
            val release = get(RELEASE)
            debug.storeFile = release.storeFile
            debug.storePassword = release.storePassword
            debug.keyAlias = release.keyAlias
            debug.keyPassword = release.keyPassword
            project.logger.l(":signing: 'debug' signed with the release key")
        }
        if (!releaseConfigured) {
            // `maybeCreate` throughout: a consumer may declare `release` itself (a build script, a
            // convention plugin); fluxo fills it in rather than failing on the duplicate name.
            project.setupKeylessRelease(maybeCreate(RELEASE), debug, roots)
        }
    }
}

private fun Project.setupKeylessRelease(
    release: ApkSigningConfig,
    debug: ApkSigningConfig,
    roots: List<File>,
) {
    val debugOptIn = signReleaseWithDebugKey()
    if (debugOptIn && !isRelease().get()) {
        logger.w(
            "SIGN_RELEASE_WITH_DEBUG: 'release' is signed with the DEBUG key. " +
                "Fine to test locally; Play rejects such an upload.",
        )
        release.copySigningFrom(debug)
        return
    }
    if (debugOptIn) {
        logger.w(
            "SIGN_RELEASE_WITH_DEBUG is ignored under RELEASE: a release build " +
                "is meant to ship, so it needs the real key in $SIGNING_PROPERTIES.",
        )
    }
    logger.l(":signing: no release key in $SIGNING_PROPERTIES, 'release' empty")
    guardEmptyReleaseSigning(roots)
}

/**
 * What happens to a variant whose build type signs with the empty `release` config:
 * - debuggable: it gets the debug key, per variant. Play rejects a debuggable upload anyway, so
 *   nothing debug-signed can ship this way, and debug-like build types keep building on a
 *   checkout without the release key (some apps sign their debug builds with the release key
 *   when it is there, e.g. for SHA-bound services).
 * - otherwise: it fails before its APK or bundle is written, with what to do. Unguarded, AGP 9
 *   fails with "Keystore file not set", which names no file and no key, and AGP 8 silently
 *   writes an unsigned artifact.
 * Build types are read in `finalizeDsl`, after the consumer's script assigned their configs, so a
 * build type the consumer points at another config (`signingConfigs["debug"]`) is left alone.
 * A flavour-level config, or a keystore path that doesn't exist, keeps AGP's own behaviour.
 */
@Suppress("UnstableApiUsage") // `SigningConfig.setConfig` is @Incubating.
private fun Project.guardEmptyReleaseSigning(roots: List<File>) {
    val components = extensions.findByType(ApplicationAndroidComponentsExtension::class.java)
        ?: return
    val debuggable = mutableSetOf<String>()
    val shippable = mutableSetOf<String>()
    var debugConfig: com.android.build.api.dsl.SigningConfig? = null
    components.finalizeDsl { android ->
        val release = android.signingConfigs.findByName(RELEASE)
        if (release?.storeFile == null) {
            debugConfig = android.signingConfigs.findByName(DEBUG)
            for (bt in android.buildTypes) {
                if (bt.signingConfig?.name != RELEASE) continue
                (if (bt.isDebuggable) debuggable else shippable) += bt.name
            }
        }
    }
    // Plain strings only: the configuration cache serialises what the task action captures.
    val searched = roots.joinToString { it.resolve(SIGNING_PROPERTIES).path }
    components.onVariants { variant ->
        if (variant.buildType in debuggable) {
            // `setConfig` is the only form AGP 8 has; AGP 9 deprecates it for `from(…)`.
            val debugKey = debugConfig
            if (debugKey != null) {
                noSuchMethodSafe {
                    @Suppress("DEPRECATION")
                    variant.signingConfig.setConfig(debugKey)
                }
            }
            return@onVariants
        }
        if (variant.buildType !in shippable) return@onVariants
        val name = variant.name
        val v = name.replaceFirstChar(Char::titlecase)
        // AGP 8 creates `validateSigning<V>` only for a signing-ready config (8.13.2
        // `TaskManager.createValidateSigningTask`), so an empty one silently yields an unsigned
        // artifact there; AGP 9 creates it and fails with its own message. The packaging tasks
        // exist on both lines and run before an APK or bundle is written.
        val guarded = setOf("validateSigning$v", "package$v", "package${v}Bundle")
        tasks.matching { it.name in guarded }.configureEach {
            doFirst {
                throw GradleException(
                    "'$name' signs with the 'release' config, which has no key. " +
                        "Put releaseKeyAlias, releaseKeystorePath, releaseKeystorePassword " +
                        "(and releaseKeyPassword if different), or STORE_FILE, KEY_ALIAS, " +
                        "STORE_PASSWORD (and KEY_PASSWORD), in $SIGNING_PROPERTIES, " +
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
