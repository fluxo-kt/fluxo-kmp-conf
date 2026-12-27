package fluxo.conf

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

internal class MergeDetektBaselinesTest {

    @TempDir
    lateinit var tempDir: File

    private fun baseline(name: String, manual: List<String>, current: List<String>): File {
        fun ids(list: List<String>) = list.joinToString("") { "<ID>$it</ID>" }
        return File(tempDir, name).apply {
            writeText(
                "<SmellBaseline><ManuallySuppressedIssues>${ids(manual)}" +
                    "</ManuallySuppressedIssues><CurrentIssues>${ids(current)}</CurrentIssues>" +
                    "</SmellBaseline>",
            )
        }
    }

    /** The merged IDs by section, in file order; `null` when no baseline was written. */
    private fun merge(vararg files: File, neverBaselined: Set<String> = emptySet()): String? {
        val out = File(tempDir, "merged.xml").apply { writeText("stale") }
        mergeDetektBaselines(files.toList(), out, neverBaselined)
        if (!out.exists()) return null
        return out.readText().substringAfter("<SmellBaseline>").substringBefore("</SmellBaseline>")
            .replace(Regex(">\\s+<"), "><").trim()
    }

    @Test
    fun `merges each section, sorted, without duplicates or blank IDs`() {
        val merged = merge(
            baseline("a.xml", manual = listOf("M:A\$1"), current = listOf("Z:A\$1", "Same:A\$1")),
            baseline("b.xml", manual = listOf("", "  "), current = listOf("Same:A\$1", "A:B\$1")),
        )
        assertEquals(
            "<ManuallySuppressedIssues><ID>M:A\$1</ID></ManuallySuppressedIssues>" +
                "<CurrentIssues><ID>A:B\$1</ID><ID>Same:A\$1</ID><ID>Z:A\$1</ID></CurrentIssues>",
            merged,
        )
    }

    /** Detekt compares IDs exactly, and a signature can end in whitespace (ktlint Indentation). */
    @Test
    fun `whitespace inside an ID survives`() {
        val merged = merge(baseline("a.xml", emptyList(), listOf("Indentation:A.kt\$ ")))
        assertTrue("<ID>Indentation:A.kt\$ </ID>" in merged.orEmpty(), merged)
    }

    @Test
    fun `a never-baselined rule is dropped, and a merge left empty deletes the baseline`() {
        val policy = baseline("a.xml", listOf("Policy:A\$1"), listOf("Policy:B\$1"))
        val other = baseline("b.xml", emptyList(), listOf("PolicyLike:B\$1"))
        val never = setOf("Policy")
        val merged = merge(policy, other, neverBaselined = never).orEmpty()
        assertTrue("PolicyLike:B" in merged, merged)
        assertFalse("Policy:" in merged, merged)
        assertEquals(null, merge(policy, neverBaselined = never))
    }

    @Test
    fun `a committed baseline holding a never-baselined rule is reported`() {
        val file = baseline("c.xml", emptyList(), listOf("Policy:A\$1", "Style:A\$1"))
        val message = detektBaselineFailure(file, setOf("Policy", "Absent")).orEmpty()
        assertTrue("[Policy]" in message, message)
        assertEquals(null, detektBaselineFailure(file, setOf("Absent")))
    }
}
