package fluxo.conf.graph

import org.gradle.internal.logging.text.StyledTextOutput

/**
 * @see org.gradle.api.tasks.diagnostics.internal.graph.NodeRenderer
 */
internal fun interface NodeRenderer {
    fun renderNode(
        sto: StyledTextOutput,
        node: RenderableNode,
        alreadyRendered: Boolean,
        parent: RenderableNode?,
    )
}
