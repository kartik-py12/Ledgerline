package app.ledgerline.parse.email

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class HtmlTextTest {
    @Test fun entitiesDecoded() = assertEquals("₹ 250 & more", HtmlText.toPlain("&#8377; 250 &amp; more"))
    @Test fun hexEntity() = assertEquals("₹5", HtmlText.toPlain("&#x20B9;5"))
    @Test fun rowsBecomeLines() = assertEquals("a b\nc", HtmlText.toPlain("<table><tr><td>a</td><td>b</td></tr><tr><td>c</td></tr></table>"))
    @Test fun styleAndScriptDropped() = assertFalse("color" in HtmlText.toPlain("<style>p{color:red}</style><script>var x=1</script><p>hi</p>"))
    @Test fun nullIsEmpty() = assertEquals("", HtmlText.toPlain(null))
}
