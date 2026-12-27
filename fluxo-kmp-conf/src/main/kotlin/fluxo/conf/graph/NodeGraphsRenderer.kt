package fluxo.conf.graph

import org.gradle.internal.graph.GraphRenderer
import org.gradle.internal.logging.text.StyledTextOutput
import org.gradle.internal.logging.text.StyledTextOutput.Style.Info

/**
 * @see org.gradle.api.tasks.diagnostics.internal.graph.DependencyGraphsRenderer
 */
internal class NodeGraphsRenderer(
    private val output: StyledTextOutput,
    private val renderer: GraphRenderer,
    private val nodeRenderer: NodeRenderer,
    private val showTests: Boolean = false,
    private val showOnlyTests: Boolean = false,
) {
    private var hasRepeatedNodes = false

    fun render(items: Collection<RenderableNode>) {
        val size = items.size
        items.forEachIndexed { i, item ->
            renderRoot(item)
            val isLast = i + 1 == size
            if (!isLast) {
                output.println()
            }
        }
    }

    private fun renderRoot(root: RenderableNode) {
        renderNode(root, isLast = true)
        val visited = HashSet<Any>()
        visited.add(root.id)
        renderChildren(root, visited)
    }

    private fun renderChildren(
        parent: RenderableNode,
        visited: MutableSet<Any>,
    ) {
        val children = parent.children.filter {
            if (showOnlyTests) it.isTest else showTests || !it.isTest
        }

        if (children.isNotEmpty()) {
            renderer.startChildren()
            children.forEachIndexed { i, child ->
                doRender(child, parent, isLast = i == children.lastIndex, visited)
            }
            renderer.completeChildren()
        }
    }

    private fun doRender(
        node: RenderableNode,
        parent: RenderableNode,
        isLast: Boolean,
        visited: MutableSet<Any>,
    ) {
        val alreadyRendered = !visited.add(node.id)
        if (alreadyRendered) {
            hasRepeatedNodes = true
        }
        renderNode(node, parent = parent, isLast = isLast, isDuplicate = alreadyRendered)
        if (!alreadyRendered) {
            renderChildren(node, visited)
        }
    }

    private fun renderNode(
        node: RenderableNode,
        parent: RenderableNode? = null,
        isLast: Boolean = false,
        isDuplicate: Boolean = false,
    ) {
        renderer.visit(
            { nodeRenderer.renderNode(sto = this, node, isDuplicate, parent) },
            isLast,
        )
    }

    fun complete() {
        if (hasRepeatedNodes) {
            output.println()
            output.withStyle(Info)
                .println("(*) - Repeated occurrences of a transitive dependency subtree.")
        }
    }
}
