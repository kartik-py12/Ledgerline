package app.ledgerline.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver

/** In-memory LedgerDb for JVM tests and the desktop preview. */
fun createInMemoryLedgerDriver(): SqlDriver =
    JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { LedgerDb.Schema.create(it) }
