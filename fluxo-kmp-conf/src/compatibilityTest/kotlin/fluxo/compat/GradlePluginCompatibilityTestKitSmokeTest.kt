package fluxo.compat

import java.nio.file.Path
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

internal class GradlePluginCompatibilityTestKitSmokeTest {

    private val tempDir: Path = newCompatProjectsDir()

    @TestFactory
    fun generatedGradlePluginConsumersPublishTheRequestedPluginId(): Iterable<DynamicTest> =
        selectedRows("gradle-plugin").flatMap { row ->
            gradlePluginCases(row).map { (name, run) ->
                compatTest("${row.getValue("id")} $name".trimEnd()) { run(tempDir) }
            }
        }
}
