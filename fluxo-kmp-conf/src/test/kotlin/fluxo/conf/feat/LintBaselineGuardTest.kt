package fluxo.conf.feat

import java.io.File
import kotlin.io.path.createTempFile
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

internal class LintBaselineGuardTest {

    @Test
    fun `style debt passes`() {
        assertNull(lintBaselineFailure(baseline("UnusedResources", "IconMissingDensityFolder")))
    }

    @Test
    fun `each class of never-baselined issue fails with its own fix`() {
        val message = lintBaselineFailure(
            baseline("UnusedResources", "NewApi", "GradleDependency", "MissingTranslation"),
        )
        checkNotNull(message)
        assertTrue("[NewApi]" in message, message)
        assertTrue("[GradleDependency]" in message, message)
        assertTrue("[MissingTranslation]" in message, message)
        assertTrue("UnusedResources" !in message, message)
    }

    @Test
    fun `a doctype is rejected`() {
        val doctype = """<!DOCTYPE issues [<!ENTITY x "y">]>"""
        val file = xml("""$doctype<issues><issue id="NewApi"/></issues>""")
        assertFailsWith<Exception> { lintBaselineIssueIds(file) }
    }

    private fun baseline(vararg ids: String) =
        xml(ids.joinToString("", "<issues format=\"6\">", "</issues>") { "<issue id=\"$it\"/>" })

    private fun xml(text: String): File = createTempFile("lint-baseline", ".xml").toFile().apply {
        deleteOnExit()
        writeText(text)
    }
}
