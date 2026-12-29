package app.ledgerline.core.split

/**
 * Deterministic client ids for shared expenses, so sharing one payment to one group always uses the
 * same expense id: a double tap or a retry after a slow network updates one expense instead of
 * creating two (the server treats a repeated client id as the same expense).
 */
object SplitIds {
    /**
     * A UUID-shaped id from (payment, group) mixed with a per-install secret [installSalt], so the
     * id says nothing about the payment (a transaction id is derived from its sighting).
     */
    fun clientExpenseId(txnId: String, groupId: String, installSalt: String): String {
        require(installSalt.length >= 16) { "installSalt must be a per-install secret of at least 16 characters" }
        val a = fnv("a\u001F$installSalt\u001F$txnId\u001F$groupId")
        val b = fnv("b\u001F$groupId\u001F$txnId\u001F$installSalt")
        val hex = a.toString(16).padStart(16, '0') + b.toString(16).padStart(16, '0')
        // Version 4 / variant 10 bits so servers that check the UUID shape accept it.
        val v = hex.substring(0, 12) + "4" + hex.substring(13, 16) + "89ab"[hex[16].digitToInt(16) and 3] + hex.substring(17)
        return "${v.substring(0, 8)}-${v.substring(8, 12)}-${v.substring(12, 16)}-${v.substring(16, 20)}-${v.substring(20, 32)}"
    }

    private fun fnv(s: String): ULong {
        var h = 0xcbf29ce484222325uL
        for (byte in s.encodeToByteArray()) { h = h xor byte.toUByte().toULong(); h *= 0x100000001b3uL }
        return h
    }
}
