package fluxo.conf.feat

import java.io.File
import kotlin.io.path.createTempFile
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
    fun `project-declared ids are judged and dropped like the built-in ones`() {
        val extra = setOf("MissingPermission", "NewApi")
        val file = baseline("UnusedResources", "MissingPermission")
        assertNull(lintBaselineFailure(file), "an undeclared id is style debt")
        val message = checkNotNull(lintBaselineFailure(file, extra))
        assertTrue("[MissingPermission]" in message, message)
        assertTrue("lintRulesNeverBaselined" in message, message)
        dropNeverBaselined(file, extra)
        assertEquals(listOf("UnusedResources"), lintBaselineIssueIds(file))
    }

    @Test
    fun `a doctype is rejected`() {
        val doctype = """<!DOCTYPE issues [<!ENTITY x "y">]>"""
        val file = xml("""$doctype<issues><issue id="NewApi"/></issues>""")
        assertFailsWith<Exception> { lintBaselineIssueIds(file) }
    }

    @Test
    fun `regeneration drops what must be fixed and keeps style debt`() {
        val file = baseline("UnusedResources", "NewApi", "MissingTranslation", "UnusedResources")
        dropNeverBaselined(file)
        assertEquals(listOf("UnusedResources", "UnusedResources"), lintBaselineIssueIds(file))
        assertNull(lintBaselineFailure(file))
    }

    @Test
    fun `a baseline left empty by regeneration is deleted`() {
        val file = baseline("NewApi")
        dropNeverBaselined(file)
        assertFalse(file.exists())
        dropNeverBaselined(file)
    }

    @Test
    fun `variant baselines merge as multisets, keyed by every location`() {
        val shared = issue("UnusedResources", "a.kt:1")
        val twiceOnOneLine = issue("Typos", "b.kt:2")
        val debug = xml("<issues format=\"6\">$shared$twiceOnOneLine$twiceOnOneLine</issues>")
        val release = xml(
            "<issues>$shared$twiceOnOneLine${issue("Typos", "b.kt:2", "c.kt:3")}" +
                "${issue("NewApi", "d.kt:4")}</issues>",
        )
        val out = xml("")
        mergeLintBaselines(listOf(debug, release), out, dropNeverBaseline = true)
        // Shared: once, not once per variant. Within one variant: kept twice. A secondary location
        // makes a distinct issue. NewApi is never baselined.
        val expected = listOf("Typos", "Typos", "Typos", "UnusedResources")
        assertEquals(expected, lintBaselineIssueIds(out))
        assertTrue("format=\"6\"" in out.readText())
    }

    @Test
    fun `a merge with nothing left deletes the baseline`() {
        val out = xml("<issues><issue id=\"Stale\"/></issues>")
        mergeLintBaselines(listOf(baseline("NewApi")), out, dropNeverBaseline = true)
        assertFalse(out.exists())
        mergeLintBaselines(emptyList(), out, dropNeverBaseline = true)
        assertFalse(out.exists())
    }

    private fun issue(id: String, vararg locations: String) = locations.joinToString(
        separator = "",
        prefix = "<issue id=\"$id\" message=\"m\">",
        postfix = "</issue>",
    ) {
        val (file, line) = it.split(':')
        "<location file=\"$file\" line=\"$line\"/>"
    }

    private fun baseline(vararg ids: String) =
        xml(ids.joinToString("", "<issues format=\"6\">", "</issues>") { "<issue id=\"$it\"/>" })

    private fun xml(text: String): File = createTempFile("lint-baseline", ".xml").toFile().apply {
        deleteOnExit()
        writeText(text)
    }
}
