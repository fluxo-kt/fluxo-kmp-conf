package fluxo.compat

import java.nio.file.Path
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

internal class KotlinJvmCompatibilityTestKitSmokeTest {

    private val tempDir: Path = newCompatProjectsDir()

    @TestFactory
    fun generatedKotlinJvmConsumersRunRequiredLifecycleTasks(): Iterable<DynamicTest> =
        selectedRows("kotlin-jvm").flatMap { row ->
            kotlinJvmConsumerCases(row, tempDir).map { (case, run) ->
                compatTest("${row.getValue("id")} $case", run)
            }
        }
}
