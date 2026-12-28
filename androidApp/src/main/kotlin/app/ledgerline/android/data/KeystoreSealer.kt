package app.ledgerline.android.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM with a key that never leaves the Android Keystore (TEE/StrongBox where available).
 * Used to wrap the database passphrase and every small secret the app keeps (hub credential,
 * sharing tokens, replica key). Sealed format: 12-byte IV || ciphertext+tag.
 *
 * Wiping app data deletes the wrapped blobs; uninstalling deletes the Keystore key, so nothing
 * stored with it can be read afterwards.
 */
class KeystoreSealer(private val alias: String = "ledgerline.master.v1") {
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Synchronized
    private fun key(): SecretKey {
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return gen.generateKey()
    }

    fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = c.iv
        require(iv.size == IV_LEN) { "unexpected IV length ${iv.size}" }
        return iv + c.doFinal(plain)
    }

    /** Null when the blob doesn't open (wrong key after a restore, or tampering): treat as absent. */
    fun open(sealed: ByteArray): ByteArray? = try {
        if (sealed.size <= IV_LEN) null else {
            val c = Cipher.getInstance(TRANSFORMATION)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_LEN))
            c.doFinal(sealed, IV_LEN, sealed.size - IV_LEN)
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LEN = 12
    }
}
