package app.ledgerline.parse.common

/** Stable, platform-independent hashing for sourceRef and Evidence ids (FNV-1a 64-bit, hex). */
object Fingerprint {
    private const val OFFSET: ULong = 0xcbf29ce484222325uL
    private const val PRIME: ULong = 0x100000001b3uL

    fun fnv1a64(input: String): String {
        var h = OFFSET
        for (b in input.encodeToByteArray()) {
            h = h xor (b.toUByte().toULong())
            h *= PRIME
        }
        return h.toString(16).padStart(16, '0')
    }

    /** Join parts with a separator that cannot appear in normalised values. */
    fun of(vararg parts: String?): String = fnv1a64(parts.joinToString("\u001F") { it ?: "" })
}
