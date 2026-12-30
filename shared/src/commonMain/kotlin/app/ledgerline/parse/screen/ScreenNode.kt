@file:OptIn(ExperimentalSerializationApi::class)

package app.ledgerline.parse.screen

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * Simplified accessibility node: the only fields the parsers may see. The Android service builds
 * it from AccessibilityNodeInfo and never copies a password node's text (it drops the whole
 * subtree). Fixtures may use the short JSON names t / id / d / c / pw / ch.
 */
@Serializable
data class ScreenNode(
    @JsonNames("t") val text: String? = null,
    @JsonNames("id") val viewIdResourceName: String? = null,
    @JsonNames("d") val contentDescription: String? = null,
    @JsonNames("c") val className: String? = null,
    @JsonNames("pw") val isPassword: Boolean = false,
    @JsonNames("ch") val children: List<ScreenNode> = emptyList(),
)

/** One visible line of a flattened screen, in depth-first order. */
data class FlatNode(val text: String, val viewId: String?, val index: Int)

/**
 * A flattened screen. Password nodes and everything under them are skipped and never read.
 * [text] is every visible line joined with '\n'; rules match markers and regexes against it.
 */
class ScreenSnapshot private constructor(val lines: List<FlatNode>, val hadPasswordNode: Boolean) {
    val text: String = lines.joinToString("\n") { it.text }

    fun byViewIdSuffix(suffix: String): List<FlatNode> = lines.filter { n ->
        val id = n.viewId ?: return@filter false
        id == suffix || id.endsWith("/$suffix") || id.endsWith(":id/$suffix") || id.endsWith(suffix)
    }

    companion object {
        const val MAX_NODES = 600
        const val MAX_DEPTH = 40
        const val MAX_TEXT = 500

        fun of(root: ScreenNode): ScreenSnapshot {
            val out = ArrayList<FlatNode>()
            var password = false
            fun visit(n: ScreenNode, depth: Int) {
                if (n.isPassword) { password = true; return }
                if (depth > MAX_DEPTH || out.size >= MAX_NODES) return
                val t = n.text?.trim()?.take(MAX_TEXT)
                val d = n.contentDescription?.trim()?.take(MAX_TEXT)
                if (!t.isNullOrEmpty()) out += FlatNode(t, n.viewIdResourceName, out.size)
                if (!d.isNullOrEmpty() && d != t) out += FlatNode(d, n.viewIdResourceName, out.size)
                for (c in n.children) visit(c, depth + 1)
            }
            visit(root, 0)
            return ScreenSnapshot(out, password)
        }
    }
}
