import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

internal class SigningKeyTest {

    @Test
    fun `finds the key inside a pasted property line with escaped line breaks`() {
        val pasted = "signingInMemoryKey=\"$PGP_KEY\"".replace("\n", "\\n")
        assertEquals(PGP_KEY, pasted.normalizeSigningKey())
    }

    @Test
    fun `keeps a key given without its header lines, only trimmed`() {
        assertEquals("key-body", "  key-body  ".normalizeSigningKey())
    }

    private companion object {
        private val PGP_KEY = """
            -----BEGIN PGP PRIVATE KEY BLOCK-----
            
            test-key-body
            -----END PGP PRIVATE KEY BLOCK-----
        """.trimIndent()
    }
}
