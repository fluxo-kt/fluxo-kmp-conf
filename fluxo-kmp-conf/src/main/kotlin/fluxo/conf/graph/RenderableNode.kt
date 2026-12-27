package fluxo.conf.graph

import fluxo.conf.impl.isTestRelated
import org.gradle.api.Named

/**
 * @see org.gradle.api.tasks.diagnostics.internal.graph.nodes.RenderableDependency
 */
internal interface RenderableNode : Named, Comparable<RenderableNode> {
    val id: Any
    val children: Collection<RenderableNode>

    val isTest: Boolean get() = isTestRelated()

    override fun getName(): String = id.toString()

    override fun compareTo(other: RenderableNode): Int {
        val r = isTest.compareTo(other.isTest)
        return if (r != 0) r else name.compareTo(other.name)
    }
}
