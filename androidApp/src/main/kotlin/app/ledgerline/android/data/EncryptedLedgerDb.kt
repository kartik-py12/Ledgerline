package app.ledgerline.android.data

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import app.ledgerline.db.LedgerDb
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * The ledger database, encrypted with SQLCipher. The 32-byte passphrase is random, generated once
 * on first launch and stored only wrapped by the Android Keystore key ([SecurePrefs.secret]); it is
 * never logged, backed up or shown.
 *
 * CI-only file (net.zetetic + androidx.sqlite come with the Android build).
 */
object EncryptedLedgerDb {
    const val FILE = "ledger.db"
    private const val KEY = "db.passphrase.v1"

    fun driver(context: Context, prefs: SecurePrefs): SqlDriver {
        System.loadLibrary("sqlcipher")
        val passphrase = prefs.secret(KEY, 32)
        val factory = SupportOpenHelperFactory(passphrase)
        return AndroidSqliteDriver(schema = LedgerDb.Schema, context = context.applicationContext, name = FILE, factory = factory)
    }
}
