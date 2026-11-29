package fluxo.conf.feat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BuildConfigTypeTest {

    /** Each literal must compile back to the original text; a wrong escape breaks the build. */
    @Test
    fun stringLiteralsSurviveJavaLexing() {
        assertEquals("\"a\\\"b\"", javaLiteral("a\"b"))
        assertEquals("\"C:\\\\dir\"", javaLiteral("C:\\dir"))
        assertEquals("\"line\\nnext\"", javaLiteral("line\nnext"))
        // A literal `\u000a` in the text must stay text, not become a newline before lexing.
        assertEquals("\"\\\\u000a\"", javaLiteral("\\u000a"))
        // Control characters use three-digit octal, never a Unicode escape javac would
        // pre-expand; a short escape would swallow the following digit.
        assertEquals("\"\\0012\"", javaLiteral("\u00012"))
        assertEquals("\"\$x\"", javaLiteral("\$x"))
    }

    @Test
    fun longLiteralsCarryTheirSuffix() {
        // Without `L`, a value above Int.MAX_VALUE does not compile.
        assertEquals("4000000000L", javaLiteral(4_000_000_000L))
    }

    @Test
    fun unsupportedTypeNamesTheFieldAndTheFix() {
        val e = assertFailsWith<IllegalArgumentException> {
            buildConfigTypeOf("RATIO", Double::class)
        }
        val message = e.message.orEmpty()
        assertTrue("RATIO" in message && "String, Boolean, Int or Long" in message, message)
    }
}
