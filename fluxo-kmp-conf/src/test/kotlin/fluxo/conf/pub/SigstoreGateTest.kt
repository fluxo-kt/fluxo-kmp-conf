package fluxo.conf.pub

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * [uploadsRemotely] decides whether Sigstore signs: a false "no" ships an unsigned release, a
 * false "yes" blocks a local or file-repository publish on a browser sign-in. The repository
 * names come from real builds: Vanniktech's `mavenCentral`, a build-local `checks` file repo.
 */
internal class SigstoreGateTest {
    private val repos = mapOf("mavencentral" to "https", "checks" to "file")

    private fun uploads(vararg tasks: String, schemes: Map<String, String?> = repos) =
        uploadsRemotely(tasks.toSet(), schemes)

    @Test
    fun `release uploads sign`() {
        assertTrue(uploads("publishAndReleaseToMavenCentral"))
        assertTrue(uploads(":lib:publishToMavenCentral"))
        assertTrue(uploads("publishAllPublicationsToMavenCentralRepository"))
        assertTrue(uploads("publishPlugins"))
        assertTrue(uploads("publish"))
    }

    @Test
    fun `local and file-repository publishes skip`() {
        assertFalse(uploads("publishToMavenLocal"))
        assertFalse(uploads("publishPluginMavenPublicationToMavenLocal"))
        assertFalse(uploads("publishAllPublicationsToChecksRepository"))
        assertFalse(uploads("publishKotlinMultiplatformPublicationToChecksRepository"))
        assertFalse(uploads("check", "assemble"))
        assertFalse(uploads("publish", schemes = mapOf("checks" to "file")))
    }

    @Test
    fun `an undeclared repository counts as remote`() {
        assertTrue(uploads("publishAllPublicationsToNexusRepository"))
        // A repository named like the delimiter must not confuse the parse.
        val tools = "publishProtoPublicationToToolsRepository"
        assertTrue(uploads(tools, schemes = mapOf("tools" to "https")))
        assertFalse(uploads(tools, schemes = mapOf("tools" to "file")))
    }
}
