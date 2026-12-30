package app.ledgerline.capture.core

import app.ledgerline.parse.screen.ScreenNode

/** Whether a password field was met anywhere in this (flattened) tree. */
fun ScreenNode.hasPassword(): Boolean = isPassword || children.any { it.hasPassword() }

/** Read access to a UI tree; the Android adapter wraps AccessibilityNodeInfo, tests use fakes. */
interface NodeSource<N> {
    fun isPassword(n: N): Boolean
    fun text(n: N): CharSequence?
    fun viewId(n: N): String?
    fun contentDescription(n: N): CharSequence?
    fun className(n: N): CharSequence?
    fun childCount(n: N): Int
    fun child(n: N, i: Int): N?
}

/**
 * Turns a live UI tree into [ScreenNode]. The password flag is checked before anything else is
 * read: a password node becomes a bare `ScreenNode(isPassword = true)` with no text, no
 * description and no children, so the secret never leaves the framework object.
 */
object NodeFlattener {
    const val MAX_NODES = 600
    const val MAX_DEPTH = 40
    const val MAX_TEXT = 500

    fun <N> flatten(root: N, src: NodeSource<N>): ScreenNode {
        var budget = MAX_NODES
        fun visit(n: N, depth: Int): ScreenNode {
            budget--
            if (src.isPassword(n)) return ScreenNode(isPassword = true)
            val kids = ArrayList<ScreenNode>()
            if (depth < MAX_DEPTH) {
                val count = src.childCount(n)
                for (i in 0 until count) {
                    if (budget <= 0) break
                    val c = src.child(n, i) ?: continue
                    kids += visit(c, depth + 1)
                }
            }
            return ScreenNode(
                text = src.text(n)?.toString()?.take(MAX_TEXT),
                viewIdResourceName = src.viewId(n),
                contentDescription = src.contentDescription(n)?.toString()?.take(MAX_TEXT),
                className = src.className(n)?.toString(),
                children = kids,
            )
        }
        return visit(root, 0)
    }
}
