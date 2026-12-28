// PLACEHOLDER — DROP AT MERGE.
// Temporary copy of the core Evidence contract from docs/BUILD-SPEC.md so the parsers on
// feat/capture compile before feat/domain lands. The real file is owned by the domain builder
// (branch feat/domain). When merging, delete this file and keep feat/domain's version; the
// parsers use only the names and signatures written in the spec, so nothing else changes.
package app.ledgerline.core

enum class Source { ACCESSIBILITY, NOTIFICATION, GMAIL, ACCOUNT_AGGREGATOR, MANUAL }
enum class Direction { DEBIT, CREDIT }
enum class TxnStatus { PENDING, CONFIRMED, FAILED, REVERSED }

data class Evidence(
    val id: String, val source: Source, val sourceRef: String,
    val direction: Direction, val amountPaise: Long, val currency: String = "INR",
    val accountHint: String?, val counterpartyRaw: String?, val vpa: String?, val utr: String?,
    val occurredAt: Long, val seenAt: Long, val status: TxnStatus = TxnStatus.CONFIRMED,
    val app: String? = null,
    val rawExcerpt: String? = null, val parserVersion: String,
)
