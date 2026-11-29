package fluxo.conf.feat

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

internal class ReleaseClasspathFilterTest {

    @Test
    fun `production libraries whose names contain test words pass, test libraries fail`() {
        // Real coordinates. The first three are production libraries a substring rule rejected.
        val verdicts = mapOf(
            "com.yandex.div:assertion:32.18.1" to false,
            "org.jetbrains.kotlinx:kotlinx-io-bytestring:0.8.0" to false,
            "io.github.davidburstrom.contester:contester-breakpoint:0.2.0" to false,
            "androidx.fragment:fragment:1.9.1" to false,
            "junit:junit:4.13.2" to true,
            "org.junit.jupiter:junit-jupiter-api:5.12.0" to true,
            "io.mockk:mockk-android:1.14.0" to true,
            "com.squareup.okhttp3:mockwebserver:5.1.0" to true,
            "androidx.test:core:1.7.0" to true,
            "androidx.fragment:fragment-testing:1.9.1" to true,
            "com.google.truth:truth:1.4.4" to true,
            "org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2" to true,
            // Test libraries v0.22.0's substring rule caught by `test`/`assert` prefixes.
            "org.testng:testng:7.10.2" to true,
            "org.testcontainers:postgresql:1.20.4" to true,
            "org.assertj:assertj-core:3.27.3" to true,
        )
        assertEquals(verdicts, verdicts.mapValues { (coordinate, _) -> isTestLibrary(coordinate) })
    }
}
