package app.ledgerline.android.logic

import app.ledgerline.core.TxnStatus
import app.ledgerline.parse.reader.BalanceReading
import app.ledgerline.parse.reader.ReadItem
import app.ledgerline.parse.reader.ReaderInterpreter
import app.ledgerline.parse.reader.RedactedText
import app.ledgerline.parse.reader.UnreadText

/** Puts what the reader quoted into the ledger, through the same writer and matcher as every other source. */
class ReaderResults(private val writer: LedgerWriter, private val countCapture: () -> Unit = {}, private val onBalances: (List<BalanceReading>) -> Unit = {}) {
    suspend fun apply(u: UnreadText, redacted: RedactedText, items: List<ReadItem>) {
        // Throws while the ledger can't be opened; the text then stays queued.
        val reading = ReaderInterpreter(writer.read { it.store.accounts() }).interpret(u, redacted, items)
        reading.evidence.forEach(writer::submit)
        // After the payments of the same screen: they are part of the balance it showed.
        if (reading.balances.isNotEmpty()) {
            val taken = writer.write { b -> reading.balances.filter(b::applyBalanceReading) }
            if (taken.isNotEmpty()) onBalances(taken)
        }
        if (reading.evidence.any { it.evidence.status != TxnStatus.FAILED }) countCapture()
    }
}
