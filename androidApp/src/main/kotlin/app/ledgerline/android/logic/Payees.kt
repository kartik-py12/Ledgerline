package app.ledgerline.android.logic

import app.ledgerline.core.Names
import app.ledgerline.hub.replica.Minimiser
import app.ledgerline.sync.PayeeScrub

/**
 * The payee as the glanceable surfaces show it (the watch's Recent rows and the new-payment notification,
 * which bridges to the watch): a name with identifiers removed, the same everywhere. The Mac's copy keeps
 * the full details beside the name ([ReplicaMapper]).
 */
object Payees {
    /**
     * Display name with identifiers removed first: [PayeeScrub.payee], the watch contract's one scrub
     * (UPI ids, masked accounts, long digit runs, their labels), then title case for the phone's
     * surfaces. Null when nothing readable is left.
     */
    fun scrub(counterparty: String?): String? =
        PayeeScrub.payee(counterparty)?.let(Names::display)?.let { Minimiser.line(it, PayeeScrub.MAX_CHARS) }
}
