package fluxo.compat

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Writing verification metadata pins the Kotlin/Native archive of every host the consumer's Kotlin
 * supports, and asks for no other: Kotlin 2.5 publishes none for Intel macOS, and one missing
 * archive fails the whole write.
 *
 * The real archives take hundreds of megabytes each, so a local repository serves an empty file
 * for each one Kotlin publishes (HTTP 200 on Maven Central for 2.5.0 and 2.5.20-Beta1, read
 * 2026-12-24), and it alone may answer for that module. A host that a later Kotlin adds or drops
 * fails this case: compare the list with Maven Central, then change it.
 */
internal fun runCrossHostToolchainsCase(row: Map<String, String>, tempDir: Path) {
    val kgp = row.getValue("kgpVersion")
    val archives = listOf("linux-x86_64.tar.gz", "macos-aarch64.tar.gz", "windows-x86_64.zip")
        .map { "kotlin-native-prebuilt-$kgp-$it" }
    val projectDir = tempDir.resolve("${row.getValue("id")}-cross-host")
    runConsumerCase(
        row,
        tempDir,
        rootProjectName = "compat-kmp-cross-host",
        projectDir = projectDir,
        tasks = listOf("help"),
        arguments = listOf("-PKMP_TARGETS_ALL=true", "--write-verification-metadata", "sha256"),
    ) {
        val repo = it.resolve("native-repo")
        val module = repo.resolve("org/jetbrains/kotlin/kotlin-native-prebuilt/$kgp")
        module.createDirectories()
        for (archive in archives) module.resolve(archive).writeText("")
        val settings = it.resolve("settings.gradle.kts")
        settings.writeText(
            settings.readText() + """

            dependencyResolutionManagement.repositories {
                exclusiveContent {
                    forRepository {
                        maven("${repo.toUri()}") { metadataSources { artifact() } }
                    }
                    filter { includeModule("org.jetbrains.kotlin", "kotlin-native-prebuilt") }
                }
            }
            """.trimIndent(),
        )
        it.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("org.jetbrains.kotlin.multiplatform") version "$kgp"
                id("${pluginId()}") version "${pluginVersion()}"
            }

            fkcSetupMultiplatform(
                config = {
                    setupVerification = false
                    enablePublication = false
                    enableGradleDoctor = false
                    setupCoroutines = false
                },
                kmp = { linuxX64() },
            )
            """.trimIndent(),
        )
    }
    val metadata = projectDir.resolve("gradle/verification-metadata.xml").readText()
    val missing = archives.filter { "name=\"$it\"" !in metadata }
    check(missing.isEmpty()) { "Archives not pinned: $missing\n$metadata" }
}
