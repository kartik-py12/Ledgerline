package app.ledgerline.capture.core

import app.ledgerline.parse.common.Money
import app.ledgerline.parse.text.RejectReason
import app.ledgerline.parse.text.TextResult

object UnreadTexts {
    /**
     * Whether the reader should see a text the templates gave [res] for. Facts only: it holds a
     * rupee amount and is not a one-time code. The templates' other rejections (promo, request,
     * upcoming) go by words that also stand in the footer of a real payment mail, so what such a
     * text means is left to the reader.
     */
    fun worthReading(res: TextResult, text: String): Boolean = when (res) {
        is TextResult.Matched -> false
        is TextResult.Rejected -> res.reason != RejectReason.OTP && hasAmount(text)
        is TextResult.Unparsed, TextResult.NoTemplate -> hasAmount(text)
    }

    fun hasAmount(text: String): Boolean = Money.AMOUNT_WITH_CURRENCY.containsMatchIn(text)
}
