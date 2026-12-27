package fluxo.conf.dsl.impl

import fluxo.conf.dsl.FluxoPublicationConfig
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

internal class PublicationDefaultsTest {

    @Test
    fun `release defaults derive from the final configured version`() {
        val config = FluxoPublicationConfig(
            group = "io.github.fluxo-kt",
            version = "0.14.1",
            projectName = "fluxo-kmp-conf",
            publicationUrl = null,
            isSnapshot = true,
            scmTag = null,
        )

        config.finalizePublicationDefaults(
            githubProjectUrl = "https://github.com/fluxo-kt/fluxo-kmp-conf",
            // Reading it runs git, which would discard the configuration cache on every commit.
            fallbackScmTag = { error("a release version must not read the git fallback") },
            reproducibleArtifacts = true,
            localSnapshotSuffix = "-local",
        )

        assertFalse(config.isSnapshot)
        assertEquals("v0.14.1", config.scmTag)
        assertEquals(
            "https://github.com/fluxo-kt/fluxo-kmp-conf/tree/v0.14.1",
            config.publicationUrl,
        )
    }

    @Test
    fun `the commit replaces only a patch version`() {
        fun stamp(version: String) = reproducibleSnapshotVersion(version, "abc1234", "", Date())
        assertEquals("0.14-abc1234-SNAPSHOT", stamp("0.14.1-SNAPSHOT"))
        assertEquals("1.2-abc1234-SNAPSHOT", stamp("1.2-SNAPSHOT"))
        assertEquals("1-abc1234-SNAPSHOT", stamp("1-SNAPSHOT"))
    }

    @Test
    fun `a reproducible snapshot is named after the configured scm tag, else the git one`() {
        for ((configured, tag) in listOf(null to "abc1234", "custom123" to "custom123")) {
            assertSnapshotNamedAfter(configured, tag)
        }
    }

    private fun assertSnapshotNamedAfter(configuredTag: String?, tag: String) {
        val config = FluxoPublicationConfig(
            group = "io.github.fluxo-kt",
            version = "0.14.1-SNAPSHOT",
            projectName = "fluxo-kmp-conf",
            publicationUrl = null,
            scmTag = configuredTag,
        )

        config.finalizePublicationDefaults(
            githubProjectUrl = "https://github.com/fluxo-kt/fluxo-kmp-conf",
            fallbackScmTag = { "abc1234" },
            reproducibleArtifacts = true,
            localSnapshotSuffix = "-local",
        )

        assertTrue(config.isSnapshot)
        assertEquals("0.14-$tag-SNAPSHOT", config.version)
        assertEquals(tag, config.scmTag)
        assertEquals(
            "https://github.com/fluxo-kt/fluxo-kmp-conf/tree/$tag",
            config.publicationUrl,
        )
    }

    @Test
    fun `local reproducible snapshot uses stable timestamp and build suffix fallback`() {
        val result = reproducibleSnapshotVersion(
            rawVersion = "0.14.1-SNAPSHOT",
            scmTag = "",
            localSnapshotSuffix = "-42",
            timestamp = Date(0),
        )

        assertEquals("0.14.1-700101000000-42-SNAPSHOT", result)
    }
}
