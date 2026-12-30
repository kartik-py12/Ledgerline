package app.ledgerline.core.store

import kotlinx.serialization.Serializable

/**
 * What an account was last seen to hold, against what the ledger expected.
 *
 * The ledger expects [basePaise] (known at [baseAt]) plus every payment since. While the two differ
 * by a rupee or more the base stays where it is, so a payment that turns up later closes the gap by
 * itself; once they agree, the next reading becomes the new base.
 */
@Serializable
data class BalanceCheck(
    val accountId: String,
    val basePaise: Long,
    val baseAt: Long,
    /** The latest reading. */
    val paise: Long,
    val at: Long,
    /** False when the app showed whole rupees only. */
    val exact: Boolean,
) {
    companion object {
        /**
         * Under a rupee is no gap: an app that rounds, an opening balance typed without paise, or a
         * day's interest. Nothing the owner pays is that small.
         */
        const val SLACK_PAISE = 100L
    }
}
