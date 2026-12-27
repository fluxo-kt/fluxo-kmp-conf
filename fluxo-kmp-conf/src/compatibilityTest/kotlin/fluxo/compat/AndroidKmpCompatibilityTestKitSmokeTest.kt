package fluxo.compat

import java.nio.file.Path
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

internal class AndroidKmpCompatibilityTestKitSmokeTest {

    private val tempDir: Path = newCompatProjectsDir()

    @TestFactory
    fun generatedAgp8KmpConsumersUseLegacyAndroidPath(): Iterable<DynamicTest> =
        selectedRows("android-kmp-agp8").map { row ->
            compatTest(row.getValue("id")) {
                runAgp8KmpConsumer(row, tempDir)
            }
        }

    @TestFactory
    fun generatedAgp8KmpLibraryPluginConsumers(): Iterable<DynamicTest> =
        selectedRows("android-kmp-agp8").flatMap { row ->
            listOf("8.4.0", "8.8.0", "8.11.1", row.getValue("agpVersion")).map { agp ->
                compatTest("${row.getValue("id")}-kmp-library-plugin-$agp") {
                    runAgp8KmpLibraryPluginCase(row, tempDir, agp)
                }
            }
        }

    @TestFactory
    fun generatedAgp9KmpConsumersUseKmpAwareAndroidPath(): Iterable<DynamicTest> =
        selectedRows("android-kmp-agp9").flatMap { row ->
            agp9KmpCases(row).map { (name, run) ->
                compatTest(row.getValue("id") + " " + name) { run(tempDir) }
            }
        }

    @TestFactory
    fun generatedAgp9KmpAppConsumersFailWithMigrationGuidance(): Iterable<DynamicTest> =
        selectedRows("android-kmp-agp9-app-unsupported").map { row ->
            compatTest(row.getValue("id")) {
                runAgp9KmpAppUnsupportedConsumer(row, tempDir)
            }
        }

    @TestFactory
    fun generatedKmpNewApiFailsCheckAtBuildEnd(): Iterable<DynamicTest> =
        selectedRows("android-kmp-agp8", "android-kmp-agp9").map { row ->
            compatTest(row.getValue("id")) {
                val script = if (row.getValue("fixture") == "android-kmp-agp8") {
                    markerAgp8KmpBuildScript(row)
                } else {
                    markerAgp9KmpBuildScript(row)
                }
                runKmpNewApiFailsCheck(row, tempDir, script)
            }
        }
}
