package fluxo.compat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CaseQueueTest {

    private val cases = listOf("old a", "new a", "new b", "new c", "new d").map { name ->
        val (toolchain, case) = name.split(' ')
        CompatCase(
            mapOf("id" to toolchain, "gradleVersion" to toolchain, "jdkVersion" to "17"),
            case,
        ) {}
    }
    private val old = cases.first().toolchain
    private val new = cases.last().toolchain

    @Test
    fun slotsKeepTheirToolchainAndTakeTheLongestCaseFirst() {
        val times = listOf("old a", "new b", "new c", "new d", "new a")
            .zip(listOf(9.0, 5.0, 3.0, 2.0, 1.0)).toMap()
        val queue = CaseQueue(cases, times)
        assertEquals("new b", queue.next(null)?.name) // 11 s of new cases wait, 9 s of old ones
        assertEquals("old a", queue.next(null)?.name) // 6 s for two slots against 9 s for one
        assertEquals("new c", queue.next(new)?.name)
        assertEquals("new d", queue.next(old)?.name) // no old case is left, so the slot moves on
        assertEquals("new a", queue.next(new)?.name)
        assertEquals(null, queue.next(new))
    }

    @Test
    fun keepsTheOrderOfTheListsWithoutTimes() {
        assertEquals(
            listOf("new a", "new b", "new c", "new d", "old a"),
            drain(CaseQueue(cases, emptyMap())),
        )
    }

    @Test
    fun countsACaseWithoutATimeAsLong() {
        val times = (cases - cases.last()).associate { it.name to 1.0 }
        assertEquals("new d", CaseQueue(cases, times + ("old a" to 2.0)).next(null)?.name)
    }

    private fun drain(queue: CaseQueue): List<String> {
        var toolchain: String? = null
        return generateSequence { queue.next(toolchain).also { toolchain = it?.toolchain } }
            .map { it.name }.toList()
    }
}
