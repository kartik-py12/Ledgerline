package app.ledgerline.android.data

import app.ledgerline.android.logic.SecretUnreadableException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Review finding 4: a Keystore read failure used to look like "absent", so [SecurePrefs.secret]
 * wrote a new random database passphrase over the old wrapped one and the encrypted ledger could
 * never be opened again. Absent and unreadable are now different, and an unreadable blob is never
 * replaced.
 */
class SecurePrefsTest {
    class MapBlobs : BlobPrefs {
        val map = HashMap<String, String>()
        var writes = 0
        override fun getString(key: String) = map[key]
        override fun putString(key: String, value: String?) { writes++; if (value == null) map.remove(key) else map[key] = value }
    }

    /** XOR "sealing" with a switch that makes [open] fail [failures] more times. */
    class FlakySealer(var failures: Int = 0) : Sealer {
        override fun seal(plain: ByteArray) = byteArrayOf(9) + plain.map { (it.toInt() xor 0x5a).toByte() }
        override fun open(sealed: ByteArray): ByteArray {
            if (failures > 0) { failures--; throw IllegalStateException("Keystore busy") }
            return sealed.drop(1).map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        }
    }

    @Test fun createsTheSecretOnlyWhenNothingIsStored() {
        val blobs = MapBlobs()
        val p = SecurePrefs(blobs, FlakySealer(), pauseMs = 0)
        val first = p.secret("db.passphrase.v1")
        assertEquals(32, first.size)
        assertArrayEquals(first, p.secret("db.passphrase.v1"))
        assertEquals(1, blobs.writes)
    }

    @Test fun anUnreadableBlobIsReportedAndNeverOverwritten() {
        val blobs = MapBlobs()
        val sealer = FlakySealer()
        val p = SecurePrefs(blobs, sealer, retries = 2, pauseMs = 0)
        val original = p.secret("db.passphrase.v1")
        val stored = blobs.map.getValue("db.passphrase.v1")
        val writes = blobs.writes

        sealer.failures = 100 // the Keystore key went bad
        try {
            p.secret("db.passphrase.v1")
            fail("an unreadable passphrase must not be replaced")
        } catch (e: SecretUnreadableException) {
            assertEquals("db.passphrase.v1", e.key)
        }
        assertEquals("the wrapped passphrase is untouched", stored, blobs.map["db.passphrase.v1"])
        assertEquals(writes, blobs.writes)

        sealer.failures = 0 // the Keystore came back: the same passphrase opens the same database
        assertArrayEquals(original, p.secret("db.passphrase.v1"))
    }

    @Test fun aTransientFailureIsRetried() {
        val blobs = MapBlobs()
        val sealer = FlakySealer()
        val p = SecurePrefs(blobs, sealer, retries = 2, pauseMs = 0)
        val original = p.secret("replica.idKey.v1")
        sealer.failures = 2
        assertArrayEquals(original, p.secret("replica.idKey.v1"))
    }

    @Test fun readsTellAbsentFromUnreadable() {
        val blobs = MapBlobs()
        val sealer = FlakySealer()
        val p = SecurePrefs(blobs, sealer, pauseMs = 0)
        assertTrue(p.read("k") is SecretRead.Absent)
        p.putBytes("k", byteArrayOf(1, 2, 3))
        assertTrue(p.read("k") is SecretRead.Value)
        sealer.failures = 1
        assertTrue(p.read("k") is SecretRead.Unreadable)
        blobs.map["k"] = "not base64 !!"
        assertTrue(p.read("k") is SecretRead.Unreadable)
        // Credentials and tokens may read as missing (the owner pairs or signs in again).
        assertNull(p.getBytes("k"))
        assertFalse(blobs.map.isEmpty())
    }
}
