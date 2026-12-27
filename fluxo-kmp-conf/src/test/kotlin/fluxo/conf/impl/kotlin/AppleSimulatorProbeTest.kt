package fluxo.conf.impl.kotlin

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** A missed match skips every simulator test while the build stays green. */
internal class AppleSimulatorProbeTest {

    @Test
    fun `finds the runtime whatever the JSON spacing, and only that one`() {
        // Apple pretty-prints today; the spacing is not a contract.
        for (json in listOf("""{ "platform" : "iOS" }""", """{"platform":"iOS"}""")) {
            assertTrue(simctlReportsRuntime(json, "iOS"), json)
            assertFalse(simctlReportsRuntime(json, "tvOS"), json)
        }
        assertFalse(simctlReportsRuntime("""{"platform":"iOS-17-0"}""", "iOS"))
        assertFalse(simctlReportsRuntime("", "iOS"))
    }
}
