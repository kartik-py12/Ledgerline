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
class KeystoreSealer(private val alias: String = "ledgerline.master.v1") : Sealer {
    // Loaded on first use, so a Keystore hiccup at process start fails a read (reported, retried) instead of the Application.
    private val keyStore: KeyStore by lazy { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }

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

    override fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = c.iv
        require(iv.size == IV_LEN) { "unexpected IV length ${iv.size}" }
        return iv + c.doFinal(plain)
    }

    /**
     * Throws when the blob doesn't open (Keystore busy or locked, wrong key after a restore, an
     * invalidated key, or tampering). The caller decides: [SecurePrefs] never treats it as absent.
     */
    override fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > IV_LEN) { "sealed value too short" }
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, existingKey(), GCMParameterSpec(128, sealed, 0, IV_LEN))
        return c.doFinal(sealed, IV_LEN, sealed.size - IV_LEN)
    }

    /** Opening never creates a key: a missing key means the blob can't be opened, not that it is new. */
    private fun existingKey(): SecretKey =
        keyStore.getKey(alias, null) as? SecretKey ?: throw IllegalStateException("Keystore key $alias is missing")

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LEN = 12
    }
}
