package fluxo.conf.feat

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.impl.envOrPropFlagValue
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.artifacts.verification.DependencyVerificationMode

/**
 * Fails a CI build that has dependency verification metadata but does not verify strictly.
 *
 * Why: builds commonly keep `org.gradle.dependency.verification=lenient` in gradle.properties so a
 * local bump does not stop on every new checksum, and rely on CI to verify strictly. The mode is
 * fixed before any script runs, so only a `-D` on the command line or in GRADLE_OPTS can raise
 * it; a CI job that forgot it silently accepts unpinned artifacts, which is exactly what the
 * metadata exists to stop. Failing at configuration is deliberate (unlike fluxo's end-of-build
 * verdicts): the unverified artifacts are already downloaded and on the classpath, and nothing
 * the build does afterwards can make them trusted.
 *
 * Not checked: builds without `gradle/verification-metadata.xml` (nothing to verify against),
 * metadata regeneration (`--write-verification-metadata`; verification does not gate it), and
 * builds with `ALLOW_LENIENT_CI_VERIFICATION` (e.g. a lane testing unpinned pre-release tools).
 */
internal fun FluxoKmpConfContext.requireStrictVerificationOnCi() {
    val root = rootProject
    val start = root.gradle.startParameter
    val lenientOnCi = isCI &&
        start.dependencyVerificationMode != DependencyVerificationMode.STRICT &&
        start.writeDependencyVerifications.isEmpty() &&
        File(root.rootDir, "gradle/verification-metadata.xml").exists() &&
        !root.envOrPropFlagValue(ALLOW_LENIENT)
    if (!lenientOnCi) return
    throw GradleException(
        "CI builds must verify dependencies strictly, but this one runs in " +
            "${start.dependencyVerificationMode} mode while gradle/verification-metadata.xml " +
            "exists, so unpinned artifacts are accepted. Add " +
            "-Dorg.gradle.dependency.verification=strict to the CI Gradle command or GRADLE_OPTS.",
    )
}

private const val ALLOW_LENIENT = "ALLOW_LENIENT_CI_VERIFICATION"
