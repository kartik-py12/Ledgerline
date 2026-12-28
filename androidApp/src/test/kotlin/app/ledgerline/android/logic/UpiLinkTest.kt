package app.ledgerline.android.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpiLinkTest {
    @Test fun acceptsTheServersSettleUpLink() {
        assertNull(UpiLink.problem("upi://pay?pa=ravi.k@okicici&pn=Ravi%20K&am=450.00&tn=Goa%20trip&cu=INR"))
        assertNull(UpiLink.problem("upi://pay?pa=asha.v@oksbi&pn=Asha"))
    }

    @Test fun refusesAnythingElse() {
        assertEquals("not a UPI payment link", UpiLink.problem("https://example.com/pay?pa=x@y"))
        assertEquals("not a UPI payment link", UpiLink.problem("upi://mandate?pa=x@okaxis"))
        assertEquals("no payee", UpiLink.problem("upi://pay?pn=Ravi&am=10"))
        assertEquals("not rupees", UpiLink.problem("upi://pay?pa=x@okaxis&cu=USD"))
        assertEquals("bad amount", UpiLink.problem("upi://pay?pa=x@okaxis&am=-5"))
        assertEquals("bad amount", UpiLink.problem("upi://pay?pa=x@okaxis&am=abc"))
        assertEquals("unexpected parameter", UpiLink.problem("upi://pay?pa=x@okaxis&url=https://evil.example"))
    }
}
