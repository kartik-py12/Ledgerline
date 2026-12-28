package app.ledgerline.db

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

/**
 * Plain (unencrypted) Android driver. The app wires SQLCipher (net.zetetic:sqlcipher-android,
 * declared in the version catalog) through a SupportSQLiteOpenHelper.Factory later.
 */
fun createAndroidLedgerDriver(context: Context, name: String = "ledger.db"): SqlDriver =
    AndroidSqliteDriver(LedgerDb.Schema, context, name)
