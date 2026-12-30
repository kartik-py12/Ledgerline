package app.ledgerline.capture

import app.ledgerline.capture.core.NodeFlattener
import app.ledgerline.capture.core.NodeSource
import app.ledgerline.parse.screen.ScreenSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeFlattenerTest {
    /** A fake framework node that records whether its text was read. */
    class Fake(val text: String? = null, val id: String? = null, val pw: Boolean = false, val kids: List<Fake> = emptyList()) {
        var textRead = false
    }

    object Src : NodeSource<Fake> {
        override fun isPassword(n: Fake) = n.pw
        override fun text(n: Fake): CharSequence? { n.textRead = true; return n.text }
        override fun viewId(n: Fake) = n.id
        override fun contentDescription(n: Fake): CharSequence? = null
        override fun className(n: Fake): CharSequence? = "android.widget.TextView"
        override fun childCount(n: Fake) = n.kids.size
        override fun child(n: Fake, i: Int) = n.kids.getOrNull(i)
    }

    @Test fun passwordNodeTextNeverRead() {
        val secret = Fake("4321", pw = true, kids = listOf(Fake("child-of-secret")))
        val tree = NodeFlattener.flatten(Fake(kids = listOf(Fake("₹250"), secret)), Src)
        assertFalse(secret.textRead)
        assertFalse(secret.kids[0].textRead)
        val pwNode = tree.children[1]
        assertTrue(pwNode.isPassword)
        assertNull(pwNode.text)
        assertTrue(pwNode.children.isEmpty())
    }

    @Test fun structureKept() {
        val tree = NodeFlattener.flatten(Fake(kids = listOf(Fake("a", id = "x:id/tv_amount"), Fake(kids = listOf(Fake("b"))))), Src)
        assertEquals("x:id/tv_amount", tree.children[0].viewIdResourceName)
        assertEquals("b", tree.children[1].children[0].text)
    }

    @Test fun nodeBudget() {
        val wide = Fake(kids = List(2000) { Fake("row $it") })
        assertTrue(ScreenSnapshot.of(NodeFlattener.flatten(wide, Src)).lines.size <= NodeFlattener.MAX_NODES)
    }

    @Test fun depthBudget() {
        var deep = Fake("leaf")
        repeat(100) { deep = Fake("n$it", kids = listOf(deep)) }
        var n = NodeFlattener.flatten(deep, Src); var depth = 0
        while (n.children.isNotEmpty()) { n = n.children[0]; depth++ }
        assertEquals(NodeFlattener.MAX_DEPTH, depth)
    }

    @Test fun longTextCut() =
        assertEquals(NodeFlattener.MAX_TEXT, NodeFlattener.flatten(Fake("x".repeat(5000)), Src).text!!.length)
}
