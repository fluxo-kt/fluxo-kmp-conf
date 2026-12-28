package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * AGP 8 also ships the KMP-aware `com.android.kotlin.multiplatform.library` plugin, which a
 * consumer may apply itself; its target is configured with AGP 8's `androidLibrary {}` DSL.
 * Before AGP 8.8 the plugin has an older target type, which FKC's setup can't use: there it
 * skips that setup with one warning instead of failing with `NoClassDefFoundError`.
 *
 * AGP 8 reports that target as a plain JVM one. Treated so, it compiled to 17 and a release build
 * failed on `android.jar`, which "declares java.* classes".
 */
internal fun runAgp8KmpLibraryPluginCase(row: Map<String, String>, tempDir: Path, agp: String) {
    val agpRow = row + ("agpVersion" to agp)
    val (major, minor) = agp.split('.').map(String::toInt)
    val skipped = major == 8 && minor < 8
    val projectDir = tempDir.resolve(row.getValue("id") + "-kmp-library-plugin-$agp")
    val output = runConsumerCase(
        agpRow,
        tempDir,
        rootProjectName = "compat-agp8-kmp-library-plugin",
        projectDir = projectDir,
        tasks = listOf(if (skipped) "help" else "compileAndroidMain"),
        arguments = listOf("-PRELEASE=true"),
        forbiddenOutput = KMP_NO_TARGET_DIAGNOSTICS,
    ) {
        it.resolve("build.gradle.kts").writeText(agp8KmpLibraryPluginBuildScript(agpRow))
        writeAndroidKmpSources(it)
    }.output
    check(output.contains(SKIP_WARNING) == skipped) {
        "AGP $agp: the skip warning must appear only before AGP 8.8:\n$output"
    }
    if (!skipped) checkAndroidClassesAreJava11(projectDir)
}

private const val SKIP_WARNING = "FluxoKMPConf doesn't set up its Android targets"

private fun agp8KmpLibraryPluginBuildScript(row: Map<String, String>) =
    """
    plugins {
        id("org.jetbrains.kotlin.multiplatform") version "${row.getValue("kgpVersion")}"
        id("com.android.kotlin.multiplatform.library") version "${row.getValue("agpVersion")}"
        id("${pluginId()}") version "${pluginVersion()}"
    }

    fkcSetupMultiplatform(
        config = {
            setupVerification = false
            enablePublication = false
            enableGradleDoctor = false
            setupCoroutines = false
        },
        kmp = { jvm() },
    )

    kotlin {
        androidLibrary {
            namespace = "compat.agp8.kmp.library"
            compileSdk = 35
            minSdk = 24
        }
    }
    """.trimIndent()
