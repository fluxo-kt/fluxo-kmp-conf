package fluxo.compat

/** The cases of one matrix row, by name. */
internal typealias RowCases = List<Pair<String, () -> Unit>>

/** One case: [run] builds its own project on the [toolchain] of its matrix row. */
internal class CompatCase(row: Map<String, String>, case: String, val run: () -> Unit) {
    val name = "${row.getValue("id")} $case"

    /** What decides whether a warm Gradle daemon can serve the case. */
    val toolchain = "Gradle ${row.getValue("gradleVersion")}, JDK ${row.getValue("jdkVersion")}"
}

/**
 * Hands each free slot its next case, so that the suite ends as early as it can:
 * - A slot keeps to one toolchain while cases of it are left. A new daemon's first build takes
 *   about four times as long as its later ones, and slots that took any case next kept starting
 *   daemons: 28 for 12 slots, a quarter of the suite's work.
 * - A slot without one goes where most work is left per slot, so the toolchains end together.
 * - Within a toolchain the longest case comes first: one that starts late runs on alone.
 *
 * [seconds] holds what each case took in the last full run here. A case missing there is new and
 * counts as long; without any times (CI) the cases keep the order of their lists.
 */
internal class CaseQueue(cases: List<CompatCase>, private val seconds: Map<String, Double>) {

    private val unknown = seconds.values.maxOrNull() ?: 1.0
    private val waiting = cases.sortedByDescending(::expected)
        .groupByTo(LinkedHashMap(), CompatCase::toolchain)
    private val slotsOn = HashMap<String, Int>()

    /** The case for a slot whose daemon runs [current], or `null` when none is left. */
    @Synchronized
    fun next(current: String?): CompatCase? {
        val toolchain = if (current in waiting) current else moveSlotFrom(current)
        val cases = waiting[toolchain] ?: return null
        return cases.removeAt(0).also { if (cases.isEmpty()) waiting.remove(toolchain) }
    }

    private fun moveSlotFrom(current: String?): String? {
        current?.let { slotsOn.merge(it, -1, Int::plus) }
        val busiest = waiting.maxByOrNull { (toolchain, cases) ->
            cases.sumOf(::expected) / (1 + (slotsOn[toolchain] ?: 0))
        }?.key
        busiest?.let { slotsOn.merge(it, 1, Int::plus) }
        return busiest
    }

    private fun expected(case: CompatCase): Double = seconds[case.name] ?: unknown
}
