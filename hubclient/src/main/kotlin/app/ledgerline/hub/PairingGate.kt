package app.ledgerline.hub

import app.ledgerline.hub.protocol.HostPolicy
import app.ledgerline.hub.protocol.HostPort
import app.ledgerline.hub.protocol.ProtocolException
import app.ledgerline.hub.protocol.QrPairing

/** The Mac this phone is paired with now, without its secret. */
data class PairedMac(val name: String, val bridgeId: String)

/** What a pairing link asks for, checked before anything is dialled. */
sealed interface PairReview {
    data class Refused(val reason: String) : PairReview

    /**
     * Shown to the owner before pairing. [bridgeId] is the Mac's id (the fingerprint `wristline pair`
     * prints on the Mac's screen); [replacing] is the Mac paired now, if any.
     */
    data class Confirm(
        val bridgeId: String,
        val address: HostPort,
        val replacing: PairedMac?,
        val aiOff: Boolean,
    ) : PairReview {
        val sameMac: Boolean get() = replacing?.bridgeId == bridgeId
        val title: String get() = when {
            replacing == null -> "Pair with this Mac?"
            sameMac -> "Pair again with ${replacing.name}?"
            else -> "Replace ${replacing.name}?"
        }
        val message: String get() = buildString {
            append("A pairing link wants to connect Ledgerline to the Mac with id ").append(bridgeId)
            append(" at ").append(address.host).append(". Only continue if you just ran the pair command on your own Mac and it shows this id.")
            if (replacing != null && !sameMac) {
                append("\n\nThis replaces ").append(replacing.name).append(". Ledgerline will ask it to forget this phone.")
            }
            if (aiOff) append("\n\nMac AI is off. It stays off unless you choose to turn it on.")
            else append("\n\nYour minimised ledger summary will be sent to this Mac after pairing.")
        }
    }
}

/**
 * Checks a `wristline://pair` link before the phone pairs (review findings 5 and 20). The link
 * names its own address and secret, so anything that can open a link (a web page, a QR, an NFC tag,
 * another app) could point the phone at a hub it controls. So a link never pairs on its own: the
 * owner confirms the Mac's id first, an existing pairing is replaced only with "Replace <Mac>?", and
 * an address outside the home network is refused unless the owner turned on "LAN + my relay".
 * Pure, so it is unit tested; the app shows [PairReview.Confirm] as a dialog.
 */
object PairingGate {
    fun review(link: String, current: PairedMac?, relayAllowed: Boolean, aiOff: Boolean, now: Long): PairReview {
        val qr = try { QrPairing.parse(link) } catch (e: ProtocolException) { return PairReview.Refused(e.message ?: "not a pairing code") }
        if (qr.expiresAtMs in 1 until now) return PairReview.Refused(EXPIRED)
        val addr = qr.addrs.first()
        addressProblem(addr, relayAllowed)?.let { return PairReview.Refused(it) }
        return PairReview.Confirm(qr.bridgeId, addr, current, aiOff)
    }

    /**
     * Null when the phone may pair with [addr]: an address on the local Wi-Fi (private range,
     * link-local, .local), or with the relay switch on, a Tailscale address too. Never a public one.
     * No DNS lookups: other host names are only allowed with the relay switch on, where the
     * connection itself still runs [HostPolicy.check].
     */
    fun addressProblem(addr: HostPort, relayAllowed: Boolean): String? {
        val ip = HostPolicy.ipLiteral(addr.host)
        if (ip != null && !HostPolicy.isAllowedAddress(ip)) return HostPolicy.NOT_LOCAL
        if (HostPolicy.isLanHost(addr.host)) return null
        return if (relayAllowed) null else NOT_HOME
    }

    const val EXPIRED = "This pairing code has expired. Run the pair command again on the Mac."
    const val NOT_HOME = "This pairing code points outside your home Wi-Fi. Pair on the same Wi-Fi as your Mac, or turn on \"LAN + my relay\" first."
}
