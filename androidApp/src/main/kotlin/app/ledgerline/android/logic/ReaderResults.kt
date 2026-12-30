package app.ledgerline.android.logic

import app.ledgerline.core.TxnStatus
import app.ledgerline.parse.reader.BalanceReading
import app.ledgerline.parse.reader.ReadItem
import app.ledgerline.parse.reader.ReaderInterpreter
import app.ledgerline.parse.reader.RedactedText
import app.ledgerline.parse.reader.UnreadText

/** Puts what the reader quoted into the ledger, through the same writer and matcher as every other source. */
class ReaderResults(private val writer: LedgerWriter, private val countCapture: () -> Unit = {}, /** Accounts whose balance was taken, and those whose figure was seen but not clearly enough. */
    private val onBalances: (taken: Set<String>, unclear: Set<String>) -> Unit = { _, _ -> }) {
    suspend fun apply(u: UnreadText, redacted: RedactedText, items: List<ReadItem>) {
        // Throws while the ledger can't be opened; the text then stays queued.
        val reading = ReaderInterpreter(writer.read { it.store.accounts() }).interpret(u, redacted, items)
        reading.evidence.forEach(writer::submit)
        // After the payments of the same screen: they are part of the balance it showed.
        if (reading.balances.isNotEmpty()) {
            val taken = writer.write { b -> reading.balances.filter(b::applyBalanceReading) }
            onBalances(taken.ids(), (reading.balances - taken.toSet()).filter { !it.sure }.ids())
        }
        if (reading.evidence.any { it.evidence.status != TxnStatus.FAILED }) countCapture()
    }

    private fun List<BalanceReading>.ids(): Set<String> = mapTo(LinkedHashSet()) { it.accountId }
}
