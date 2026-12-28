package app.ledgerline.core

import app.ledgerline.core.store.LedgerStore
import app.ledgerline.core.store.SqlLedgerStore
import app.ledgerline.db.LedgerDb
import app.ledgerline.db.createInMemoryLedgerDriver

/** Runs the shared store contract against the SQLDelight store on the JVM driver. */
class SqlLedgerStoreTest : LedgerStoreContract() {
    override fun newStore(): LedgerStore = SqlLedgerStore(LedgerDb(createInMemoryLedgerDriver()))
}
