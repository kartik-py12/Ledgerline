package app.ledgerline.core

import kotlin.random.Random

const val SEC = 1000L
const val MIN = 60 * SEC
const val HOUR = 60 * MIN
const val DAY = 24 * HOUR

/** 2026-12-01 10:00 IST in epoch millis. */
const val T0 = 1_764_563_400_000L

val testAccounts = listOf(
    Account("acc_slice", "Slice", AccountKind.CARD, last4 = "1234", aliases = listOf("slice")),
    Account("acc_sbi", "SBI Savings", AccountKind.BANK, last4 = "5678", aliases = listOf("sbi", "yono")),
)

fun ev(
    id: String,
    source: Source = Source.NOTIFICATION,
    at: Long = T0,
    amount: Long = 20_000,
    direction: Direction = Direction.DEBIT,
    utr: String? = null,
    cp: String? = null,
    vpa: String? = null,
    acct: String? = null,
    status: TxnStatus = TxnStatus.CONFIRMED,
    app: String? = null,
    seen: Long = at,
    ref: String = id,
) = Evidence(
    id = id, source = source, sourceRef = ref, direction = direction, amountPaise = amount,
    accountHint = acct, counterpartyRaw = cp, vpa = vpa, utr = utr, occurredAt = at, seenAt = seen,
    status = status, app = app, parserVersion = "test-1",
)

fun ledgerOf(vararg e: Evidence, accounts: List<Account> = testAccounts): Ledger =
    Ledger(accounts).also { l -> e.forEach { l.ingest(it) } }

/** A comparable fingerprint of the whole ledger, independent of internal ordering. */
fun Ledger.fingerprint(): List<Transaction> = transactions().sortedBy { it.id }

fun <T> List<T>.shuffledWith(seed: Long): List<T> = shuffled(Random(seed))
